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

import android.content.ComponentCallbacks2
import android.speech.tts.SynthesisCallback
import android.speech.tts.SynthesisRequest
import android.speech.tts.TextToSpeech
import android.speech.tts.TextToSpeechService
import android.speech.tts.Voice
import android.util.Log
import java.util.Locale

class HungarianTtsService : TextToSpeechService() {
    @Volatile private var runtime: TtsRuntime? = null
    @Volatile private var destroyed = false
    private val stops = java.util.concurrent.atomic.AtomicLong()
    private val initialized = java.util.concurrent.CountDownLatch(1)

    override fun onCreate() {
        // The framework loads the default language inside super.onCreate(), so initialization starts first.
        TtsRuntime.initialize(this) { value ->
            runtime = value
            initialized.countDown()
            if (destroyed) value.stopAndUnload()
        }
        super.onCreate()
    }

    override fun onTrimMemory(level: Int) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) runCatching { runtime?.stopAndUnload() }
        super.onTrimMemory(level)
    }

    private fun ready(): Boolean {
        if (destroyed) return false
        if (runtime == null) initialized.await(100, java.util.concurrent.TimeUnit.MILLISECONDS)
        return runtime?.ready() == true
    }

    override fun onIsLanguageAvailable(lang: String, country: String, variant: String): Int {
        if (!supports(lang, country, variant)) return TextToSpeech.LANG_NOT_SUPPORTED
        return if (runCatching { ready() }.getOrDefault(false)) TextToSpeech.LANG_COUNTRY_AVAILABLE
            else TextToSpeech.LANG_MISSING_DATA
    }

    override fun onLoadLanguage(lang: String, country: String, variant: String): Int =
        onIsLanguageAvailable(lang, country, variant)

    override fun onGetLanguage(): Array<String> = arrayOf("hun", "HUN", "")

    override fun onGetVoices(): List<Voice> =
        if (onIsLanguageAvailable("hun", "HUN", "") < 0) emptyList() else listOf(
            Voice(AnnaVoice.NAME, Locale.forLanguageTag("hu-HU"), Voice.QUALITY_NORMAL, Voice.LATENCY_NORMAL,
                false, emptySet()))

    override fun onIsValidVoiceName(voiceName: String): Int =
        if (voiceName == AnnaVoice.NAME && onIsLanguageAvailable("hun", "HUN", "") >= 0) TextToSpeech.SUCCESS
        else TextToSpeech.ERROR

    override fun onLoadVoice(voiceName: String): Int = onIsValidVoiceName(voiceName)

    override fun onGetDefaultVoiceNameFor(lang: String, country: String, variant: String): String? =
        if (onIsLanguageAvailable(lang, country, variant) >= 0) AnnaVoice.NAME else null

    override fun onSynthesizeText(request: SynthesisRequest, callback: SynthesisCallback) {
        val epoch = stops.get()
        try {
            if (!supports(request.language, request.country, request.variant) ||
                !request.voiceName.isNullOrEmpty() && request.voiceName != AnnaVoice.NAME) {
                callback.error()
                return
            }
            require(request.charSequenceText.length <= TextToSpeech.getMaxSpeechInputLength())
            check(initialized.await(6, java.util.concurrent.TimeUnit.SECONDS) && !destroyed)
            checkNotNull(runtime).speak(request.charSequenceText.toString(), request.speechRate, callback) {
                !destroyed && stops.get() == epoch
            }
        } catch (failure: Throwable) {
            Log.w("TabitiTts", "Hungarian synthesis rejected: ${failure.javaClass.name}")
            runCatching { callback.error() }
        }
    }

    override fun onStop() { stops.incrementAndGet(); runCatching { runtime?.stop() } }

    override fun onDestroy() {
        destroyed = true
        runCatching { runtime?.stopAndUnload() }
        super.onDestroy()
    }

    private fun supports(lang: String, country: String, variant: String): Boolean =
        lang in setOf("hu", "hun") && country in setOf("", "HU", "HUN") && variant.isEmpty()
}
