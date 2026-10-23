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

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.Process
import android.os.ServiceSpecificException
import android.os.SharedMemory
import android.os.SystemClock
import apps.mosaicos.tabiti.IAssistantService
import apps.mosaicos.tabiti.ISpeechService
import apps.mosaicos.tabiti.engine.ModelRuntime
import java.nio.ByteOrder
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

class SpeechService : Service() {
    private val lock = Any()
    private val active = mutableMapOf<IBinder, SpeechCancellation>()
    private val cancelled = linkedSetOf<IBinder>()

    private fun checkCaller() {
        if (Binder.getCallingUid() != Process.myUid()) throw SecurityException("Speech caller rejected")
    }

    override fun onBind(intent: Intent?): IBinder = object : ISpeechService.Stub() {
        override fun cancel(token: IBinder) {
            checkCaller()
            synchronized(lock) {
                active[token]?.cancel() ?: run {
                    cancelled.add(token)
                    if (cancelled.size > 32) cancelled.remove(cancelled.first())
                }
            }
        }

        override fun transcribe(audio: SharedMemory, sampleCount: Int, endpointWaitMs: Long,
            token: IBinder): String {
            checkCaller()
            val pcm = try {
                if (sampleCount !in 1..SpeechPolicy.MAX_SAMPLES || audio.size != sampleCount * 4) return ""
                val buffer = audio.mapReadOnly()
                try {
                    val floats = buffer.order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                    FloatArray(sampleCount).also { floats.get(it) }
                } finally { SharedMemory.unmap(buffer) }
            } catch (_: Exception) {
                return ""
            } finally { runCatching { audio.close() } }
            if (pcm.any { !it.isFinite() }) return ""
            for (i in pcm.indices) pcm[i] = pcm[i].coerceIn(-1f, 1f)
            val job = SpeechCancellation()
            synchronized(lock) {
                if (cancelled.remove(token)) return ""
                if (active.containsKey(token)) return ""
                active[token] = job
            }
            val death = IBinder.DeathRecipient { job.cancel() }
            var linked = false
            var submitted = false
            try {
                token.linkToDeath(death, 0)
                linked = true
                if (!SpeechRuntime.register(job)) throw ServiceSpecificException(IAssistantService.ERROR_BUSY)
                val queuedAt = SystemClock.elapsedRealtime()
                val future = ModelRuntime.inference.submit<String> {
                    SpeechRuntime.transcribe(applicationContext, pcm, endpointWaitMs.coerceIn(0L, 12_000L),
                        queuedAt, job)
                }
                submitted = true
                val deadline = queuedAt + TimeUnit.SECONDS.toMillis(SpeechPolicy.WAIT_SECONDS)
                while (!job.cancelled.get()) {
                    val remaining = deadline - SystemClock.elapsedRealtime()
                    if (remaining <= 0L) break
                    try { return future.get(minOf(remaining, 250L), TimeUnit.MILLISECONDS) }
                    catch (_: TimeoutException) { }
                }
                job.cancel()
                throw ServiceSpecificException(IAssistantService.ERROR_CANCELLED)
            } catch (failure: ExecutionException) {
                throw (failure.cause as? ServiceSpecificException
                    ?: ServiceSpecificException(IAssistantService.ERROR_UNAVAILABLE))
            } catch (_: InterruptedException) {
                job.cancel()
                Thread.currentThread().interrupt()
                throw ServiceSpecificException(IAssistantService.ERROR_CANCELLED)
            } catch (failure: ServiceSpecificException) {
                throw failure
            } catch (_: Exception) {
                job.cancel()
                throw ServiceSpecificException(IAssistantService.ERROR_UNAVAILABLE)
            } finally {
                if (!submitted) SpeechRuntime.unregister(job)
                if (linked) runCatching { token.unlinkToDeath(death, 0) }
                synchronized(lock) { active.remove(token) }
            }
        }
    }

    companion object {
        @Volatile internal var inferenceState = IAssistantService.STATE_IDLE
            set(value) {
                field = value
                ModelRuntime.stateChanged?.invoke()
            }
    }
}
