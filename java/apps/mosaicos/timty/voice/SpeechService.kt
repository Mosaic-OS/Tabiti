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
package apps.mosaicos.timty.voice

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.Process
import apps.mosaicos.timty.ISpeechService
import apps.mosaicos.timty.engine.CoreTopology
import apps.mosaicos.timty.engine.ModelAccess
import apps.mosaicos.timty.engine.ModelRuntime
import app.mosaicos.models.ModelCatalog
import java.io.File

class SpeechService : Service() {
    override fun onBind(intent: Intent?): IBinder = object : ISpeechService.Stub() {
        override fun transcribe(pcm: FloatArray): String {
            if (Binder.getCallingUid() != Process.myUid()) throw SecurityException("Speech caller rejected")
            if (pcm.isEmpty() || pcm.size > 192000 || pcm.any { !it.isFinite() || it !in -1f..1f }) return ""
            return runCatching {
                ModelRuntime.inference.submit<String> { transcribeOnWorker(pcm) }.get()
            }.getOrDefault("")
        }
    }

    private fun transcribeOnWorker(pcm: FloatArray): String {
        if (ModelRuntime.stopping) return ""
        val access = ModelAccess(this) { ModelRuntime.stop(this) }
        try {
            val model = access.acquire("speech-en") ?: return ""
            var handle = 0L
            var marker: File? = null
            var success = false
            try {
                ModelCatalog.verify(model.descriptor, model.spec)
                marker = ModelRuntime.begin(this, model.spec)
                handle = WhisperBridge.nativeInit(model.descriptor.fd)
                check(handle != 0L)
                val threads = (CoreTopology.strongCoreCount ?: 4)
                    .coerceIn(2, Runtime.getRuntime().availableProcessors())
                val result = WhisperBridge.nativeTranscribe(handle, pcm, threads)
                success = true
                return result
            } catch (_: Throwable) {
                model.corrupt()
                return ""
            } finally {
                if (handle != 0L) WhisperBridge.nativeFree(handle)
                model.close()
                if (success) marker?.delete()
            }
        } finally {
            access.close()
        }
    }
}
