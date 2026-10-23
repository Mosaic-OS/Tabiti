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

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Process
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import kotlin.math.sqrt
import java.util.concurrent.atomic.AtomicBoolean

internal data class CapturedUtterance(val samples: FloatArray, val endpointMs: Long)

internal class VoiceCapture(
    private val context: Context,
    private val stopped: () -> Boolean,
    private val onLevel: (Double) -> Boolean,
) {
    private val recordLock = Any()
    private val cancelled = AtomicBoolean()
    private var activeRecord: AudioRecord? = null

    fun cancel() {
        cancelled.set(true)
        val record = synchronized(recordLock) { activeRecord }
        runCatching { record?.stop() }
    }

    @SuppressLint("MissingPermission")
    fun capture(): CapturedUtterance? {
        val manager = context.getSystemService(AudioManager::class.java) ?: return null
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            // A notification ducking the audio must not abort the command; a call or full loss does.
            .setOnAudioFocusChangeListener {
                if (it == AudioManager.AUDIOFOCUS_LOSS || it == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) cancel()
            }
            .build()
        val oldPriority = Process.getThreadPriority(Process.myTid())
        return try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            if (manager.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return null
            record()
        } catch (_: Exception) {
            null
        } finally {
            runCatching { manager.abandonAudioFocusRequest(focus) }
            runCatching { Process.setThreadPriority(oldPriority) }
        }
    }

    @SuppressLint("MissingPermission")
    private fun record(): CapturedUtterance? {
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT
        )
        if (minBuffer <= 0) return null
        val record = runCatching {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT, maxOf(minBuffer * 2, SAMPLE_RATE * 4 / 2))
        }.getOrNull() ?: return null
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return null
        }
        val chunk = FloatArray(SAMPLE_RATE / 10)
        val maxSamples = SAMPLE_RATE * MAX_SECONDS
        var captured = FloatArray(SAMPLE_RATE * 8)
        var capturedSize = 0
        val endpoint = CaptureEndpoint()
        var lastSpeechAt = 0L
        var endpointMs: Long
        val started = synchronized(recordLock) {
            if (stopped() || cancelled.get()) false else runCatching {
                record.startRecording()
                activeRecord = record
            }.isSuccess
        }
        if (!started) {
            record.release()
            return null
        }
        try {
            while (!stopped() && !cancelled.get() && capturedSize < maxSamples) {
                val requested = minOf(chunk.size, maxSamples - capturedSize)
                val read = record.read(chunk, 0, requested, AudioRecord.READ_BLOCKING)
                if (read <= 0) break
                if (capturedSize + read > captured.size) {
                    captured = captured.copyOf(minOf(maxSamples, maxOf(captured.size * 2, capturedSize + read)))
                }
                for (i in 0 until read) {
                    chunk[i] = if (chunk[i].isFinite()) chunk[i].coerceIn(-1f, 1f) else 0f
                }
                chunk.copyInto(captured, capturedSize, 0, read)
                capturedSize += read
                var sum = 0.0
                for (i in 0 until read) sum += chunk[i] * chunk[i]
                val rms = sqrt(sum / read)
                if (!onLevel(rms)) break
                val ended = endpoint.add(rms)
                if (endpoint.speaking) lastSpeechAt = SystemClock.elapsedRealtime()
                if (ended) break
            }
            endpointMs = if (endpoint.speechSeen) SystemClock.elapsedRealtime() - lastSpeechAt else 0L
        } finally {
            runCatching { record.stop() }
            synchronized(recordLock) {
                if (activeRecord === record) activeRecord = null
            }
            record.release()
        }
        if (!endpoint.speechSeen || stopped() || cancelled.get()) return null
        return CapturedUtterance(captured.copyOf(capturedSize), endpointMs)
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val MAX_SECONDS = 12
        const val MIN_SPEECH_SECONDS = 0.4
    }
}
