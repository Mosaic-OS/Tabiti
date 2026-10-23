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

import apps.mosaicos.tabiti.tools.ContactNames
import java.text.BreakIterator
import java.text.Normalizer
import java.util.Locale

internal data class SpeechPart(val text: String, val language: String? = null)

internal object OfflineSpeechText {
    private val nonLetters = Regex("[^\\p{L}]+")
    private val hungarian = setOf(
        "az", "egy", "es", "hogy", "nem", "igen", "vagy", "van", "vannak", "volt", "lesz",
        "lenne", "lehet", "kell", "de", "mert", "ha", "akkor", "most", "majd", "meg", "mar",
        "csak", "itt", "ott", "ez", "ezt", "azt", "aki", "ami", "amikor", "ahol", "mint",
        "minden", "sem", "ne", "en", "te", "o", "mi", "ti", "ok", "be", "ki", "fel", "le", "el",
        "boldog", "uj", "jo", "ma", "holnap", "tegnap", "itthon", "otthon", "rendben", "koszonom", "kerem", "szia",
    )
    // "be" and "is" are left out because they are also common Hungarian words.
    private val english = setOf(
        "the", "you", "your", "yours", "we", "our", "they", "their", "them", "it", "its",
        "this", "that", "these", "those", "and", "or", "but", "if", "because", "with", "from",
        "for", "to", "of", "in", "on", "at", "by", "are", "was", "were", "been",
        "have", "has", "had", "will", "would", "can", "could", "should", "not", "an", "my", "me",
        "how", "what", "when", "where", "who", "why", "there", "about", "into", "please", "sorry", "now", "new",
        "am", "do", "does", "did", "done", "get", "got", "set", "call", "called", "calling", "message", "sent",
        "added", "saved", "found", "today", "tomorrow", "yesterday", "tonight", "later", "soon", "again", "also",
        "only", "just", "very", "too", "all", "some", "any",
    )

    fun language(text: String): String? {
        val normalized = ContactNames.key(text)
        val words = ContactNames.fold(normalized).split(nonLetters)
        val hu = words.count { it in hungarian }
        // English words keep their accents here, so formal Hungarian "Ön" or "át" never counts as "on" or "at".
        val en = normalized.split(nonLetters).count { it in english }
        if (hu >= 2 && hu >= 2 * en) return "hu"
        if (en >= 2 && en >= 2 * hu) return "en"
        val tokens = Normalizer.normalize(text, Normalizer.Form.NFC).split(nonLetters).filter { it.isNotEmpty() }
        // Capitalized words in an English sentence are names, so only its lowercase words can show Hungarian.
        val spelling = tokens.filter { en == 0 || en < hu || !it.first().isUpperCase() }
            .joinToString(" ") { it.lowercase(Locale.ROOT) }
        return if (spelling.any { it in "őű" } || spelling.count { it in "áéíóöúü" } >= 2) "hu" else null
    }

    fun resolve(text: String, preferred: String, offlineLanguages: Set<String>): String? {
        if (text.isBlank()) return null
        val detected = language(text)
        if (detected != null && detected in offlineLanguages) return detected
        if (preferred in setOf("en", "hu") && preferred in offlineLanguages) return preferred
        return null
    }

    // Each sentence keeps its own detected language; undecided ones follow the whole text, then the request.
    fun parts(text: String, preferred: String, offlineLanguages: Set<String>): List<SpeechPart>? {
        val overall = resolve(text, preferred, offlineLanguages) ?: return null
        val sentences = BreakIterator.getSentenceInstance(Locale.ROOT).apply { setText(text) }
        val result = mutableListOf<SpeechPart>()
        var start = sentences.first()
        var end = sentences.next()
        while (end != BreakIterator.DONE) {
            val sentence = text.substring(start, end)
            if (sentence.isNotBlank()) {
                val language = language(sentence) ?: overall
                if (language !in offlineLanguages) return null
                val last = result.lastOrNull()
                if (last?.language == language) result[result.lastIndex] = SpeechPart(last.text + sentence, language)
                else result += SpeechPart(sentence, language)
            }
            start = end
            end = sentences.next()
        }
        return result.ifEmpty { null }
    }

    fun chunks(text: String, language: String, maximum: Int): List<String> {
        require(maximum >= 2)
        val sentences = BreakIterator.getSentenceInstance(Locale.forLanguageTag(language)).apply { setText(text) }
        val result = mutableListOf<String>()
        var start = 0
        while (start < text.length) {
            val limit = start + minOf(maximum, text.length - start)
            var end = when {
                limit == text.length || sentences.isBoundary(limit) -> limit
                else -> sentences.preceding(limit)
            }
            if (end <= start) {
                end = limit
                while (end > start && !text[end - 1].isWhitespace()) end--
                if (end == start) end = limit
            }
            if (end < text.length && text[end - 1].isHighSurrogate() && text[end].isLowSurrogate()) end--
            result += text.substring(start, end)
            start = end
        }
        return result
    }
}
