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

internal object CalendarTitleFilter {
    // LIKE folds ASCII only and case mapping can resize a letter or yield i or k, so those runs match anything.
    fun pattern(needle: String): String {
        val result = StringBuilder("%")
        var open = true
        needle.codePoints().forEach { point ->
            if (point > 127 || point == 'i'.code || point == 'k'.code) {
                if (!open) result.append('%')
                open = true
            } else {
                if (point == '%'.code || point == '_'.code || point == '!'.code) result.append('!')
                result.appendCodePoint(point)
                open = false
            }
        }
        if (!open) result.append('%')
        return result.toString()
    }
}
