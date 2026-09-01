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
package app.mosaicos.assistant.voiceinteraction

import android.content.Intent
import android.speech.RecognitionService
import android.speech.SpeechRecognizer

class UnavailableRecognitionService : RecognitionService() {

    override fun onStartListening(recognizerIntent: Intent, listener: Callback) {
        reportUnavailable(listener)
    }

    override fun onStopListening(listener: Callback) = Unit

    override fun onCancel(listener: Callback) = Unit

    private fun reportUnavailable(listener: Callback) {
        runCatching { listener.error(SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED) }
    }
}
