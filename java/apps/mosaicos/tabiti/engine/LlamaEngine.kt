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

import android.content.Context
import android.util.AtomicFile
import android.system.Os
import android.util.Log
import org.json.JSONObject
import app.mosaicos.models.ModelCatalog
import java.security.MessageDigest
import java.io.File

private const val TAG = "LlamaEngine"

internal class EngineFailure(cause: Throwable) : IllegalStateException("Engine unavailable", cause)

/**
 * Owns the native model handle.
 *
 * Every method except [cancel] and [cancelAll] must run on the single inference thread.
 */
internal class LlamaEngine(
    private val context: Context,
    private val model: VerifiedModel,
    private val stateDir: File,
    // Remember the requested policy after fallback to avoid repeating a failed repack load on every request.
    val repackRequested: Boolean,
) {
    private var repackEnabled = repackRequested
    private var warmPrompt: String? = null
    private var closed = false
    private var lastWarmRestore: TabitiPerf.WarmRestore? = null

    private val handleLock = Any()

    @Volatile
    private var handle = 0L

    @Volatile
    private var activeInference = InferenceKind.IDLE

    @Volatile
    private var answerCancellationPending = false

    @Volatile
    private var shutdownRequested = false

    val isLoaded: Boolean get() = handle != 0L

    fun load(): Boolean = synchronized(handleLock) {
        if (closed) return@synchronized false
        if (handle != 0L) return@synchronized true
        val started = android.os.SystemClock.elapsedRealtime()
        var cpu = "none"
        var repackFallback = false
        try {
            val verification = runCatching { ModelCatalog.verify(model.descriptor, model.spec) }.exceptionOrNull()
            if (verification != null) {
                if (verification is IllegalArgumentException || verification is IllegalStateException) model.corrupt()
                Log.e(TAG, "Model descriptor verification failed")
                return@synchronized false
            }
            // runCatching also covers UnsatisfiedLinkError: a missing libmosaicllm.so must leave
            // the assistant unavailable, not take the engine process down.
            val loaded = runCatching {
                cpu = LlamaBridge.nativeCpuVariant()
                var result = loadNative(repackEnabled)
                if (result == 0L && repackEnabled) {
                    repackEnabled = false
                    repackFallback = true
                    result = loadNative(false)
                }
                result
            }.onFailure { Log.e(TAG, "Native load threw", it) }.getOrDefault(0L)
            if (loaded == 0L) {
                Log.e(TAG, "Could not load ${model.spec.id}")
                return@synchronized false
            }
            handle = loaded
            recordPerformance()
            Log.i(TAG, "Loaded ${model.spec.id} in ${android.os.SystemClock.elapsedRealtime() - started} ms")
            true
        } finally {
            val elapsed = android.os.SystemClock.elapsedRealtime() - started
            TabitiPerf.current?.let { it.loadMs += elapsed }
            TabitiPerf.engineLoad(context, elapsed, cpu, repackEnabled, repackFallback)
        }
    }

    private fun loadNative(repack: Boolean): Long = runCatching {
        LlamaBridge.nativeLoad(model.descriptor.fd, CONTEXT_TOKENS, threadCount(), batchThreadCount(), repack,
            CoreTopology.strongCoreMask)
    }.onFailure { Log.e(TAG, "Native load threw", it) }.getOrDefault(0L)

    fun recordPerformance() {
        TabitiPerf.current?.let {
            if (handle != 0L) it.configuration = LlamaBridge.nativeConfiguration(handle)
            it.priorWarm = lastWarmRestore
        }
    }

    fun unload() {
        synchronized(handleLock) {
            if (closed) return
            val current = handle
            handle = 0L
            closed = true
            try {
                if (current != 0L) LlamaBridge.nativeFree(current)
            } finally {
                model.close()
            }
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
            if (!answerOnly) shutdownRequested = true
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
        put("configuration", "ctx=$CONTEXT_TOKENS;kv=f16;" + LlamaBridge.nativeConfiguration(handle))
        put("format", LlamaBridge.nativeCacheFormat())
    }

    private fun identityKey(metadata: JSONObject): String = ModelCatalog.sha256(
        listOf("modelDigest", "promptDigest", "configuration", "format")
            .joinToString("\n") { metadata.getString(it) }.toByteArray(Charsets.UTF_8))

    private fun hashFile(file: File): String {
        val stat = Os.stat(file.absolutePath)
        val stamp = listOf(stat.st_dev, stat.st_ino, stat.st_size, stat.st_mtim.tv_sec, stat.st_mtim.tv_nsec,
            stat.st_ctim.tv_sec, stat.st_ctim.tv_nsec)
        verifiedHashes[stamp]?.let { return it }
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1024 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        val after = Os.stat(file.absolutePath)
        check(stamp == listOf(after.st_dev, after.st_ino, after.st_size, after.st_mtim.tv_sec,
            after.st_mtim.tv_nsec, after.st_ctim.tv_sec, after.st_ctim.tv_nsec))
        val hash = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        if (verifiedHashes.size >= 4) verifiedHashes.clear()
        verifiedHashes[stamp] = hash
        return hash
    }

    fun restoreWarmState(prompt: String): Boolean {
        warmPrompt = prompt
        if (handle == 0L || shutdownRequested) return false
        val started = android.os.SystemClock.elapsedRealtime()
        val identity = cacheIdentity(prompt)
        val key = identityKey(identity)
        val file = File(stateDir, "warm-$key.state")
        val metadata = File(stateDir, "warm-$key.json")
        var reason = "missing"
        val restored = runCatching {
            check(metadata.length() in 1..4096L)
            reason = "metadata"
            val stored = JSONObject(metadata.readText(Charsets.UTF_8))
            check(stored.getString("identity") == key && identityKey(stored) == key)
            reason = "size"
            check(file.length() == stored.getLong("size") && file.length() in 1..536_870_912L)
            reason = "checksum"
            check(hashFile(file) == stored.getString("sha256"))
            reason = "native"
            LlamaBridge.nativeRestoreState(handle, file.absolutePath, prompt)
        }.getOrDefault(false)
        if (!restored) {
            file.delete()
            metadata.delete()
            LlamaBridge.nativeReset(handle)
        }
        val measurement = TabitiPerf.WarmRestore(restored, android.os.SystemClock.elapsedRealtime() - started)
        lastWarmRestore = measurement
        TabitiPerf.current?.restore(measurement)
        Log.i(TAG, "Warm restore hit=$restored reason=${if (restored) "valid" else reason} " +
            "ms=${android.os.SystemClock.elapsedRealtime() - started}")
        return restored
    }

    fun saveWarmState(prompt: String) {
        if (handle == 0L || shutdownRequested) return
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

    fun isCached(text: String): Boolean {
        return try { handle != 0L && LlamaBridge.nativeIsCached(handle, text) }
        catch (failure: Throwable) { throw EngineFailure(failure) }
    }

    fun contextSize(): Int {
        val current = handle
        return try { if (current == 0L) 0 else LlamaBridge.nativeContextSize(current) }
        catch (failure: Throwable) { throw EngineFailure(failure) }
    }

    // Must run on the inference thread
    fun countTokens(text: String): Int {
        val current = handle
        return try { if (current == 0L) 0 else LlamaBridge.nativeTokenCount(current, text) }
        catch (failure: Throwable) { throw EngineFailure(failure) }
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
            if (loaded == 0L || shutdownRequested) return ""
            if (isAnswer && answerCancellationPending) {
                Log.i(TAG, "User answer cancelled before generation")
                return ""
            }
            LlamaBridge.nativeClearCancel(loaded)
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
                ChatFormat.TOOL_CALL_OPEN,
                stopStrings,
                listener,
            ).decodeToString()
        } catch (failure: Throwable) {
            throw EngineFailure(failure)
        } finally {
            try {
                if (LlamaBridge.nativeNeedsRestore(current)) {
                    val prefix = warmPrompt
                    if (prefix != null) restoreWarmState(prefix) else LlamaBridge.nativeReset(current)
                }
                TabitiPerf.current?.generation(isAnswer, LlamaBridge.nativeGenerationTimings(current))
            } catch (failure: Throwable) {
                throw EngineFailure(failure)
            } finally { activeInference = InferenceKind.IDLE }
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
        val verifiedHashes = mutableMapOf<List<Long>, String>()
        enum class InferenceKind {
            IDLE,
            WARM_UP,
            ANSWER,
        }

        const val CONTEXT_TOKENS = 8192

        const val FALLBACK_THREADS = 4

        const val MAX_THREADS = 6

        const val TEMPERATURE = 0.6f
        const val TOP_P = 0.85f
        const val TOP_K = 20
        const val PRESENCE_PENALTY = 1.0f
    }
}
