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

import java.text.Normalizer
import java.util.Locale

internal object SpeechPromptText {
    const val MAX_NAMES = 32
    const val MAX_BYTES = 1024
    private val nonName = Regex("[^\\p{L}\\p{M} ]")
    private val spaces = Regex(" +")

    fun build(language: String, names: Sequence<String> = emptySequence()): String {
        val phrasing = "call open set a timer what time is it"
        val result = StringBuilder(phrasing)
        val seen = mutableSetOf<String>()
        var accepted = 0
        for (raw in names.take(128)) {
            if (accepted == MAX_NAMES) break
            if (raw.length !in 1..120) continue
            val name = Normalizer.normalize(raw, Normalizer.Form.NFC)
                .replace(nonName, " ").replace(spaces, " ").trim()
            if (name.isEmpty() || !seen.add(name.lowercase(Locale.ROOT))) continue
            if ((result.toString() + " " + name).toByteArray(Charsets.UTF_8).size > MAX_BYTES) continue
            result.append(' ').append(name)
            accepted++
        }
        return result.toString()
    }
}
