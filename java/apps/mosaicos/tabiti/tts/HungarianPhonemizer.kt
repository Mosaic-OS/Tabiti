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

import java.text.Normalizer

private val tokens = Regex("[\\p{L}]+|[.,!?;:]")

internal object HungarianPhonemizer {
    private val vowels = "ɑaɛeiouøy"
    private val letters = mapOf(
        "a" to "ɑ", "á" to "aː", "e" to "ɛ", "é" to "eː", "i" to "i", "í" to "iː",
        "o" to "o", "ó" to "oː", "ö" to "ø", "ő" to "øː", "u" to "u", "ú" to "uː", "ü" to "y", "ű" to "yː",
        "b" to "b", "c" to "ts", "cs" to "tʃ", "d" to "d", "dz" to "dzː", "dzs" to "dʒ",
        "f" to "f", "g" to "ɡ", "gy" to "ɟ", "h" to "h", "j" to "j", "k" to "k", "l" to "l",
        "ly" to "j", "m" to "m", "n" to "n", "ny" to "ɲ", "p" to "p", "r" to "r", "s" to "ʃ",
        "sz" to "s", "t" to "t", "ty" to "c", "v" to "v", "z" to "z", "zs" to "ʒ",
        "q" to "k", "w" to "v", "x" to "ks", "y" to "i",
    )
    private val doubled = mapOf("ddzs" to "dzs", "ccs" to "cs", "ddz" to "dz", "ggy" to "gy",
        "lly" to "ly", "nny" to "ny", "ssz" to "sz", "tty" to "ty", "zzs" to "zs")
    private val weak = setOf("a", "az", "és", "de", "ha", "vagy")
    private val stops = setOf("b", "d", "ɡ", "k", "p", "t", "c", "ɟ", "ts", "tʃ", "dʒ", "dzː")

    fun phonemize(input: String): List<String> = normalized(HungarianNormalizer.normalize(input))

    fun batches(input: String): Sequence<List<String>> =
        sentences(HungarianNormalizer.normalize(input)).chunked(AnnaVoice.MAX_SENTENCES)

    fun normalized(text: String): List<String> = sentences(text).toList().also {
        require(it.size <= AnnaVoice.MAX_SENTENCES)
    }

    private fun sentences(text: String): Sequence<String> = sequence {
        require(text.length <= HungarianNormalizer.MAX_NORMALIZED)
        val sentence = StringBuilder()
        var total = 0
        suspend fun SequenceScope<String>.flush(punctuation: Char = '.') {
            if (sentence.isEmpty()) return
            if (sentence.last() !in ".!?") sentence.append(punctuation)
            val value = sentence.toString().trim()
            require(value.length <= AnnaVoice.MAX_PHONEMES)
            total += value.length
            require(total <= AnnaVoice.MAX_TOTAL_PHONEMES)
            yield(value)
            sentence.clear()
        }
        for (token in tokens.findAll(text).map { it.value }) {
            if (token.length == 1 && token[0] in ".!?") { flush(token[0]); continue }
            val value = if (token.length == 1 && token[0] in ",;:") token else word(token)
            if (value.isEmpty()) continue
            require(value.length + 2 <= AnnaVoice.MAX_PHONEMES)
            if (sentence.length + value.length + 2 > AnnaVoice.MAX_PHONEMES) flush(',')
            if (sentence.isNotEmpty() && value[0] !in ",;:") sentence.append(' ')
            sentence.append(value)
        }
        flush()
    }

    internal fun word(text: String): String {
        val source = Normalizer.normalize(text, Normalizer.Form.NFC)
        val sounds = mutableListOf<String>()
        var index = 0
        while (index < source.length) {
            if (source.startsWith("csz", index)) {
                sounds.add("ts")
                sounds.add("s")
                index += 3
                continue
            }
            val double = doubled.keys.firstOrNull { source.startsWith(it, index) }
            if (double != null) {
                val sound = letters.getValue(doubled.getValue(double))
                sounds.add(sound)
                sounds.add(sound)
                index += double.length
                continue
            }
            val key = (3 downTo 1).mapNotNull { length ->
                source.substring(index, (index + length).coerceAtMost(source.length)).takeIf { it in letters }
            }.firstOrNull()
            if (key == null) { index++; continue }
            sounds.add(letters.getValue(key))
            index += key.length
        }
        var i = 0
        while (i + 1 < sounds.size) {
            val first = sounds[i]
            val next = sounds[i + 1]
            when {
                first == "n" && next in setOf("b", "p", "m") -> sounds[i] = "m"
                first == "n" && next == "j" -> { sounds[i] = "ɲ"; sounds[i + 1] = "ɲ" }
                first == "l" && next == "j" -> sounds[i] = "ʎ"
                first in setOf("d", "t") && next == "j" -> {
                    sounds[i] = (if (first == "d") "ɟ" else "c") +
                        if (i > 0 && sounds[i - 1] == "n") "" else "ː"
                    sounds.removeAt(i + 1)
                }
                first == "d" && next == "t" -> sounds[i] = "t"
                first == "ɡ" && next == "k" -> sounds[i] = "k"
                first == "z" && next in setOf("p", "t", "k", "f", "s", "ts", "tʃ") -> sounds[i] = "s"
                first in setOf("d", "t") && next == "ʃ" -> {
                    sounds[i] = "tʃː"
                    sounds.removeAt(i + 1)
                }
                first in setOf("d", "t") && next in setOf("s", "ts") -> {
                    sounds[i] = "tsː"
                    sounds.removeAt(i + 1)
                }
                first == "z" && next == "ʃ" -> { sounds[i] = "ʃ"; sounds.removeAt(i + 1) }
            }
            i++
        }
        i = 0
        while (i + 1 < sounds.size) {
            if (sounds[i] == sounds[i + 1] && sounds[i] in stops) {
                val following = sounds.getOrNull(i + 2)
                val long = following == null || following.first() in vowels
                sounds[i] = sounds[i].removeSuffix("ː") + if (long) "ː" else ""
                sounds.removeAt(i + 1)
            }
            i++
        }
        val joined = sounds.joinToString("").replace("lʎj", "jjj")
        val position = joined.indexOfFirst { it in vowels }
        val stress = if (source in weak) "ˌ" else "ˈ"
        val stressed = if (position < 0) joined else joined.substring(0, position) + stress + joined.substring(position)
        val decomposed = Normalizer.normalize(stressed, Normalizer.Form.NFD)
        return decomposed.filter { it.code in AnnaVoice.phonemeIds && it != '^' && it != '$' && it != '_' }
    }
}
