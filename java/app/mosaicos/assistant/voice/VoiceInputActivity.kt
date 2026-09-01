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
package app.mosaicos.assistant.voice

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.os.ResultReceiver
import android.util.Log
import android.view.View
import android.widget.TextView
import app.mosaicos.assistant.R
import app.mosaicos.assistant.client.VoiceInputContract
import app.mosaicos.assistant.engine.CoreTopology
import kotlin.concurrent.thread
import kotlin.math.sqrt

private const val TAG = "VoiceInputActivity"
private const val PERMISSION_REQUEST = 1

// Captures one spoken query with whisper.cpp, entirely on device
class VoiceInputActivity : Activity() {

    private var receiver: ResultReceiver? = null
    private var replied = false
    @Volatile
    private var stopped = false
    private lateinit var status: TextView
    private lateinit var halo: View
    private lateinit var micIcon: View
    private lateinit var spinner: View

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        receiver = intent.getParcelableExtra(
            VoiceInputContract.EXTRA_RESULT_RECEIVER, ResultReceiver::class.java
        )
        if (receiver == null) {
            finish()
            return
        }
        setContentView(R.layout.activity_voice_input)
        status = findViewById(R.id.voice_status)
        halo = findViewById(R.id.voice_halo)
        micIcon = findViewById(R.id.voice_mic)
        spinner = findViewById(R.id.voice_spinner)

        if (WhisperModel.find() == null) {
            Log.w(TAG, "No whisper model installed")
            reply(VoiceInputContract.RESULT_UNAVAILABLE, null)
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), PERMISSION_REQUEST)
        } else {
            listen()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        if (requestCode != PERMISSION_REQUEST) return
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            listen()
        } else {
            reply(VoiceInputContract.RESULT_CANCELLED, null)
        }
    }

    @SuppressLint("MissingPermission")
    private fun listen() {
        status.setText(R.string.voice_listening)
        thread(name = "mosaic-voice") {
            val audio = captureUtterance()
            if (stopped) return@thread
            if (audio == null || audio.size < SAMPLE_RATE * MIN_SPEECH_SECONDS) {
                runOnUiThread { reply(VoiceInputContract.RESULT_CANCELLED, null) }
                return@thread
            }
            runOnUiThread { showProcessing() }
            val transcript = transcribe(audio).trim()
            runOnUiThread {
                if (transcript.isEmpty()) {
                    reply(VoiceInputContract.RESULT_CANCELLED, null)
                } else {
                    reply(VoiceInputContract.RESULT_OK, transcript)
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun captureUtterance(): FloatArray? {
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT
        )
        if (minBuffer <= 0) return null
        val record = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_FLOAT,
                minBuffer * 2,
            )
        }.getOrNull() ?: return null
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return null
        }

        val chunk = FloatArray(SAMPLE_RATE / 10)
        val captured = ArrayList<Float>(SAMPLE_RATE * 8)
        var noiseFloor = 0.0
        var chunks = 0
        var speechSeen = false
        var quietChunks = 0

        record.startRecording()
        try {
            while (!stopped && captured.size < SAMPLE_RATE * MAX_SECONDS) {
                val read = record.read(chunk, 0, chunk.size, AudioRecord.READ_BLOCKING)
                if (read <= 0) break
                for (i in 0 until read) captured.add(chunk[i])

                var sum = 0.0
                for (i in 0 until read) sum += chunk[i] * chunk[i]
                val rms = sqrt(sum / read)
                chunks++
                showLevel(rms)

                if (chunks <= NOISE_CHUNKS) {
                    noiseFloor = maxOf(noiseFloor, rms)
                    continue
                }
                val threshold = maxOf(noiseFloor * 2.5, MIN_THRESHOLD)
                if (rms > threshold) {
                    speechSeen = true
                    quietChunks = 0
                } else if (speechSeen && ++quietChunks >= TRAILING_QUIET_CHUNKS) {
                    break
                }
            }
        } finally {
            runCatching { record.stop() }
            record.release()
        }
        if (!speechSeen) return null
        return captured.toFloatArray()
    }

    private fun showLevel(rms: Double) {
        val target = (1f + (rms * 9).toFloat()).coerceIn(1f, 2.2f)
        halo.post {
            if (stopped) return@post
            halo.animate().scaleX(target).scaleY(target).setDuration(90L).start()
        }
    }

    private fun showProcessing() {
        halo.animate().cancel()
        halo.animate().alpha(0f).scaleX(1f).scaleY(1f).setDuration(150L).start()
        micIcon.animate().alpha(0f).setDuration(150L).start()
        spinner.visibility = View.VISIBLE
        spinner.alpha = 0f
        spinner.animate().alpha(1f).setDuration(150L).start()
        status.setText(R.string.voice_working)
    }

    private fun transcribe(audio: FloatArray): String {
        val model = WhisperModel.find() ?: return ""
        val handle = runCatching { WhisperBridge.nativeInit(model.absolutePath) }
            .getOrDefault(0L)
        if (handle == 0L) return ""
        return try {
            val threads = (CoreTopology.strongCoreCount ?: 4)
                .coerceIn(2, Runtime.getRuntime().availableProcessors())
            WhisperBridge.nativeTranscribe(handle, audio, threads)
        } finally {
            WhisperBridge.nativeFree(handle)
        }
    }

    private fun reply(resultCode: Int, transcript: String?) {
        if (replied) return
        replied = true
        val payload = Bundle().apply {
            if (transcript != null) putString(VoiceInputContract.EXTRA_TRANSCRIPT, transcript)
        }
        receiver?.send(resultCode, payload)
        finish()
    }

    override fun onDestroy() {
        stopped = true
        if (!replied) {
            receiver?.send(VoiceInputContract.RESULT_CANCELLED, Bundle())
            replied = true
        }
        super.onDestroy()
    }

    override fun onPause() {
        super.onPause()
        if (!isFinishing) finish()
    }

    private companion object {
        const val SAMPLE_RATE = 16_000
        const val MAX_SECONDS = 12
        const val MIN_SPEECH_SECONDS = 0.4
		
        // First 300 ms calibrate the room
        const val NOISE_CHUNKS = 3
		
        // 1.2 s of trailing quiet ends the utterance
        const val TRAILING_QUIET_CHUNKS = 12
        const val MIN_THRESHOLD = 0.012
    }
}
