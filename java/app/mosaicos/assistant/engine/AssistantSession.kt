/*
 * Copyright (C) 2026 The MosaicOS Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package app.mosaicos.assistant.engine

import android.content.Intent
import android.util.Log
import app.mosaicos.assistant.tools.ToolRegistry
import app.mosaicos.assistant.tools.ToolResult
import org.json.JSONObject
import java.time.ZonedDateTime

private const val TAG = "AssistantSession"

/** The finished result of one query. */
internal data class Answer(
    val text: String,
    val grounded: Boolean,
    val action: Intent? = null,
    val actionLabel: String? = null,
    val autoRun: Boolean = false,
    val quiet: Boolean = false,
    val toolCallSeen: Boolean = false,
    val retryWithoutScreen: Boolean = false,
)


internal class AssistantSession(
    private val engine: LlamaEngine,
    private val registry: ToolRegistry,
) {

    private val transcript = StringBuilder(systemTurn())
    private var toolsBlockedByScreenContext = false

    private fun systemTurn(): String =
        ChatFormat.turn("system", ChatFormat.systemPrompt(registry))

    // Must run on the inference thread, like everything else touching the engine
    fun reset() {
        transcript.setLength(0)
        transcript.append(systemTurn())
        toolsBlockedByScreenContext = false
    }

    /**
     * Prefills whatever the transcript currently holds, so the next ask pays only itself.
     *
     * A fresh transcript is just the system prompt, which never changes between runs, so it
     * is restored from disk when possible and saved the first time it has to be computed.
     */
    fun warmUp() {
        val text = transcript.toString()
        val isFresh = text == systemTurn()
        if (isFresh && engine.restoreWarmState(text)) return
        engine.generate(text, 0, emptyArray(), null)
        if (isFresh) engine.saveWarmState()
    }

    fun run(request: AssistantRequest, onToken: (String) -> Unit): Answer {
        val query = request.query.take(MAX_QUERY_CHARS)
        val screenContext = request.screenContext?.take(MAX_SCREEN_CONTEXT_CHARS)
        startOverIfFull(query, screenContext, request.screenContextUnavailable)
        if (screenContext != null) toolsBlockedByScreenContext = true
        transcript.append(
            ChatFormat.userTurn(
                query,
                ZonedDateTime.now(),
                screenContext,
                request.screenContextUnavailable,
                request.toolsAllowed,
            )
        )

        var lastResult: ToolResult? = null
        var lastFailure: String? = null
        var grounded = screenContext != null
        var suppressStream = false
        var toolCallSeen = false
        var toolsUnavailableReminderSent = false
        val attempted = mutableSetOf<String>()

        for (round in 0..MAX_TOOL_CALLS) {
            val isFinalRound = round == MAX_TOOL_CALLS
            val gate = StreamGate(onToken)
            val cue = ChatFormat.assistantCue()
            var generatedPieces = 0
            val raw = engine.generate(
                prompt = transcript.toString() + cue,
                maxTokens = MAX_ANSWER_TOKENS,
                stopStrings = arrayOf(ChatFormat.TOOL_CALL_CLOSE, ChatFormat.TURN_END),
                listener = if (suppressStream) null else LlamaBridge.TokenListener {
                    generatedPieces++
                    gate.accept(it)
                },
            )
            
            transcript.append(cue).append(raw)

            val call = extractToolCall(raw)
            if (call != null) toolCallSeen = true
            if (call != null) transcript.append(ChatFormat.TOOL_CALL_CLOSE)
            transcript.append(ChatFormat.TURN_END).append('\n')

            if (call == null || isFinalRound) {
                val hitTokenLimit = generatedPieces >= MAX_ANSWER_TOKENS ||
                    engine.countTokens(raw) >= MAX_ANSWER_TOKENS
                val text = cleanAnswer(raw, hitTokenLimit)
                if (text.isNotEmpty()) {
                    gate.flushRemaining()
                    return Answer(
                        text,
                        grounded,
                        lastResult?.action,
                        lastResult?.actionLabel,
                        lastResult?.autoRun == true,
                        lastResult?.quiet == true,
                        toolCallSeen,
                    )
                }
                return fallback(lastResult, lastFailure, grounded, toolCallSeen)
            }

            if (!request.toolsAllowed) {
                if (toolsUnavailableReminderSent) {
                    Log.w(TAG, "Prose-only screen retry proposed another tool")
                    return fallback(lastResult, lastFailure, grounded, toolCallSeen)
                }
                toolsUnavailableReminderSent = true
                Log.i(TAG, "Tool proposal blocked in prose-only screen retry")
                transcript.append(ChatFormat.toolResponseTurn(NO_TOOLS_RESPONSE))
                continue
            }

            if (toolsBlockedByScreenContext) {
                Log.i(TAG, "Screen-context tool proposal blocked; clean validation required")
                return Answer(
                    text = "",
                    grounded = false,
                    toolCallSeen = true,
                    retryWithoutScreen = true,
                )
            }

            // A call that already failed will fail again, and every round costs seconds
            if (!attempted.add("${call.name}:${call.arguments}")) {
                return fallback(lastResult, lastFailure, grounded, toolCallSeen)
            }

            val result = invoke(call)
            val failure = result.payload.optString("error").takeIf { it.isNotEmpty() }
            if (failure == null) {
                grounded = true
                lastResult = result
                if (result.action != null && result.autoRun) {
                    transcript.append(ChatFormat.toolResponseTurn(result.payload.toString()))
                    return Answer(
                        text = "",
                        grounded = true,
                        action = result.action,
                        actionLabel = result.actionLabel,
                        autoRun = true,
                        quiet = result.quiet,
                        toolCallSeen = true,
                    )
                }
                if (result.quiet) suppressStream = true
            } else {
                lastFailure = failure
            }

            transcript.append(ChatFormat.toolResponseTurn(result.payload.toString()))
        }

        return fallback(lastResult, lastFailure, grounded, toolCallSeen)
    }

    // Starts a fresh conversation when this one would no longer fit beside an answer
    private fun startOverIfFull(
        query: String,
        screenContext: String?,
        screenContextUnavailable: Boolean,
    ) {
        val context = engine.contextSize()
        if (context == 0) return
        val budget = context - MAX_ANSWER_TOKENS - OVERFLOW_MARGIN
        val inputLength = query.length + (screenContext?.length ?: 0) +
            if (screenContextUnavailable) SCREEN_UNAVAILABLE_MARKER_LENGTH else 0
        if (engine.countTokens(transcript.toString()) + inputLength / 2 > budget) {
            Log.i(TAG, "Transcript full, starting over")
            reset()
            // Rebuilding the system prompt here would stall the question that triggered the
            // overflow for twenty seconds; restoring it costs a file read.
            warmUp()
        }
    }

    // Anything concrete beats a bare "not available" when the model runs out of rounds
    private fun fallback(
        result: ToolResult?,
        failure: String?,
        grounded: Boolean,
        toolCallSeen: Boolean,
    ): Answer = when {
        result != null ->
            Answer(
                describe(result), true, result.action, result.actionLabel,
                result.autoRun, result.quiet, toolCallSeen,
            )
        failure != null -> Answer(failure, false, toolCallSeen = toolCallSeen)
        else -> Answer("", grounded, toolCallSeen = toolCallSeen)
    }

    private fun describe(result: ToolResult): String {
        val payload = result.payload
        payload.optString("result").takeIf { it.isNotEmpty() }?.let { return it }
        return payload.keys().asSequence().joinToString(", ") { "$it: ${payload.opt(it)}" }
    }

    private fun invoke(call: ToolCall): ToolResult {
        val tool = registry.find(call.name)
            ?: return ToolResult.failure("There is no tool called \"${call.name}\".")
        Log.i(TAG, "Validated tool call executing")
        return try {
            tool.execute(call.arguments)
        } catch (_: Exception) {
            Log.w(TAG, "Validated tool call threw")
            ToolResult.failure("The ${call.name} tool failed.")
        }
    }

    private data class ToolCall(val name: String, val arguments: JSONObject)

    private fun extractToolCall(raw: String): ToolCall? {
        val open = raw.indexOf(ChatFormat.TOOL_CALL_OPEN)
        if (open < 0) return null

        val body = raw.substring(open + ChatFormat.TOOL_CALL_OPEN.length)
            .substringBefore(ChatFormat.TOOL_CALL_CLOSE)
            .trim()
        return try {
            val json = JSONObject(body)
            val name = json.optString("name").trim()
            if (name.isEmpty()) return null
            ToolCall(name, json.optJSONObject("arguments") ?: JSONObject())
        } catch (error: Exception) {
            Log.w(TAG, "Ignoring malformed tool call")
            null
        }
    }

    private fun cleanAnswer(raw: String, hitTokenLimit: Boolean): String {
        val text = ChatFormat.stripThinking(raw)
            .substringBefore(ChatFormat.TOOL_CALL_OPEN)
            .replace(ChatFormat.TURN_END, "")
            .trim()
        if (!hitTokenLimit || text.isEmpty() || text.last() in SENTENCE_ENDINGS) return text
        val boundary = text.indexOfLast { it.isWhitespace() }
        if (boundary <= 0) return "$text…"
        val complete = text.substring(0, boundary)
            .trimEnd { it.isWhitespace() || it in TRAILING_FRAGMENT_PUNCTUATION }
        return if (complete.isEmpty()) "$text…" else "$complete…"
    }

    /**
     * Holds streamed text back until it is clear the model is writing prose rather than a
     * tool call, so the user never sees a burst of XML before the real answer.
     */
    private class StreamGate(private val emit: (String) -> Unit) {
        private val buffer = StringBuilder()
        private val held = StringBuilder()
        private var decided = false
        private var suppressing = false

        fun accept(text: String) {
            if (decided) {
                if (!suppressing) emitGuarded(text)
                return
            }
            buffer.append(text)
            val seen = ChatFormat.stripThinking(buffer.toString()).trimStart()
            if (seen.isEmpty()) return
            when {
                seen.startsWith(ChatFormat.TOOL_CALL_OPEN) -> {
                    decided = true
                    suppressing = true
                }
                seen.startsWith("<") -> Unit
                else -> {
                    decided = true
                    emitGuarded(seen)
                }
            }
        }

        /**
         * A model can narrate first and call a tool after, so even decided prose keeps
         * scanning: everything from a tool-call tag onwards stays off the screen.
         */
        private fun emitGuarded(chunk: String) {
            held.append(chunk)
            val text = held.toString()
            val tag = ChatFormat.TOOL_CALL_OPEN
            val at = text.indexOf(tag)
            if (at >= 0) {
                if (at > 0) emit(text.substring(0, at))
                suppressing = true
                held.setLength(0)
                return
            }
            var keep = 0
            for (length in minOf(tag.length - 1, text.length) downTo 1) {
                if (text.regionMatches(text.length - length, tag, 0, length)) {
                    keep = length
                    break
                }
            }
            if (text.length > keep) {
                emit(text.substring(0, text.length - keep))
                held.delete(0, text.length - keep)
            }
        }

        // Emits anything still held back because it never grew long enough to decide
        fun flushRemaining() {
            if (!decided && buffer.isNotEmpty()) {
                decided = true
                val remainder = ChatFormat.stripThinking(buffer.toString()).trim()
                if (remainder.isNotEmpty()) emit(remainder)
            }
            // A trailing tag fragment is markup, never answer text, so it is dropped.
        }
    }

    private companion object {
        // Three fits a two-step command plus a retry; the final round always answers.
        const val MAX_TOOL_CALLS = 3
        const val MAX_ANSWER_TOKENS = 320
        const val MAX_QUERY_CHARS = 512
        const val OVERFLOW_MARGIN = 64
        const val SCREEN_UNAVAILABLE_MARKER_LENGTH = 40
        const val NO_TOOLS_RESPONSE =
            "{\"error\":\"Tools are unavailable for this pass; answer in prose.\"}"
        const val SENTENCE_ENDINGS = ".!?…。！？)]}\"'»”"
        const val TRAILING_FRAGMENT_PUNCTUATION = ",;:-–—"
    }
}
