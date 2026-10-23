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
package apps.mosaicos.tabiti.tts

import android.content.Context
import android.media.AudioFormat
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.speech.tts.SynthesisCallback
import android.speech.tts.TextToSpeech
import android.util.Log
import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtLoggingLevel
import ai.onnxruntime.OrtSession
import app.mosaicos.models.IModelStore
import app.mosaicos.models.ModelCatalog
import apps.mosaicos.tabiti.engine.CoreTopology
import apps.mosaicos.tabiti.engine.ModelAccess
import apps.mosaicos.tabiti.engine.VerifiedModel
import java.nio.ByteBuffer
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

internal class TtsRuntime private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val guard = TtsNativeGuard(context)
    private val inferenceLock = Any()
    private val accessLock = Any()
    private val cancelLock = Any()
    private val generation = AtomicLong()
    private val statusLock = Any()
    private val statusWorker = Executors.newSingleThreadExecutor { task -> Thread(task, "TtsStatus") }
    private var status: Future<Boolean>? = null
    private val readiness = TtsReadyState()
    private val timer = Executors.newSingleThreadScheduledExecutor { task -> Thread(task, "TtsTimeout") }
    private val maintenance = Executors.newSingleThreadExecutor { task -> Thread(task, "TtsUnload") }
    private val access = ModelAccess(context, onLost = { stopAndUnload() })
    private var lease: VerifiedModel? = null
    private var modelBytes: ByteBuffer? = null
    private var environment: OrtEnvironment? = null
    private var session: OrtSession? = null
    private var running: OrtSession.RunOptions? = null
    private var idle: ScheduledFuture<*>? = null
    private var activity = 0L
    @Volatile private var lastState = Int.MIN_VALUE

    fun ready(): Boolean {
        if (guard.blocked) return false
        val first = !readiness.known()
        val pending = refreshStatus()
        if (first) runCatching { pending?.get(100, TimeUnit.MILLISECONDS) }
        return readiness.cached() && !guard.blocked
    }

    fun awaitReady(): Boolean = runCatching {
        // The store only notifies leaseholders, so an unloaded voice re-checks that it was not deleted.
        if (session == null) readiness.invalidate()
        refreshStatus()?.get(6, TimeUnit.SECONDS)
        !guard.blocked && readiness.cached()
    }.getOrDefault(false)

    private fun refreshStatus(): Future<Boolean>? = synchronized(statusLock) {
        if (readiness.fresh(SystemClock.elapsedRealtime())) null else {
            status?.takeUnless { it.isDone } ?: run {
                val ticket = readiness.ticket()
                statusWorker.submit<Boolean> {
                    val probe = ModelAccess(appContext)
                    val state = try { probe.state(ModelCatalog.HUNGARIAN_VOICE) }
                        catch (failure: Exception) { Log.w(TAG, "Voice status failed", failure); -1 }
                        finally { probe.close() }
                    val available = !guard.blocked && state == IModelStore.READY
                    if (state != lastState) Log.i(TAG, "Voice status $state blocked=${guard.blocked}")
                    lastState = state
                    readiness.complete(ticket, available, SystemClock.elapsedRealtime())
                }.also { status = it }
            }
        }
    }

    fun stop() {
        generation.incrementAndGet()
        synchronized(cancelLock) { runCatching { running?.setTerminate(true) } }
    }

    private fun stop(token: Long) {
        synchronized(cancelLock) {
            if (generation.compareAndSet(token, token + 1)) runCatching { running?.setTerminate(true) }
        }
    }

    fun stopAndUnload(onStopped: (Boolean) -> Unit = {}) {
        readiness.invalidate()
        stop()
        maintenance.execute {
            val success = synchronized(inferenceLock) { unload() }
            readiness.invalidate()
            runCatching { onStopped(success) }
        }
    }

    private fun checkpoint(token: Long) {
        if (generation.get() != token) throw CancellationException()
    }

    // The marker covers each load or utterance; exit history distinguishes native faults from process eviction.
    private fun <T> nativeCall(cleanup: Boolean = false, action: () -> T): T {
        guard.begin(cleanup)
        return try { action() } finally { guard.finish(true) }
    }

    private fun load(token: Long): OrtSession {
        session?.let { return it }
        check(ready())
        lease?.let { stale -> lease = null; runCatching { stale.close() } }
        val acquired = synchronized(accessLock) { access.acquire(ModelCatalog.HUNGARIAN_VOICE) }
            ?: run { readiness.invalidate(); error("Voice unavailable") }
        lease = acquired
        checkpoint(token)
        val duplicate = ParcelFileDescriptor.dup(acquired.descriptor.fileDescriptor)
        val mapped = ParcelFileDescriptor.AutoCloseInputStream(duplicate).use {
            it.channel.map(FileChannel.MapMode.READ_ONLY, 0, ModelCatalog.VOICE_SIZE)
        }
        modelBytes = mapped
        val created = nativeCall {
            val env = OrtEnvironment.getEnvironment(OrtLoggingLevel.ORT_LOGGING_LEVEL_FATAL, "TabitiTts")
            env.setTelemetry(false)
            environment = env
            OrtSession.SessionOptions().use { options ->
                options.setIntraOpNumThreads(((CoreTopology.strongCoreCount ?: 2) / 2).coerceIn(1, 2))
                options.setInterOpNumThreads(1)
                options.setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
                options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.NO_OPT)
                options.setCPUArenaAllocator(false)
                options.setMemoryPatternOptimization(false)
                options.addConfigEntry("session.intra_op.allow_spinning", "0")
                options.addConfigEntry("session.inter_op.allow_spinning", "0")
                options.setSessionLogLevel(OrtLoggingLevel.ORT_LOGGING_LEVEL_FATAL)
                options.disableProfiling()
                env.createSession(mapped, options)
            }
        }
        session = created
        check(created.inputNames == setOf("input", "input_lengths", "scales"))
        check(created.outputNames == setOf("output"))
        checkpoint(token)
        return created
    }

    private fun samples(current: OrtSession, ids: LongArray, rate: Int, token: Long): FloatArray = run {
        val env = checkNotNull(environment)
        OnnxTensor.createTensor(env, LongBuffer.wrap(ids), longArrayOf(1, ids.size.toLong())).use { input ->
            val lengthBuffer = LongBuffer.wrap(longArrayOf(ids.size.toLong()))
            OnnxTensor.createTensor(env, lengthBuffer, longArrayOf(1)).use { lengths ->
                val scales = floatArrayOf(AnnaVoice.NOISE_SCALE, AnnaVoice.lengthScale(rate), AnnaVoice.NOISE_W)
                OnnxTensor.createTensor(env, FloatBuffer.wrap(scales), longArrayOf(3)).use { scale ->
                    val options = OrtSession.RunOptions()
                    try {
                        synchronized(cancelLock) { checkpoint(token); running = options }
                        current.run(mapOf("input" to input, "input_lengths" to lengths, "scales" to scale), options)
                            .use { result ->
                                val output = result[0] as? OnnxTensor ?: error("Voice output unavailable")
                                check(output.info.type == OnnxJavaType.FLOAT)
                                val count = checkNotNull(AnnaVoice.sampleCount(output.info.shape))
                                val buffer = output.floatBuffer
                                check(buffer.remaining().toLong() == count)
                                FloatArray(buffer.remaining()).also { buffer.get(it) }
                            }
                    } finally {
                        synchronized(cancelLock) { running = null; options.close() }
                    }
                }
            }
        }
    }

    fun speak(text: String, rate: Int, callback: SynthesisCallback, active: () -> Boolean) =
        synchronized(inferenceLock) {
        val token = generation.incrementAndGet()
        val activityToken = ++activity
        val timedOut = AtomicBoolean()
        idle?.cancel(false)
        idle = null
        val originalPriority = Process.getThreadPriority(Process.myTid())
        try {
            if (!active()) throw CancellationException()
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            require(text.length <= TextToSpeech.getMaxSpeechInputLength())
            val sentences = HungarianPhonemizer.batches(text).iterator()
            check(sentences.hasNext() && awaitReady())
            val chunkSize = minOf(callback.maxBufferSize, 8192).let { it - it % 2 }
            check(chunkSize >= 2)
            val current = load(token)
            checkpoint(token)
            check(callback.start(AnnaVoice.SAMPLE_RATE, AudioFormat.ENCODING_PCM_16BIT, 1) == TextToSpeech.SUCCESS)
            var totalSamples = 0L
            var inferenceMillis = 0L
            nativeCall {
                while (sentences.hasNext()) for (sentence in sentences.next()) {
                    checkpoint(token)
                    check(!guard.blocked && inferenceMillis <= 120_000L)
                    val started = SystemClock.elapsedRealtime()
                    val deadline = timer.schedule({ timedOut.set(true); stop(token) }, 20, TimeUnit.SECONDS)
                    val audio = try { samples(current, AnnaVoice.ids(sentence), rate, token) }
                        finally { deadline.cancel(false); inferenceMillis += SystemClock.elapsedRealtime() - started }
                    checkpoint(token)
                    check(inferenceMillis <= 120_000L)
                    totalSamples += audio.size
                    check(totalSamples <= AnnaVoice.SAMPLE_RATE * 180L)
                    var peak = 0.01f
                    for (sample in audio) { check(sample.isFinite()); peak = maxOf(peak, abs(sample)) }
                    val scale = 32767f / peak
                    val bytes = ByteArray(chunkSize)
                    var position = 0
                    while (position < audio.size) {
                        checkpoint(token)
                        val count = minOf(bytes.size / 2, audio.size - position)
                        for (index in 0 until count) {
                            val pcm = (audio[position + index] * scale).toInt().coerceIn(-32768, 32767)
                            bytes[index * 2] = pcm.toByte()
                            bytes[index * 2 + 1] = (pcm shr 8).toByte()
                        }
                        if (callback.audioAvailable(bytes, 0, count * 2) != TextToSpeech.SUCCESS) {
                            throw CancellationException()
                        }
                        position += count
                    }
                }
            }
            checkpoint(token)
            callback.done()
        } catch (failure: Throwable) {
            runCatching { callback.error() }
            val failed = timedOut.get() || TtsFailurePolicy.unload(failure, generation.get() != token)
            // Only the type and stack are logged, because exception messages can quote the text being read.
            if (failed) Log.w(TAG, "Hungarian synthesis failed",
                Throwable(failure.javaClass.name).apply { stackTrace = failure.stackTrace })
            // A hung sentence is a real failure, and a cancelled cold load must not keep its lease.
            if (failed || session == null) unload()
        } finally {
            runCatching { Process.setThreadPriority(originalPriority) }
            idle = timer.schedule({ maintenance.execute { synchronized(inferenceLock) {
                if (activity == activityToken) unload()
            } } },
                60, TimeUnit.SECONDS)
        }
    }

    private fun unload(): Boolean {
        activity++
        idle?.cancel(false)
        idle = null
        var success = true
        val current = session
        session = null
        if (current != null) success = runCatching { nativeCall(cleanup = true) { current.close() } }.isSuccess
        environment = null
        modelBytes = null
        val previous = lease
        lease = null
        if (previous != null) success = runCatching { previous.close() }.isSuccess && success
        synchronized(accessLock) { runCatching { access.close() } }
        return success
    }

    companion object {
        private val initializer = Executors.newSingleThreadExecutor { task -> Thread(task, "TtsInit") }
        private const val TAG = "TabitiTts"
        fun initialize(context: Context, ready: (TtsRuntime) -> Unit) {
            initializer.execute {
                runCatching { ready(get(context)) }.onFailure { Log.w(TAG, "Voice runtime failed to start", it) }
            }
        }
        @Volatile private var instance: TtsRuntime? = null
        fun get(context: Context): TtsRuntime = instance ?: synchronized(this) {
            instance ?: TtsRuntime(context.applicationContext).also { instance = it }
        }
    }
}
