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

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import app.mosaicos.assistant.engine.CoreTopology
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.sqrt


// One spoken utterance: record until silence, transcribe with whisper.cpp, report back
internal class VoiceSession(
    private val onLevel: (Double) -> Unit,
    private val onProcessing: () -> Unit,
    private val onResult: (String?) -> Unit,
) {

    private val callbackLock = Any()
    private val recordLock = Any()
    private val stopped = AtomicBoolean()
    private var activeRecord: AudioRecord? = null

    fun cancel() {
        synchronized(callbackLock) {
            stopped.set(true)
        }
        val record = synchronized(recordLock) { activeRecord }
        runCatching { record?.stop() }
    }

    fun start() {
        thread(name = "mosaic-voice") {
            val audio = captureUtterance()
            if (stopped.get()) return@thread
            if (audio == null || audio.size < SAMPLE_RATE * MIN_SPEECH_SECONDS) {
                deliverIfActive { onResult(null) }
                return@thread
            }
            if (!deliverIfActive(onProcessing)) return@thread
            val transcript = transcribe(audio).trim()
            deliverIfActive { onResult(transcript.ifEmpty { null }) }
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

    /**
     * Records until the speaker has been quiet for a moment.
     *
     * The threshold adapts to the first samples so a noisy room does not read as endless
     * speech; a hard cap bounds the recording whatever the environment does.
     */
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
        val maxSamples = SAMPLE_RATE * MAX_SECONDS
        var captured = FloatArray(SAMPLE_RATE * 8)
        var capturedSize = 0
        var noiseFloor = 0.0
        var chunks = 0
        var speechSeen = false
        var quietChunks = 0

        val started = synchronized(recordLock) {
            if (stopped.get()) {
                false
            } else {
                runCatching {
                    record.startRecording()
                    activeRecord = record
                }.isSuccess
            }
        }
        if (!started) {
            record.release()
            return null
        }
        try {
            while (!stopped.get() && capturedSize < maxSamples) {
                val requested = minOf(chunk.size, maxSamples - capturedSize)
                val read = record.read(chunk, 0, requested, AudioRecord.READ_BLOCKING)
                if (read <= 0) break
                if (capturedSize + read > captured.size) {
                    captured = captured.copyOf(
                        minOf(maxSamples, maxOf(captured.size * 2, capturedSize + read))
                    )
                }
                chunk.copyInto(captured, capturedSize, 0, read)
                capturedSize += read

                var sum = 0.0
                for (i in 0 until read) sum += chunk[i] * chunk[i]
                val rms = sqrt(sum / read)
                chunks++
                if (!deliverIfActive { onLevel(rms) }) break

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
            synchronized(recordLock) {
                if (activeRecord === record) activeRecord = null
            }
            record.release()
        }
        if (!speechSeen) return null
        return captured.copyOf(capturedSize)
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

    companion object {
        const val SAMPLE_RATE = 16_000
        const val MAX_SECONDS = 12
        const val MIN_SPEECH_SECONDS = 0.4
		
        // First 300 ms calibrate the room. */
        const val NOISE_CHUNKS = 3
		
        // 1.2 s of trailing quiet ends the utterance
        const val TRAILING_QUIET_CHUNKS = 12
        const val MIN_THRESHOLD = 0.012
    }
}
