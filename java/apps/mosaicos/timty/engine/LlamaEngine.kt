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
package apps.mosaicos.timty.engine

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import org.json.JSONObject
import app.mosaicos.models.ModelCatalog
import java.security.MessageDigest
import java.io.File

private const val TAG = "LlamaEngine"

/**
 * Owns the native model handle.
 *
 * Every method except [cancel] and [cancelAll] must run on the single inference thread.
 */
internal class LlamaEngine(
    private val context: Context,
    private val model: VerifiedModel,
    private val stateDir: File,
) {
    private var marker: File? = null
    private var closed = false
    private var failed = false

    private val handleLock = Any()

    @Volatile
    private var handle = 0L

    @Volatile
    private var activeInference = InferenceKind.IDLE

    @Volatile
    private var answerCancellationPending = false

    val isLoaded: Boolean get() = handle != 0L

    fun load(): Boolean = synchronized(handleLock) {
        if (closed) return@synchronized false
        if (handle != 0L) return@synchronized true
        val started = android.os.SystemClock.elapsedRealtime()
        // runCatching also covers UnsatisfiedLinkError: a missing libmosaicllm.so must leave
        // the assistant unavailable, not take the engine process down.
        val loaded = runCatching {
            ModelCatalog.verify(model.descriptor, model.spec)
            marker = ModelRuntime.begin(context, model.spec)
            LlamaBridge.nativeLoad(
                model.descriptor.fd, CONTEXT_TOKENS, threadCount(), batchThreadCount()
            )
        }.onFailure { Log.e(TAG, "Native load threw", it) }.getOrDefault(0L)
        if (loaded == 0L) {
            corrupt()
            Log.e(TAG, "Could not load ${model.spec.id}")
            return@synchronized false
        }
        handle = loaded
        Log.i(TAG, "Loaded ${model.spec.id} in ${android.os.SystemClock.elapsedRealtime() - started} ms")
        true
    }

    fun corrupt() {
        failed = true
        model.corrupt()
        stateDir.listFiles()?.forEach { it.delete() }
    }

    fun unload() {
        synchronized(handleLock) {
            if (closed) return
            val current = handle
            handle = 0L
            if (current != 0L) LlamaBridge.nativeFree(current)
            model.close()
            closed = true
            if (!failed) marker?.delete()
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

    private fun cacheIdentity(prompt: String): JSONObject = JSONObject().apply {
        put("modelDigest", model.spec.verity)
        put("promptDigest", ModelCatalog.sha256(prompt.toByteArray(Charsets.UTF_8)))
        put("configuration", "ctx=$CONTEXT_TOKENS;batch=256;ubatch=256;kv=f16;flash=auto;cpu")
        put("format", "llama-b10737-seq3-session10-mosaic-cache2")
    }

    private fun identityKey(metadata: JSONObject): String = ModelCatalog.sha256(
        listOf("modelDigest", "promptDigest", "configuration", "format")
            .joinToString("\n") { metadata.getString(it) }.toByteArray(Charsets.UTF_8))

    private fun hashFile(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1024 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    fun restoreWarmState(prompt: String): Boolean {
        if (handle == 0L) return false
        val identity = cacheIdentity(prompt)
        val key = identityKey(identity)
        val file = File(stateDir, "warm-$key.state")
        val metadata = File(stateDir, "warm-$key.json")
        val restored = runCatching {
            check(metadata.length() in 1..4096L)
            val stored = JSONObject(metadata.readText(Charsets.UTF_8))
            check(stored.getString("identity") == key && identityKey(stored) == key)
            check(file.length() == stored.getLong("size") && file.length() in 1..536_870_912L)
            check(hashFile(file) == stored.getString("sha256"))
            LlamaBridge.nativeRestoreState(handle, file.absolutePath, prompt)
        }.getOrDefault(false)
        if (!restored) {
            file.delete()
            metadata.delete()
            LlamaBridge.nativeReset(handle)
        }
        return restored
    }

    fun saveWarmState(prompt: String) {
        if (handle == 0L) return
        runCatching {
            check(stateDir.isDirectory || stateDir.mkdirs())
            val metadata = cacheIdentity(prompt)
            val key = identityKey(metadata)
            val file = File(stateDir, "warm-$key.state")
            val metadataFile = File(stateDir, "warm-$key.json")
            stateDir.listFiles()?.forEach { if (it != file && it != metadataFile) it.delete() }
            check(LlamaBridge.nativeSaveState(handle, file.absolutePath))
            check(file.length() in 1..536_870_912L)
            metadata.put("identity", key)
            metadata.put("size", file.length())
            metadata.put("sha256", hashFile(file))
            val atomic = AtomicFile(metadataFile)
            val output = atomic.startWrite()
            try {
                output.write(metadata.toString().toByteArray(Charsets.UTF_8))
                atomic.finishWrite(output)
            } catch (failure: Throwable) {
                atomic.failWrite(output)
                throw failure
            }
        }.onFailure { Log.w(TAG, "Warm state save unavailable") }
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
