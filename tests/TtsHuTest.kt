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

import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class TtsHuTest {
    @Test fun normalizationCoversHungarianDatesAmountsAndAbbreviations() {
        val cases = mapOf(
            "3." to "harmadik",
            "3,5" to "három egész öt tized",
            "-12%" to "mínusz tizenkét százalék",
            "42 Ft, 2 €, 5 $" to "negyvenkét forint, két euró, öt dollár",
            "10:42" to "tíz óra negyvenkét perc",
            "10:00-kor" to "tíz órakor",
            "2026. 10. 19." to "kétezer-huszonhat október tizenkilencedike",
            "2026. 10. 03." to "kétezer-huszonhat október harmadika",
            "pl. stb. kb. dr." to "például satöbbi körülbelül doktor",
            "anna@pelda.hu" to "anna kukac pelda pont hu",
            "https://pelda.hu/ut" to "pelda pont hu per ut",
            "2 + 3 = 5" to "kettő plusz három egyenlő öt",
        )
        for ((input, expected) in cases) assertEquals(input, expected, HungarianNormalizer.normalize(input))
        assertEquals("kétszáz", HungarianNormalizer.number(200))
        assertEquals("kétezredik", HungarianNormalizer.ordinal(2000))
        assertEquals("huszonegyedik", HungarianNormalizer.ordinal(21))
    }

    @Test fun phonemeRegressionFromAuthoredHungarianExamples() {
        val cases = mapOf(
            "A magyar hang szépen olvas." to "ˌɑ mˈɑɟɑr hˈɑnɡ sˈeːpɛn ˈolvɑʃ.",
            "Anna." to "ˈɑnnɑ.",
            "Budapest." to "bˈudɑpɛʃt.",
            "Győr." to "ɟˈøːr.",
            "Debrecen." to "dˈɛbrɛtsɛn.",
            "Csaba." to "tʃˈɑbɑ.",
            "Gyula." to "ɟˈulɑ.",
            "nyár" to "ɲˈaːr.",
            "tyúk" to "cˈuːk.",
            "zsák" to "ʒˈaːk.",
            "csiga" to "tʃˈiɡɑ.",
            "dzsungel" to "dʒˈunɡɛl.",
            "lyuk" to "jˈuk.",
            "hosszú" to "hˈossuː.",
            "asszony" to "ˈɑssoɲ.",
            "meggy" to "mˈɛɟː.",
            "könnyű" to "kˈøɲɲyː.",
            "hattyú" to "hˈɑcːuː.",
            "lábbal" to "lˈaːbːɑl.",
            "színpad" to "sˈiːmpɑd.",
            "adja" to "ˈɑɟːɑ.",
            "látja" to "lˈaːcːɑ.",
            "barátság" to "bˈɑraːtʃːaːɡ.",
            "megkereste" to "mˈɛkːɛrɛʃtɛ.",
        )
        for ((input, expected) in cases) assertEquals(input, listOf(expected), HungarianPhonemizer.phonemize(input))
    }

    @Test fun unsupportedSymbolsAndExcessiveWorkFailSafely() {
        assertTrue(HungarianPhonemizer.phonemize("🙂\u0000").isEmpty())
        assertTrue(runCatching { HungarianPhonemizer.phonemize("a".repeat(4001)) }.isFailure)
        assertTrue(runCatching { HungarianPhonemizer.phonemize("a".repeat(500)) }.isFailure)
        assertTrue(runCatching { HungarianPhonemizer.phonemize("alma. ".repeat(65)) }.isFailure)
        val sentences = HungarianPhonemizer.phonemize("alma ".repeat(100))
        assertTrue(sentences.size > 1)
        assertTrue(sentences.all { it.length <= AnnaVoice.MAX_PHONEMES })
    }

    @Test fun piperIdsUseBosPadPhonemePadAndEosWithoutTrailingPad() {
        assertArrayEquals(longArrayOf(1, 0, 51, 0, 120, 0, 14, 0, 122, 0, 10, 0, 2), AnnaVoice.ids("ɑˈaː."))
        assertArrayEquals(longArrayOf(1, 0, 2), AnnaVoice.ids("🙂^_\$"))
        assertTrue(runCatching { AnnaVoice.ids("ɑ".repeat(385)) }.isFailure)
        assertEquals(2f, AnnaVoice.lengthScale(0), 0f)
        assertEquals(0.5f, AnnaVoice.lengthScale(500), 0f)
    }

    @Test fun compiledConfigurationMatchesEveryPinnedJsonSymbolAndParameter() {
        val bytes = checkNotNull(javaClass.getResourceAsStream("/hu_HU-anna-medium.onnx.json")).use { it.readBytes() }
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertEquals(AnnaVoice.CONFIG_SHA256, sha)
        val json = bytes.toString(Charsets.UTF_8)
        val entries = Regex("\"((?:\\\\.|[^\"])*)\":\\s*\\[\\s*(\\d+)\\s*]")
        val map = entries.findAll(json).associate {
            it.groupValues[1].replace("\\\"", "\"").codePointAt(0) to it.groupValues[2].toLong()
        }
        assertEquals(159, map.size)
        assertEquals(map, AnnaVoice.phonemeIds)
        fun value(key: String) = Regex("\"" + key + "\":\\s*([0-9.]+)").find(json)!!.groupValues[1].toFloat()
        assertEquals(AnnaVoice.SAMPLE_RATE.toFloat(), value("sample_rate"), 0f)
        assertEquals(AnnaVoice.NOISE_SCALE, value("noise_scale"), 0f)
        assertEquals(AnnaVoice.LENGTH_SCALE, value("length_scale"), 0f)
        assertEquals(AnnaVoice.NOISE_W, value("noise_w"), 0f)
        assertEquals(256f, value("num_symbols"), 0f)
        assertEquals(1f, value("num_speakers"), 0f)
    }

    @Test fun annasRankFourWaveformIsAcceptedAndOnlyUnitPaddingIsAllowed() {
        assertEquals(22_050L, AnnaVoice.sampleCount(longArrayOf(1, 1, 1, 22_050)))
        assertEquals(22_050L, AnnaVoice.sampleCount(longArrayOf(1, 1, 22_050)))
        assertEquals(22_050L, AnnaVoice.sampleCount(longArrayOf(1, 22_050, 1, 1)))
        assertNull(AnnaVoice.sampleCount(longArrayOf(1, 2, 1, 100)))
        assertNull(AnnaVoice.sampleCount(longArrayOf(1, 1, 1, 0)))
        assertNull(AnnaVoice.sampleCount(longArrayOf()))
        assertNull(AnnaVoice.sampleCount(longArrayOf(1, 1, 1, AnnaVoice.SAMPLE_RATE * 46L)))
    }
}
