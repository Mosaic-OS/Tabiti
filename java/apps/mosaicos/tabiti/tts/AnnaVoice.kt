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

internal object AnnaVoice {
    const val NAME = "hu-HU-anna-offline"
    const val SAMPLE_RATE = 22_050
    const val CONFIG_SHA256 = "ccf967d8db8018c9d8ffdb0edc8814ffcb6b75273bb0d84337317240f710283a"
    const val NOISE_SCALE = 0.667f
    const val LENGTH_SCALE = 1f
    const val NOISE_W = 0.8f
    const val MAX_PHONEMES = 384
    const val MAX_TOTAL_PHONEMES = 6_000
    const val MAX_SENTENCES = 64
    val phonemeIds: Map<Int, Long> = mapOf(
        0x0020 to 3L,
        0x0021 to 4L,
        0x0022 to 150L,
        0x0023 to 149L,
        0x0024 to 2L,
        0x0027 to 5L,
        0x0028 to 6L,
        0x0029 to 7L,
        0x002c to 8L,
        0x002d to 9L,
        0x002e to 10L,
        0x0030 to 130L,
        0x0031 to 131L,
        0x0032 to 132L,
        0x0033 to 133L,
        0x0034 to 134L,
        0x0035 to 135L,
        0x0036 to 136L,
        0x0037 to 137L,
        0x0038 to 138L,
        0x0039 to 139L,
        0x003a to 11L,
        0x003b to 12L,
        0x003f to 13L,
        0x0058 to 156L,
        0x005e to 1L,
        0x005f to 0L,
        0x0061 to 14L,
        0x0062 to 15L,
        0x0063 to 16L,
        0x0064 to 17L,
        0x0065 to 18L,
        0x0066 to 19L,
        0x0067 to 154L,
        0x0068 to 20L,
        0x0069 to 21L,
        0x006a to 22L,
        0x006b to 23L,
        0x006c to 24L,
        0x006d to 25L,
        0x006e to 26L,
        0x006f to 27L,
        0x0070 to 28L,
        0x0071 to 29L,
        0x0072 to 30L,
        0x0073 to 31L,
        0x0074 to 32L,
        0x0075 to 33L,
        0x0076 to 34L,
        0x0077 to 35L,
        0x0078 to 36L,
        0x0079 to 37L,
        0x007a to 38L,
        0x00e6 to 39L,
        0x00e7 to 40L,
        0x00f0 to 41L,
        0x00f8 to 42L,
        0x0127 to 43L,
        0x014b to 44L,
        0x0153 to 45L,
        0x01c0 to 46L,
        0x01c1 to 47L,
        0x01c2 to 48L,
        0x01c3 to 49L,
        0x0250 to 50L,
        0x0251 to 51L,
        0x0252 to 52L,
        0x0253 to 53L,
        0x0254 to 54L,
        0x0255 to 55L,
        0x0256 to 56L,
        0x0257 to 57L,
        0x0258 to 58L,
        0x0259 to 59L,
        0x025a to 60L,
        0x025b to 61L,
        0x025c to 62L,
        0x025e to 63L,
        0x025f to 64L,
        0x0260 to 65L,
        0x0261 to 66L,
        0x0262 to 67L,
        0x0263 to 68L,
        0x0264 to 69L,
        0x0265 to 70L,
        0x0266 to 71L,
        0x0267 to 72L,
        0x0268 to 73L,
        0x026a to 74L,
        0x026b to 75L,
        0x026c to 76L,
        0x026d to 77L,
        0x026e to 78L,
        0x026f to 79L,
        0x0270 to 80L,
        0x0271 to 81L,
        0x0272 to 82L,
        0x0273 to 83L,
        0x0274 to 84L,
        0x0275 to 85L,
        0x0276 to 86L,
        0x0278 to 87L,
        0x0279 to 88L,
        0x027a to 89L,
        0x027b to 90L,
        0x027d to 91L,
        0x027e to 92L,
        0x0280 to 93L,
        0x0281 to 94L,
        0x0282 to 95L,
        0x0283 to 96L,
        0x0284 to 97L,
        0x0288 to 98L,
        0x0289 to 99L,
        0x028a to 100L,
        0x028b to 101L,
        0x028c to 102L,
        0x028d to 103L,
        0x028e to 104L,
        0x028f to 105L,
        0x0290 to 106L,
        0x0291 to 107L,
        0x0292 to 108L,
        0x0294 to 109L,
        0x0295 to 110L,
        0x0298 to 111L,
        0x0299 to 112L,
        0x029b to 113L,
        0x029c to 114L,
        0x029d to 115L,
        0x029f to 116L,
        0x02a1 to 117L,
        0x02a2 to 118L,
        0x02a6 to 155L,
        0x02b0 to 145L,
        0x02b2 to 119L,
        0x02c8 to 120L,
        0x02cc to 121L,
        0x02d0 to 122L,
        0x02d1 to 123L,
        0x02de to 124L,
        0x02e4 to 146L,
        0x0303 to 141L,
        0x030a to 158L,
        0x031d to 157L,
        0x0327 to 140L,
        0x0329 to 144L,
        0x032a to 142L,
        0x032f to 143L,
        0x033a to 152L,
        0x033b to 153L,
        0x03b2 to 125L,
        0x03b5 to 147L,
        0x03b8 to 126L,
        0x03c7 to 127L,
        0x1d7b to 128L,
        0x2191 to 151L,
        0x2193 to 148L,
        0x2c71 to 129L,
    )

    fun ids(phonemes: String): LongArray {
        require(phonemes.codePointCount(0, phonemes.length) <= MAX_PHONEMES)
        val result = ArrayList<Long>()
        result.add(1L)
        result.add(0L)
        phonemes.codePoints().forEach { code ->
            if (code != '^'.code && code != '$'.code && code != '_'.code) {
                phonemeIds[code]?.let { result.add(it); result.add(0L) }
            }
        }
        result.add(2L)
        return result.toLongArray()
    }

    fun lengthScale(rate: Int): Float = LENGTH_SCALE * (100f / rate.coerceIn(50, 200))

    // Piper exports pad the waveform with unit dimensions, and anna's output is rank 4, not 3.
    fun sampleCount(shape: LongArray): Long? {
        if (shape.isEmpty() || shape.any { it < 1L } || shape.count { it != 1L } > 1) return null
        return shape.fold(1L) { total, size -> total * size }.takeIf { it <= SAMPLE_RATE * 45L }
    }
}
