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

import android.util.Log
import java.io.File

private const val TAG = "LlamaEngine"

/**
 * Owns the native model handle.
 *
 * Every method except [cancel] and [cancelAll] must run on the single inference thread.
 */
internal class LlamaEngine(private val modelFile: File, private val stateDir: File) {

    private val handleLock = Any()

    @Volatile
    private var handle = 0L

    @Volatile
    private var activeInference = InferenceKind.IDLE

    @Volatile
    private var answerCancellationPending = false

    val isLoaded: Boolean get() = handle != 0L

    fun load(): Boolean = synchronized(handleLock) {
        if (handle != 0L) return@synchronized true
        val started = android.os.SystemClock.elapsedRealtime()
        // runCatching also covers UnsatisfiedLinkError: a missing libmosaicllm.so must leave
        // the assistant unavailable, not take the engine process down.
        val loaded = runCatching {
            LlamaBridge.nativeLoad(
                modelFile.absolutePath, CONTEXT_TOKENS, threadCount(), batchThreadCount()
            )
        }.onFailure { Log.e(TAG, "Native load threw", it) }.getOrDefault(0L)
        if (loaded == 0L) {
            Log.e(TAG, "Could not load ${modelFile.name}")
            return@synchronized false
        }
        handle = loaded
        Log.i(TAG, "Loaded ${modelFile.name} in ${android.os.SystemClock.elapsedRealtime() - started} ms")
        true
    }

    fun unload() {
        synchronized(handleLock) {
            val current = handle
            if (current == 0L) return
            handle = 0L
            LlamaBridge.nativeFree(current)
            Log.i(TAG, "Unloaded ${modelFile.name}")
        }
    }

    fun cancel() {
        cancelActive(answerOnly = true)
    }

    fun cancelAll() {
        cancelActive(answerOnly = false)
    }

    fun beginUserRequest() {
        synchronized(handleLock) {
            answerCancellationPending = false
        }
    }

    private fun cancelActive(answerOnly: Boolean) {
        synchronized(handleLock) {
            answerCancellationPending = true
            val active = activeInference
            if (active == InferenceKind.IDLE) return
            if (answerOnly && active != InferenceKind.ANSWER) {
                Log.i(TAG, "Warm-up prefill preserved while the pending answer was cancelled")
                return
            }
            val current = handle
            if (current == 0L) return
            if (active == InferenceKind.WARM_UP) {
                Log.w(TAG, "Warm-up prefill cancellation requested by reset or shutdown")
            }
            LlamaBridge.nativeCancel(current)
        }
    }

    /**
     * Restores the prefilled system prompt from disk instead of recomputing it.
     *
     * Prefill runs at roughly 30 tokens per second on these devices, so rebuilding the
     * prompt costs around twenty seconds; reading back its KV cache costs a fraction of
     * that. The file name pins the model and context size, and the native side additionally
     * refuses any file that does not tokenize to exactly this prompt.
     */
    fun restoreWarmState(prompt: String): Boolean {
        val current = handle
        val file = warmStateFile()
        if (current == 0L) {
            Log.i(TAG, "Warm state restore skipped: engine not loaded")
            return false
        }
        if (!file.isFile) {
            Log.i(TAG, "Warm state file absent: ${file.name}")
            return false
        }
        val started = android.os.SystemClock.elapsedRealtime()
        val restored = try {
            LlamaBridge.nativeRestoreState(current, file.absolutePath, prompt)
        } catch (error: Throwable) {
            Log.w(TAG, "Warm state restore failed", error)
            if (!file.delete()) Log.w(TAG, "Could not delete failed warm state ${file.name}")
            return false
        }
        if (restored) {
            Log.i(TAG, "Warm state restored in ${android.os.SystemClock.elapsedRealtime() - started} ms")
        } else {
            Log.w(TAG, "Warm state validation rejected: ${file.name}")
            if (!file.delete()) Log.w(TAG, "Could not delete rejected warm state ${file.name}")
        }
        return restored
    }

    fun saveWarmState() {
        val current = handle
        if (current == 0L) {
            Log.i(TAG, "Warm state save skipped: engine not loaded")
            return
        }
        if (!stateDir.isDirectory && !stateDir.mkdirs()) {
            Log.w(TAG, "Warm state save skipped: could not create $stateDir")
            return
        }
        val file = warmStateFile()
        // Only one warm state is ever useful, and each is tens of megabytes.
        stateDir.listFiles()?.forEach { if (it != file) it.delete() }
        val started = android.os.SystemClock.elapsedRealtime()
        val saved = runCatching { LlamaBridge.nativeSaveState(current, file.absolutePath) }
            .onFailure { Log.w(TAG, "Saving warm state threw", it) }
            .getOrDefault(false)
        val savedBytes = file.length()
        if (saved && file.isFile && savedBytes > 0L) {
            Log.i(
                TAG,
                "Warm state save succeeded: ${file.name}, $savedBytes bytes in " +
                    "${android.os.SystemClock.elapsedRealtime() - started} ms"
            )
        } else if (saved) {
            Log.w(TAG, "Warm state save skipped: file verification failed")
        } else {
            Log.w(TAG, "Warm state save skipped: native cache unavailable or write failed")
        }
    }

    // Keyed so a different model, size or context can never load the wrong cache
    private fun warmStateFile(): File {
        val key = "${modelFile.name}:${modelFile.length()}:$CONTEXT_TOKENS"
        return File(stateDir, "warm-%08x.state".format(key.hashCode()))
    }

    fun contextSize(): Int {
        val current = handle
        return if (current == 0L) 0 else LlamaBridge.nativeContextSize(current)
    }

    // Must run on the inference thread
    fun countTokens(text: String): Int {
        val current = handle
        return if (current == 0L) 0 else LlamaBridge.nativeTokenCount(current, text)
    }

    // Must run on the inference thread; the next question starts from a clean context
    fun reset() {
        val current = handle
        if (current != 0L) LlamaBridge.nativeReset(current)
    }

    fun generate(
        prompt: String,
        maxTokens: Int,
        stopStrings: Array<String>,
        listener: LlamaBridge.TokenListener?,
    ): String {
        val isAnswer = maxTokens > 0
        val current = synchronized(handleLock) {
            val loaded = handle
            if (loaded == 0L) return ""
            if (isAnswer && answerCancellationPending) {
                Log.i(TAG, "User answer cancelled before generation")
                return ""
            }
            activeInference = if (isAnswer) InferenceKind.ANSWER else InferenceKind.WARM_UP
            loaded
        }
        val started = android.os.SystemClock.elapsedRealtime()
        val result = try {
            LlamaBridge.nativeGenerate(
                current,
                prompt,
                maxTokens,
                TEMPERATURE,
                TOP_P,
                TOP_K,
                PRESENCE_PENALTY,
                stopStrings,
                listener,
            )
        } finally {
            activeInference = InferenceKind.IDLE
        }
        // Pairs with the token counts logged by the JNI, so a slow answer can be pinned on
        // either prefill or decode rather than guessed at.
        Log.i(TAG, "Round took ${android.os.SystemClock.elapsedRealtime() - started} ms")
        return result
    }

    private fun threadCount(): Int =
        (CoreTopology.strongCoreCount ?: FALLBACK_THREADS)
            .coerceIn(2, minOf(Runtime.getRuntime().availableProcessors(), MAX_THREADS))

    private fun batchThreadCount(): Int = threadCount()

    private companion object {
        enum class InferenceKind {
            IDLE,
            WARM_UP,
            ANSWER,
        }

        const val CONTEXT_TOKENS = 4096

        const val FALLBACK_THREADS = 4

        const val MAX_THREADS = 6

        const val TEMPERATURE = 0.6f
        const val TOP_P = 0.85f
        const val TOP_K = 20
        const val PRESENCE_PENALTY = 1.0f
    }
}
