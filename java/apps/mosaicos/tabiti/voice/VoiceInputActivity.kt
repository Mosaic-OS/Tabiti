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

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.ResultReceiver
import android.util.Log
import android.view.View
import android.widget.TextView
import apps.mosaicos.tabiti.R
import apps.mosaicos.tabiti.client.VoiceInputContract
import kotlin.concurrent.thread

private const val TAG = "VoiceInputActivity"
private const val PERMISSION_REQUEST = 1

// Captures one spoken query with whisper.cpp, entirely on device
class VoiceInputActivity : Activity() {

    private var receiver: ResultReceiver? = null
    private var replied = false
    private val speech = SpeechClient()
    private var endpointWaitMs = 0L
    @Volatile
    private var stopped = false
    private val capture = VoiceCapture(this, { stopped }) { rms ->
        showLevel(rms)
        !stopped
    }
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
        thread(name = "tabiti-voice") {
            val audio = captureUtterance()
            if (stopped) return@thread
            if (audio == null || audio.size < VoiceCapture.SAMPLE_RATE * VoiceCapture.MIN_SPEECH_SECONDS) {
                runOnUiThread { reply(VoiceInputContract.RESULT_CANCELLED, null) }
                return@thread
            }
            runOnUiThread { showProcessing() }
            val transcript = transcribe(audio)
            runOnUiThread {
                if (transcript.isEmpty()) {
                    reply(VoiceInputContract.RESULT_CANCELLED, null)
                } else {
                    reply(VoiceInputContract.RESULT_OK, transcript)
                }
            }
        }
    }

    private fun captureUtterance(): FloatArray? = capture.capture()?.let {
        endpointWaitMs = it.endpointMs
        it.samples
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

    private fun transcribe(audio: FloatArray): String =
        speech.transcribe(this, audio, endpointWaitMs).text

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
        capture.cancel()
        speech.cancel()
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

}
