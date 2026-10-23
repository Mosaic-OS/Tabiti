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
import android.Manifest
import android.content.pm.PackageManager
import apps.mosaicos.tabiti.IAssistantService
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread


// One spoken utterance: record until silence, transcribe with whisper.cpp, report back
internal class VoiceSession(
    private val context: Context,
    private val onLevel: (Double) -> Unit,
    private val onProcessing: () -> Unit,
    private val onResult: (String?) -> Unit,
    private val onUnavailable: () -> Unit,
    private val onListening: () -> Unit,
    private val onError: (Int) -> Unit,
) {

    private val callbackLock = Any()
    private val stopped = AtomicBoolean()
    private val capture = VoiceCapture(context, stopped::get) { rms -> deliverIfActive { onLevel(rms) } }
    private val speech = SpeechClient()
    private var endpointWaitMs = 0L

    fun cancel() {
        synchronized(callbackLock) {
            stopped.set(true)
        }
        capture.cancel()
        speech.cancel()
    }

    fun start() {
        thread(name = "tabiti-voice") {
            if (!deliverIfActive(onListening)) return@thread
            val audio = captureUtterance()
            if (stopped.get()) return@thread
            if (audio == null || audio.size < VoiceCapture.SAMPLE_RATE * VoiceCapture.MIN_SPEECH_SECONDS) {
                val code = if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                    != PackageManager.PERMISSION_GRANTED) IAssistantService.ERROR_MIC_PERMISSION
                    else IAssistantService.ERROR_NO_SPEECH
                deliverIfActive { onError(code) }
                return@thread
            }
            if (!deliverIfActive(onProcessing)) return@thread
            val result = speech.transcribe(context, audio, endpointWaitMs)
            deliverIfActive {
                val error = result.error
                if (error != null) onError(error) else onResult(result.text)
            }
        }
    }

    private fun deliverIfActive(callback: () -> Unit): Boolean = synchronized(callbackLock) {
        if (stopped.get()) {
            false
        } else {
            callback()
            true
        }
    }

    private fun captureUtterance(): FloatArray? = capture.capture()?.let {
        endpointWaitMs = it.endpointMs
        it.samples
    }

}
