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

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.speech.tts.TextToSpeech
import apps.mosaicos.tabiti.R
import java.util.Locale

class TtsDataActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.action == TextToSpeech.Engine.ACTION_GET_SAMPLE_TEXT) {
            val configuration = Configuration(resources.configuration).apply { setLocale(Locale.forLanguageTag("hu")) }
            val sample = createConfigurationContext(configuration).getString(R.string.tts_sample)
            setResult(TextToSpeech.LANG_COUNTRY_AVAILABLE,
                Intent().putExtra(TextToSpeech.Engine.EXTRA_SAMPLE_TEXT, sample))
            finish()
            return
        }
        Thread({
            val ready = runCatching { TtsRuntime.get(this).awaitReady() }.getOrDefault(false)
            runOnUiThread {
                if (!isDestroyed) {
                    val result = Intent().putStringArrayListExtra(TextToSpeech.Engine.EXTRA_AVAILABLE_VOICES,
                        if (ready) arrayListOf("hun-HUN") else arrayListOf())
                        .putStringArrayListExtra(TextToSpeech.Engine.EXTRA_UNAVAILABLE_VOICES,
                            if (ready) arrayListOf() else arrayListOf("hun-HUN"))
                    setResult(if (ready) TextToSpeech.Engine.CHECK_VOICE_DATA_PASS
                        else TextToSpeech.Engine.CHECK_VOICE_DATA_FAIL, result)
                    finish()
                }
            }
        }, "TtsDataCheck").start()
    }
}
