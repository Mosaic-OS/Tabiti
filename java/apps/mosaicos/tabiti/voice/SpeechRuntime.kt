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
package apps.mosaicos.tabiti.voice

import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.ServiceSpecificException
import android.os.SystemClock
import android.util.Log
import apps.mosaicos.tabiti.IAssistantService
import apps.mosaicos.tabiti.engine.CoreTopology
import apps.mosaicos.tabiti.engine.EnginePolicy
import apps.mosaicos.tabiti.engine.ModelAccess
import apps.mosaicos.tabiti.engine.ModelRuntime
import apps.mosaicos.tabiti.engine.VerifiedModel
import apps.mosaicos.tabiti.tools.ToolSettings
import java.util.concurrent.ConcurrentHashMap

internal object SpeechRuntime {
    private val main = Handler(Looper.getMainLooper())
    private val jobs = ConcurrentHashMap.newKeySet<SpeechCancellation>()
    private val lock = Any()
    private val stoppedModels = mutableMapOf<String, Int>()
    private var access: ModelAccess? = null
    @Volatile private var model: VerifiedModel? = null
    private var language: String? = null
    private var handle = 0L
    private var lastUse = 0L
    @Volatile private var keepMillis = 60_000L
    private var observingLanguage = false
    private val localeChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { invalidate() }
    }
    @Volatile private var generation = 0L
    val hasPendingWork: Boolean get() = jobs.isNotEmpty()
    private val expire = Runnable {
        val expected = generation
        ModelRuntime.inference.execute {
            if (generation == expected && !hasPendingWork &&
                SystemClock.elapsedRealtime() - lastUse >= keepMillis) runCatching { drop() }
        }
    }

    fun register(job: SpeechCancellation): Boolean = synchronized(lock) {
        if (jobs.size >= 4) false else jobs.add(job)
    }

    fun unregister(job: SpeechCancellation) { jobs.remove(job) }

    fun cancelAll() { jobs.forEach { it.cancel() } }

    fun stop(id: String, completed: (Boolean) -> Unit) {
        val needsRelease = synchronized(lock) {
            if (!EnginePolicy.stopSpeech(id, model?.spec?.id, jobs.map { it.modelId })) false else {
                stoppedModels[id] = (stoppedModels[id] ?: 0) + 1
                jobs.filter { it.modelId == id }.forEach { it.cancel() }
                true
            }
        }
        if (!needsRelease) { completed(true); return }
        ModelRuntime.inference.execute {
            val success = runCatching { if (model?.spec?.id == id) drop() }.isSuccess
            synchronized(lock) {
                val count = (stoppedModels[id] ?: 1) - 1
                if (count == 0) stoppedModels.remove(id) else stoppedModels[id] = count
            }
            completed(success)
        }
    }

    fun invalidate() {
        cancelAll()
        ModelRuntime.inference.execute { runCatching { drop() } }
    }

    fun drop() {
        main.removeCallbacks(expire)
        generation++
        val current = handle
        handle = 0L
        val held = model
        model = null
        language = null
        try {
            if (current != 0L) WhisperBridge.nativeFree(current)
        } finally {
            try { held?.close() } finally {
                access?.close()
                access = null
            }
        }
    }

    fun transcribe(context: Context, pcm: FloatArray, endpointMs: Long, queuedAt: Long,
        job: SpeechCancellation): String {
        val timings = longArrayOf(0L, -1L, -1L, 0L)
        var id = "none"
        var tag = "unknown"
        var cpu = "none"
        val queueMs = SystemClock.elapsedRealtime() - queuedAt
        main.removeCallbacks(expire)
        generation++
        // Large phones keep Whisper as long as the chat engine's screen-on idle timer.
        keepMillis = if (ToolSettings.largeMemory(context)) 300_000L else 60_000L
        try {
            if (job.cancelled.get() || !ModelRuntime.prepare()) return ""
            if (!observingLanguage) {
                observingLanguage = runCatching {
                    context.registerReceiver(localeChanges, IntentFilter(Intent.ACTION_LOCALE_CHANGED),
                        Context.RECEIVER_NOT_EXPORTED)
                }.isSuccess
            }
            val selectedLanguage = SpeechLanguage.ENGLISH
            tag = selectedLanguage.tag
            if (language != null && language != tag) drop()
            var store = access ?: ModelAccess(context, onLost = ::invalidate).also { access = it }
            id = store.selectedSpeechModelId(tag) ?: run {
                val recommended = "speech-en"
                val state = if (store.catalog?.models?.any { it.id == recommended } == true) store.state(recommended)
                    else app.mosaicos.models.IModelStore.ABSENT
                val code = if (state == app.mosaicos.models.IModelStore.CORRUPT ||
                    state == app.mosaicos.models.IModelStore.INCOMPATIBLE) IAssistantService.ERROR_MODEL_REPAIR
                    else IAssistantService.ERROR_SPEECH_MODEL_MISSING
                drop()
                throw ServiceSpecificException(code)
            }
            synchronized(lock) {
                job.modelId = id
                if (id in stoppedModels) job.cancel()
            }
            if (job.cancelled.get()) return ""
            if (model != null && model?.spec?.id != id) {
                drop()
                store = ModelAccess(context, onLost = ::invalidate).also { access = it }
            }
            val cancellation = job.begin()
            if (cancellation == 0L) {
                if (job.cancelled.get()) return ""
                throw ServiceSpecificException(IAssistantService.ERROR_UNAVAILABLE)
            }
            SpeechService.inferenceState = IAssistantService.STATE_LOADING
            if (handle == 0L) {
                model = store.acquire(id) ?: throw ServiceSpecificException(IAssistantService.ERROR_MODEL_REPAIR)
                if (tag !in checkNotNull(model).spec.languages) {
                    throw ServiceSpecificException(IAssistantService.ERROR_MODEL_REPAIR)
                }
                if (job.cancelled.get()) return ""
                handle = WhisperBridge.nativeInit(checkNotNull(model).descriptor.fd, cancellation,
                    CoreTopology.strongCoreMask, timings)
                if (handle == 0L) {
                    if (job.cancelled.get()) return ""
                    throw ServiceSpecificException(IAssistantService.ERROR_MODEL_REPAIR)
                }
                language = tag
            }
            cpu = WhisperBridge.nativeCpuVariant()
            if (job.cancelled.get()) return ""
            val threads = (CoreTopology.strongCoreCount ?: 4)
                .coerceIn(2, Runtime.getRuntime().availableProcessors())
            val prompt = SpeechPrompt.build(context, tag).toByteArray(Charsets.UTF_8)
            if (job.cancelled.get()) return ""
            SpeechService.inferenceState = IAssistantService.STATE_TRANSCRIBING
            return WhisperBridge.nativeTranscribe(handle, pcm, threads, selectedLanguage.nativeCode, prompt,
                cancellation, timings)
        } catch (failure: Throwable) {
            runCatching { drop() }
            Log.w("SpeechService", "Speech inference unavailable")
            throw (failure as? ServiceSpecificException
                ?: ServiceSpecificException(IAssistantService.ERROR_UNAVAILABLE))
        } finally {
            runCatching { job.close() }
            jobs.remove(job)
            SpeechService.inferenceState = IAssistantService.STATE_IDLE
            if (handle == 0L) runCatching { drop() }
            lastUse = SystemClock.elapsedRealtime()
            main.postDelayed(expire, keepMillis)
            Log.i("TabitiPerf", "speech model=$id lang=$tag audio_ms=${pcm.size * 1000L / 16000} " +
                "endpoint_ms=$endpointMs load_ms=${timings[0]} encode_ms=${timings[1]} " +
                "decode_ms=${timings[2]} fallbacks=${timings[3]} queue_ms=$queueMs cpu=$cpu")
        }
    }
}
