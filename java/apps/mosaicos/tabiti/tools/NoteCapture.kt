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
package apps.mosaicos.tabiti.tools

internal object NoteCapture {
    const val MAX_CHARS = 8192
    private val prefix = Regex(
        "^\\s*(?:make a note|take a note|note that|note|jegyezd fel|" +
            "jegyezze fel|készíts jegyzetet|készítsen jegyzetet|jegyzet)(?:[ \\t]*:[ \\t]?|[ \\t\\r\\n])",
        RegexOption.IGNORE_CASE,
    )
    fun parse(original: String): String? = prefix.find(original)?.let { original.substring(it.range.last + 1) }
    fun acceptable(body: String): Boolean = body.isNotBlank() && body.length <= MAX_CHARS && '\u0000' !in body
}
