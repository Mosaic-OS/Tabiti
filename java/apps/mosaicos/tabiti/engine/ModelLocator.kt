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
package apps.mosaicos.tabiti.engine

object ModelLocator {

    private val MODEL_FILENAME = Regex(
        """^([A-Za-z0-9.]+(?:-[A-Za-z0-9.]+)*)-([0-9]+(?:\.[0-9]+)?B)""" +
            """(?:-UD)?-([A-Za-z0-9_]+)\.gguf$""",
        RegexOption.IGNORE_CASE,
    )

    internal fun readableName(fileName: String): String? {
        val match = MODEL_FILENAME.matchEntire(fileName) ?: return null
        val (family, size, quantisation) = match.destructured
        return "${family.replace('-', ' ')} $size, $quantisation quantisation"
    }

}
