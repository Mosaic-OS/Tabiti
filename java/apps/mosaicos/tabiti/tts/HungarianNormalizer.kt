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
import java.time.LocalDate
import java.util.Locale

private val urlPrefix = Regex("^https?://")
private val addresses = Regex("(?:https?://|www\\.)[^\\s]+|[\\p{L}\\d._%+-]+@[\\p{L}\\d.-]+\\.[\\p{L}]{2,}")
private val dates = Regex("(?<!\\d)(\\d{4})\\.\\s*(\\d{1,2})\\.\\s*(\\d{1,2})\\.")
private val times = Regex("(?<![\\p{L}\\d])([01]?\\d|2[0-3]):([0-5]\\d)(-kor)?(?!\\d)")
private val amounts = Regex("(?<![\\p{L}\\d])([+-]?\\d+(?:,\\d+)?)\\s*(ft|eur|usd|€|\\$|%)(?!\\p{L})")
private val ordinalsPattern = Regex("(?<![\\p{L}\\d])([+-]?\\d+)\\.(?!\\d)")
private val numbers = Regex("[+-]?\\d+(?:,\\d+)?")
private val unitAbbreviations = Regex("(?<!\\p{L})(ft|kg|km|cm|mm|sms)(?!\\p{L})")
private val whitespace = Regex("\\s+")

internal object HungarianNormalizer {
    const val MAX_INPUT = 4_000
    const val MAX_NORMALIZED = 12_000
    private val units = listOf("nulla", "egy", "kettő", "három", "négy", "öt", "hat", "hét", "nyolc", "kilenc")
    private val tens = listOf("", "tíz", "húsz", "harminc", "negyven", "ötven",
        "hatvan", "hetven", "nyolcvan", "kilencven")
    private val ordinals = listOf("nulladik", "első", "második", "harmadik", "negyedik", "ötödik", "hatodik",
        "hetedik", "nyolcadik", "kilencedik", "tizedik", "tizenegyedik", "tizenkettedik")
    private val months = listOf("", "január", "február", "március", "április", "május", "június", "július",
        "augusztus", "szeptember", "október", "november", "december")
    private val abbreviations = mapOf("pl" to "például", "stb" to "satöbbi", "kb" to "körülbelül",
        "dr" to "doktor", "prof" to "professzor", "ifj" to "ifjabb", "id" to "idősebb", "u" to "utca")
    private val abbreviationPatterns = abbreviations.map { (short, full) ->
        Regex("(?<![\\p{L}\\d])" + short + "\\.(?!\\p{L})") to full
    }
    private val symbols = mapOf('+' to "plusz", '=' to "egyenlő", '%' to "százalék", '€' to "euró",
        '$' to "dollár", '&' to "és", '@' to "kukac", '#' to "kettős kereszt", '/' to "per",
        '*' to "csillag", '<' to "kisebb mint", '>' to "nagyobb mint", '°' to "fok", '§' to "paragrafus")

    fun number(value: Long, attributive: Boolean = false): String {
        require(value in 0..999_999_999_999L)
        if (value < 10) return if (value == 2L && attributive) "két" else units[value.toInt()]
        if (value < 100) {
            val ten = (value / 10).toInt()
            val rest = value % 10
            if (rest == 0L) return tens[ten]
            return (when (ten) { 1 -> "tizen"; 2 -> "huszon"; else -> tens[ten] }) + number(rest, attributive)
        }
        if (value < 1000) {
            val prefix = if (value < 200) "" else number(value / 100, true)
            return prefix + "száz" + if (value % 100 == 0L) "" else number(value % 100, attributive)
        }
        val scale = when {
            value >= 1_000_000_000 -> 1_000_000_000L to "milliárd"
            value >= 1_000_000 -> 1_000_000L to "millió"
            else -> 1000L to "ezer"
        }
        val whole = value / scale.first
        val prefix = if (scale.first == 1000L && whole == 1L) "" else number(whole, true)
        val remainder = value % scale.first
        return prefix + scale.second + if (remainder == 0L) "" else
            (if (value > 2000) "-" else "") + number(remainder, attributive)
    }

    fun ordinal(value: Long): String {
        require(value in 0..999_999_999_999L)
        if (value < ordinals.size) return ordinals[value.toInt()]
        val last = value % 10
        if (last != 0L) {
            val prefix = number(value - last).let {
                when { it.endsWith("tíz") -> it.dropLast(3) + "tizen"
                    it.endsWith("húsz") -> it.dropLast(4) + "huszon"
                    else -> it }
            }
            val suffix = when (last) { 1L -> "egyedik"; 2L -> "kettedik"; else -> ordinals[last.toInt()] }
            return prefix + suffix
        }
        val cardinal = number(value)
        val endings = listOf("milliárd" to "milliárdodik", "millió" to "milliomodik", "ezer" to "ezredik",
            "száz" to "századik", "kilencven" to "kilencvenedik", "nyolcvan" to "nyolcvanadik",
            "hetven" to "hetvenedik", "hatvan" to "hatvanadik", "ötven" to "ötvenedik",
            "negyven" to "negyvenedik", "harminc" to "harmincadik", "húsz" to "huszadik", "tíz" to "tizedik")
        for ((ending, replacement) in endings) {
            if (cardinal.endsWith(ending)) return cardinal.dropLast(ending.length) + replacement
        }
        return cardinal + "adik"
    }

    private fun digits(value: String): String = value.mapNotNull { it.digitToIntOrNull()?.let(units::get) }
        .joinToString(" ")

    private fun numeric(value: String, attributive: Boolean = false): String {
        val sign = when (value.firstOrNull()) { '-' -> "mínusz "; '+' -> "plusz "; else -> "" }
        val parts = value.trimStart('-', '+').split(',', limit = 2)
        val integer = parts[0].toLongOrNull()?.takeIf { it <= 999_999_999_999L }
        val whole = if (integer == null || parts[0].length > 1 && parts[0].startsWith('0')) digits(parts[0])
            else number(integer, attributive && parts.size == 1)
        if (parts.size == 1) return sign + whole
        val fraction = parts[1]
        val denominator = listOf("", "tized", "század", "ezred", "tízezred", "százezred", "milliomod")
        val tail = if (fraction.length in 1..6) number(fraction.toLong()) + " " + denominator[fraction.length]
            else digits(fraction)
        return sign + whole + " egész " + tail
    }

    private fun address(value: String): String = value.replace(urlPrefix, "")
        .map { when (it) {
            '.' -> " pont "; '@' -> " kukac "; '/' -> " per "; ':' -> " kettőspont "
            '_' -> " aláhúzás "; '-' -> " kötőjel "; '?' -> " kérdőjel "; '=' -> " egyenlő "
            '&' -> " és "; '%' -> " százalék "; else -> it.toString()
        } }.joinToString("")

    fun normalize(input: String): String {
        require(input.length <= MAX_INPUT)
        var text = Normalizer.normalize(input, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
            .replace('−', '-').replace('–', ',').replace('\u2014', ',').replace('…', '.')
        text = addresses
            .replace(text) { match ->
                val raw = match.value.trimEnd('.', ',', ';', '!', '?')
                address(raw) + match.value.drop(raw.length)
            }
        text = dates.replace(text) { match ->
            val year = match.groupValues[1].toInt()
            val month = match.groupValues[2].toInt()
            val day = match.groupValues[3].toInt()
            if (runCatching { LocalDate.of(year, month, day) }.isFailure || year == 0) match.value else
                number(year.toLong()) + " " + months[month] + " " +
                    (if (day == 1) "elseje" else ordinal(day.toLong()) +
                        if (day % 10 in setOf(3, 6, 8) || day in setOf(20, 30)) "a" else "e")
        }
        text = times.replace(text) { match ->
            val hour = number(match.groupValues[1].toLong(), true)
            val minute = match.groupValues[2].toLong()
            val suffix = match.groupValues[3].isNotEmpty()
            if (minute == 0L) hour + if (suffix) " órakor" else " óra"
            else hour + " óra " + number(minute, true) + if (suffix) " perckor" else " perc"
        }
        for ((pattern, full) in abbreviationPatterns) {
            text = pattern.replace(text, full)
        }
        text = amounts
            .replace(text) { match ->
                val unit = when (match.groupValues[2]) {
                    "ft" -> "forint"; "eur", "€" -> "euró"; "usd", "$" -> "dollár"; else -> "százalék"
                }
                numeric(match.groupValues[1], true) + " " + unit
            }
        text = ordinalsPattern.replace(text) { match ->
            val value = match.groupValues[1].toLongOrNull()
            if (value != null && value in 0..999_999_999_999L) ordinal(value) else numeric(match.groupValues[1])
        }
        text = numbers.replace(text) { numeric(it.value) }
        text = unitAbbreviations.replace(text) {
            when (it.value) { "ft" -> "forint"; "kg" -> "kilogramm"; "km" -> "kilométer"
                "cm" -> "centiméter"; "mm" -> "milliméter"; else -> "esemes" }
        }
        text = text.map { char -> symbols[char]?.let { " $it " } ?: when {
            char.isLetter() || char in " .,!?;:-'" -> char.toString()
            else -> " "
        } }.joinToString("").replace(whitespace, " ").trim()
        require(text.length <= MAX_NORMALIZED)
        return text
    }
}
