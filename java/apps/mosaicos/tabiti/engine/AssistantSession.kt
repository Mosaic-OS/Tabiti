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
package apps.mosaicos.tabiti.engine

import android.content.Intent
import android.util.Log
import apps.mosaicos.tabiti.tools.ToolRegistry
import apps.mosaicos.tabiti.tools.ToolResult
import apps.mosaicos.tabiti.tools.ToolRequests
import apps.mosaicos.tabiti.tools.legacyArguments
import apps.mosaicos.tabiti.tools.validate
import org.json.JSONObject
import java.time.ZonedDateTime

internal class ContextFullException : IllegalStateException()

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
)


internal class AssistantSession(
    private val engine: LlamaEngine,
    private val registry: ToolRegistry,
) {

    private val transcript = StringBuilder(systemTurn())
    private var transcriptHasScreenText = false

    private fun systemTurn(): String =
        ChatFormat.turn("system", ChatFormat.systemPrompt(registry))

    fun canForget(): Boolean {
        val system = systemTurn()
        return EnginePolicy.canForget(transcript.toString(), system, engine.isCached(system))
    }

    // Must run on the inference thread, like everything else touching the engine
    fun reset() {
        ToolRequests.resetHandles()
        transcript.setLength(0)
        transcript.append(systemTurn())
        transcriptHasScreenText = false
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
        if (isFresh) Log.i(TAG, "System prefix tokens=${engine.countTokens(text)}")
        if (isFresh && engine.restoreWarmState(text)) return
        engine.generate(text, 0, emptyArray(), null)
        if (isFresh) engine.saveWarmState(text)
    }

    fun run(request: AssistantRequest, isActive: () -> Boolean, onToken: (String) -> Unit): Answer {
        if (request.query.length > MAX_QUERY_CHARS) {
            return Answer(ToolRequests.unavailable().payload.getString("error"), false)
        }
        val query = request.query
        val screenContext = request.screenContext?.take(MAX_SCREEN_CONTEXT_CHARS)
        startOverIfFull(query, screenContext, request.screenContextUnavailable)
        if (screenContext != null) transcriptHasScreenText = true
        ToolRequests.modelPath(transcriptHasScreenText)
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
            val streamed = StringBuilder()
            onToken("")
            val cue = ChatFormat.assistantCue()
            var generatedPieces = 0
            val prompt = transcript.toString() + cue
            // Tool results can outgrow even a fresh conversation within one question.
            val context = engine.contextSize()
            if (context > 0 && engine.countTokens(prompt) + MAX_ANSWER_TOKENS + OVERFLOW_MARGIN >= context) {
                throw ContextFullException()
            }
            val raw = engine.generate(
                prompt = prompt,
                maxTokens = MAX_ANSWER_TOKENS,
                stopStrings = arrayOf(ChatFormat.TOOL_CALL_CLOSE, ChatFormat.TURN_END),
                listener = if (suppressStream) null else LlamaBridge.TokenListener {
                    generatedPieces++
                    streamed.append(it.decodeToString())
                    onToken(AnswerText.preview(streamed.toString()))
                },
            )
            
            transcript.append(cue).append(raw)

            val call = extractToolCall(raw)
            if (call != null) toolCallSeen = true
            if (call != null) transcript.append(ChatFormat.TOOL_CALL_CLOSE)
            transcript.append(ChatFormat.TURN_END).append('\n')
            if (!isActive()) return Answer("", false)

            if (call == null || isFinalRound) {
                val hitTokenLimit = generatedPieces >= MAX_ANSWER_TOKENS ||
                    engine.countTokens(raw) >= MAX_ANSWER_TOKENS
                val text = cleanAnswer(raw, hitTokenLimit)
                if (text.isNotEmpty()) {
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

            onToken("")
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

            // A call that already failed will fail again, and every round costs seconds
            if (!attempted.add("${call.name}:${call.arguments}")) {
                return fallback(lastResult, lastFailure, grounded, toolCallSeen)
            }

            val result = invoke(call)
            if (result.action != null) {
                transcript.append(ChatFormat.toolResponseTurn(result.payload.toString()))
                return Answer("", true, result.action, result.actionLabel,
                    result.autoRun, toolCallSeen = true)
            }
            val failure = result.payload.optString("error").takeIf { it.isNotEmpty() }
            if (failure == null) {
                grounded = true
                lastResult = result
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
            if (!tool.requiresTrustedInput) {
                // Screen text may steer arguments, so only pure lookups run while it is in the transcript.
                if (transcriptHasScreenText && tool.name !in READ_ONLY_TOOLS) return ToolRequests.unavailable()
                if (tool.name == "set_feature") ToolRequests.markEffectAttempted()
                TabitiPerf.current?.let { it.toolCalls++ }
                return tool.execute(tool.legacyArguments(call.arguments))
            }
            if (!tool.validate(call.arguments)) return ToolRequests.unavailable()
            ToolRequests.invoke(false) {
                TabitiPerf.current?.let { it.toolCalls++ }
                ToolRequests.wrap(tool.execute(call.arguments), true)
            }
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
            val name = json.opt("name") as? String ?: return null
            if (name.length !in 1..64) return null
            if (registry.find(name)?.requiresTrustedInput == true &&
                json.keys().asSequence().any { it != "name" && it != "arguments" }
            ) return null
            val arguments = if (json.has("arguments")) {
                json.optJSONObject("arguments") ?: return null
            } else JSONObject()
            ToolCall(name, arguments)
        } catch (error: Exception) {
            Log.w(TAG, "Ignoring malformed tool call")
            null
        }
    }

    private fun cleanAnswer(raw: String, hitTokenLimit: Boolean): String {
        val text = AnswerText.visible(raw)
        if (!hitTokenLimit || text.isEmpty() || text.last() in SENTENCE_ENDINGS) return text
        val boundary = text.indexOfLast { it.isWhitespace() }
        if (boundary <= 0) return "$text…"
        val complete = text.substring(0, boundary)
            .trimEnd { it.isWhitespace() || it in TRAILING_FRAGMENT_PUNCTUATION }
        return if (complete.isEmpty()) "$text…" else "$complete…"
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
        val READ_ONLY_TOOLS = setOf("get_time", "calculate", "convert_units", "find_apps")
    }
}
