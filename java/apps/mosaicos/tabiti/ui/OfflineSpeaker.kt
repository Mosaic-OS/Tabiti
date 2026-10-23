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
package apps.mosaicos.tabiti.ui

import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import app.mosaicos.models.IModelStore
import app.mosaicos.models.ModelCatalog
import apps.mosaicos.tabiti.R
import apps.mosaicos.tabiti.engine.ModelAccess
import apps.mosaicos.tabiti.tools.RequestLanguage
import java.util.ArrayDeque

internal class OfflineSpeaker(
    private val context: Context,
    private val active: () -> Boolean,
    private val onSpeakingChanged: (Boolean) -> Unit = {},
) : AutoCloseable {
    private data class Engine(val name: String, val uid: Int, val tts: TextToSpeech,
        var voices: List<Voice> = emptyList())
    private data class Chunk(val text: String, val language: String)
    private val handler = Handler(Looper.getMainLooper())
    private val access = OfflineEngines(context)
    private val engines = linkedMapOf<String, Engine>()
    private val candidates = ArrayDeque<String>()
    private val queued = ArrayDeque<Chunk>()
    private var initializing: Engine? = null
    private var initialization = 0L
    private var timeout: Runnable? = null
    private var preparing = false
    private var prepared = false
    private var dirty = true
    private var modelCheckedAt = Long.MIN_VALUE
    private var readingAllowed: () -> Boolean = { true }
    private val packagesChanged = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            dirty = true
            val name = intent.data?.schemeSpecificPart ?: return
            engines.remove(name)?.let {
                if (currentEngine === it) stop()
                runCatching { it.tts.shutdown() }
            }
        }
    }
    private val packageWatching = runCatching {
        context.registerReceiver(packagesChanged, IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        })
        true
    }.getOrDefault(false)
    private var voiceDeadline = 0L
    var hungarianModelReady = false
        private set
    private var ready = false
    private var closed = false
    private var pendingReady: ((Boolean) -> Unit)? = null
    private var focusHeld = false
    private var currentId: String? = null
    private var currentEngine: Engine? = null
    private var nextId = 0L
    private val audio = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener { if (it != AudioManager.AUDIOFOCUS_GAIN) stop() }.build()
    private val permissions = PackageManager.OnPermissionsChangedListener { uid ->
        handler.post {
            dirty = true
            if (engines.values.any { it.uid == uid && !eligible(it) }) {
                stop()
                ready = false
            }
        }
    }
    private val watching = runCatching {
        context.packageManager.addOnPermissionsChangeListener(permissions)
        true
    }.getOrDefault(false)
    private val checkSpeaking = object : Runnable {
        override fun run() {
            if (currentId == null) return
            if (!active() || !readingAllowed() || currentEngine?.let { eligible(it) } != true) stop()
            else handler.postDelayed(this, 1_000L)
        }
    }

    var isSpeaking = false
        private set

    fun prepare(refresh: Boolean = false, onReady: (Boolean) -> Unit) {
        if (closed || !active()) { onReady(false); return }
        pendingReady = onReady
        dirty = dirty || refresh
        if (preparing) return
        val modelFresh = SystemClock.elapsedRealtime() - modelCheckedAt in
            0..(if (hungarianModelReady) 90_000L else 2_000L)
        if (!OfflineEnginePolicy.needsPrepare(prepared, dirty, modelFresh)) {
            finishPreparing()
            return
        }
        preparing = true
        Thread({
            val models = ModelAccess(context)
            val modelReady = try {
                models.state(ModelCatalog.HUNGARIAN_VOICE) == IModelStore.READY
            } catch (_: Exception) { false }
            finally { models.close() }
            handler.post {
                if (!closed && preparing) {
                    val changed = hungarianModelReady != modelReady
                    hungarianModelReady = modelReady
                    modelCheckedAt = SystemClock.elapsedRealtime()
                    if (!prepared || dirty || changed) {
                        val packages = access.packages()
                        dirty = false
                        engines.values.toList().forEach { engine ->
                            if (engine.name !in packages || !eligible(engine)) {
                                if (currentEngine === engine) stop()
                                engines.remove(engine.name)
                                runCatching { engine.tts.shutdown() }
                            } else {
                                engine.voices = queryVoices(engine)
                                if (engine.voices.isEmpty()) dirty = true
                            }
                        }
                        candidates.clear()
                        candidates.addAll(OfflineEnginePolicy.newBindings(packages, engines.keys))
                    }
                    prepareNext()
                }
            }
        }, "OfflineVoiceStatus").start()
    }

    private fun prepareNext() {
        if (closed || !active()) {
            // An interrupted preparation binds its remaining engines on the next prepare().
            if (candidates.isNotEmpty()) dirty = true
            finishPreparing()
            return
        }
        if (candidates.isEmpty() || languages().containsAll(setOf("en", "hu"))) {
            finishPreparing()
            return
        }
        val name = candidates.removeFirst()
        if (name == OfflineEnginePolicy.HUNGARIAN && !hungarianModelReady) { prepareNext(); return }
        voiceDeadline = SystemClock.elapsedRealtime() + 6_000L
        val uid = access.uid(name)
        if (uid == null) { prepareNext(); return }
        val generation = ++initialization
        val listener = TextToSpeech.OnInitListener { status -> handler.post {
            initialized(generation, status == TextToSpeech.SUCCESS)
        } }
        // Disabling framework fallback prevents text from reaching an unverified default engine.
        val tts = runCatching {
            TextToSpeech::class.java.getConstructor(
                Context::class.java, TextToSpeech.OnInitListener::class.java,
                String::class.java, String::class.java, Boolean::class.javaPrimitiveType,
            ).newInstance(context, listener, name, context.packageName, false)
        }.getOrNull()
        initializing = tts?.let { Engine(name, uid, it) }
        if (tts == null) { initialized(generation, false); return }
        timeout = Runnable { initialized(generation, false) }.also { handler.postDelayed(it, 5_000L) }
    }

    private fun initialized(generation: Long, success: Boolean) {
        if (closed || generation != initialization || !preparing) return
        val pending = initializing
        if (success && pending?.name == OfflineEnginePolicy.HUNGARIAN && active() && eligible(pending) &&
            OfflineEnginePolicy.waitForHungarian(hungarianModelReady,
                queryVoices(pending).also { pending.voices = it }.any {
                    it.locale.language == "hu" && !it.isNetworkConnectionRequired &&
                    TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty() },
                SystemClock.elapsedRealtime() >= voiceDeadline)
        ) {
            timeout?.let { handler.removeCallbacks(it) }
            timeout = Runnable { initialized(generation, true) }.also { handler.postDelayed(it, 100L) }
            return
        }
        initialization++
        timeout?.let { handler.removeCallbacks(it) }
        timeout = null
        val engine = initializing
        initializing = null
        val usable = success && active() && engine != null && eligible(engine) && runCatching {
            engine.tts.setAudioAttributes(attributes) == TextToSpeech.SUCCESS &&
                engine.tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = Unit
                    override fun onDone(utteranceId: String?) = completed(utteranceId, false)
                    override fun onError(utteranceId: String?) = completed(utteranceId, true)
                    override fun onStop(utteranceId: String?, interrupted: Boolean) = completed(utteranceId, true)
                }) == TextToSpeech.SUCCESS
        }.getOrDefault(false)
        if (engine?.name == OfflineEnginePolicy.HUNGARIAN && engine.voices.none { it.locale.language == "hu" }) {
            Log.i("TabitiSpeech", "Built-in voice offered no Hungarian voice init=$success usable=$usable")
        }
        if (usable && engine != null) {
            if (engine.voices.isEmpty()) engine.voices = queryVoices(engine)
            engines[engine.name] = engine
            if (engine.voices.isEmpty()) dirty = true
        } else {
            dirty = true
            runCatching { engine?.tts?.shutdown() }
        }
        prepareNext()
    }

    private fun finishPreparing() {
        preparing = false
        prepared = true
        ready = !closed && active()
        val callback = pendingReady
        pendingReady = null
        if (!closed) callback?.invoke(ready && languages().isNotEmpty())
    }

    private fun eligible(engine: Engine): Boolean = access.uid(engine.name) == engine.uid

    private fun queryVoices(engine: Engine): List<Voice> = runCatching { engine.tts.voices?.toList().orEmpty() }
        .getOrDefault(emptyList())

    private fun choice(language: String): Pair<Engine, Voice>? {
        val eligible = engines.values.filter {
            eligible(it) && (it.name != OfflineEnginePolicy.HUNGARIAN || hungarianModelReady)
        }
        val voices = eligible.flatMap { engine -> engine.voices.map { voice ->
            OfflineVoice(engine.name, voice.name, voice.locale.language, voice.isNetworkConnectionRequired,
                TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in voice.features.orEmpty())
        } }
        val chosen = OfflineEnginePolicy.choose(language, voices, eligible.map { it.name }.toSet()) ?: return null
        val engine = engines[chosen.engine] ?: return null
        val voice = engine.voices.firstOrNull { it.name == chosen.name } ?: return null
        return engine to voice
    }

    private fun languages(): Set<String> = setOf("en", "hu").filter { choice(it) != null }.toSet()

    fun hasLanguage(language: String): Boolean = ready && !closed && active() && choice(language) != null

    fun engineLabel(language: String): String? = choice(language)?.first?.let {
        if (language == "hu" && it.name == OfflineEnginePolicy.HUNGARIAN) context.getString(R.string.tts_anna_label)
        else access.label(it.name)
    }

    fun hasOwnHungarianVoice(): Boolean = choice("hu")?.first?.name == OfflineEnginePolicy.HUNGARIAN

    fun missingVoice(language: String): String = context.getString(
        if (language == "hu") R.string.voice_missing_hungarian else R.string.voice_missing_english)

    fun canRead(text: String, preferred: String = RequestLanguage.system(context)): Boolean =
        ready && !closed && active() && OfflineSpeechText.parts(text, preferred, languages()) != null

    fun read(texts: List<String>, preferred: String = RequestLanguage.system(context)): Boolean =
        readParts(texts.map { SpeechPart(it) }, preferred)

    fun readParts(parts: List<SpeechPart>, preferred: String, allowed: () -> Boolean = { true }): Boolean {
        stop()
        readingAllowed = allowed
        return runCatching {
            if (!ready || closed || !active() || !readingAllowed()) return false
            val languages = languages()
            for (part in parts.filter { it.text.isNotBlank() }) {
                val pieces = if (part.language != null) listOf(part).filter { it.language in languages }
                    else OfflineSpeechText.parts(part.text, preferred, languages).orEmpty()
                if (pieces.isEmpty()) { stop(); return false }
                for (piece in pieces) {
                    val language = checkNotNull(piece.language)
                    OfflineSpeechText.chunks(piece.text, language, TextToSpeech.getMaxSpeechInputLength())
                        .filter { it.isNotBlank() }.forEach { queued.addLast(Chunk(it, language)) }
                }
            }
            if (queued.isEmpty()) return false
            if (audio?.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) { stop(); return false }
            focusHeld = true
            speakNext()
            isSpeaking
        }.getOrElse { stop(); false }
    }

    private fun speakNext() {
        runCatching {
            if (closed || !ready || !active() || !readingAllowed() || queued.isEmpty()) { stop(); return }
            val chunk = queued.removeFirst()
            val (engine, voice) = choice(chunk.language) ?: run { stop(); return }
            currentEngine = engine
            if (!eligible(engine) || engine.tts.setVoice(voice) != TextToSpeech.SUCCESS) {
                rejectEngine(engine)
                return
            }
            val selected = engine.tts.voice
            if (selected == null || selected.name != voice.name || selected.isNetworkConnectionRequired ||
                TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED in selected.features.orEmpty() ||
                selected.locale.language != chunk.language || !active() || !eligible(engine)
            ) { rejectEngine(engine); return }
            val id = "read-" + nextId++
            currentId = id
            currentEngine = engine
            setSpeaking(true)
            if (!active() || !readingAllowed()) { stop(); return }
            if (!eligible(engine) ||
                engine.tts.speak(chunk.text, TextToSpeech.QUEUE_ADD, Bundle(), id) != TextToSpeech.SUCCESS) {
                rejectEngine(engine)
            } else handler.post(checkSpeaking)
        }.onFailure { rejectEngine(currentEngine) }
    }

    private fun completed(id: String?, failed: Boolean) {
        handler.post {
            if (id != null && id == currentId) {
                currentId = null
                if (failed) rejectEngine(currentEngine) else speakNext()
            }
        }
    }

    private fun rejectEngine(engine: Engine?) {
        dirty = true
        stop()
        if (engine != null && engines.remove(engine.name) != null) runCatching { engine.tts.shutdown() }
    }

    private fun setSpeaking(value: Boolean) {
        if (isSpeaking == value) return
        isSpeaking = value
        onSpeakingChanged(value)
    }

    fun stop() {
        pendingReady = null
        readingAllowed = { true }
        queued.clear()
        currentId = null
        handler.removeCallbacks(checkSpeaking)
        runCatching { currentEngine?.tts?.stop() }
        currentEngine = null
        if (focusHeld) runCatching { audio?.abandonAudioFocusRequest(focus) }
        focusHeld = false
        setSpeaking(false)
    }

    override fun close() {
        closed = true
        initialization++
        stop()
        handler.removeCallbacksAndMessages(null)
        if (packageWatching) runCatching { context.unregisterReceiver(packagesChanged) }
        if (watching) runCatching { context.packageManager.removeOnPermissionsChangeListener(permissions) }
        runCatching { initializing?.tts?.shutdown() }
        initializing = null
        engines.values.forEach { runCatching { it.tts.shutdown() } }
        engines.clear()
        ready = false
    }
}
