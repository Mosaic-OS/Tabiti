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

internal class CaptureEndpoint {
    private val calibration = mutableListOf<Double>()
    private var noiseFloor = 0.0
    private var quietChunks = 0
    private var totalChunks = 0
    var speechSeen = false
        private set
    var speaking = false
        private set

    fun add(rms: Double): Boolean {
        totalChunks++
        speaking = false
        if (calibration.size < NOISE_CHUNKS) {
            calibration += rms
            // The median ignores one silent warm-up read or speech chunk; the cap keeps immediate speech audible.
            noiseFloor = minOf(calibration.sorted()[calibration.size / 2], MAX_NOISE_FLOOR)
            return false
        }
        speaking = rms > maxOf(noiseFloor * 2.5, MIN_THRESHOLD)
        if (speaking) {
            speechSeen = true
            quietChunks = 0
        } else if (speechSeen) {
            quietChunks++
        }
        return (speechSeen && quietChunks >= TRAILING_QUIET_CHUNKS) ||
            (!speechSeen && totalChunks >= 50)
    }

    private companion object {
        const val NOISE_CHUNKS = 3
        const val TRAILING_QUIET_CHUNKS = 8
        const val MIN_THRESHOLD = 0.012
        const val MAX_NOISE_FLOOR = 0.02
    }
}
