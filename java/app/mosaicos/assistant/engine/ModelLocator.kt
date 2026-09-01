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
package app.mosaicos.assistant.engine

import java.io.File

/**
 * Finds the GGUF to run.
 *
 * Only the read-only product partition is searched, so nothing writable by an app or by adb
 * can substitute the weights the assistant runs.
 */
object ModelLocator {

    private val MODEL_DIRECTORY = File("/product/etc/mosaic/models")
    private val MODEL_FILENAME = Regex(
        """^([A-Za-z0-9.]+(?:-[A-Za-z0-9.]+)*)-([0-9]+(?:\.[0-9]+)?B)""" +
            """(?:-UD)?-([A-Za-z0-9_]+)\.gguf$""",
        RegexOption.IGNORE_CASE,
    )

    fun find(): File? = MODEL_DIRECTORY
        .listFiles { file -> file.isFile && file.name.endsWith(".gguf") && !file.name.isProjector() }
        ?.sortedBy { it.name }
        ?.firstOrNull { it.canRead() && it.length() > 0 }

    internal fun readableName(fileName: String): String? {
        val match = MODEL_FILENAME.matchEntire(fileName) ?: return null
        val (family, size, quantisation) = match.destructured
        return "${family.replace('-', ' ')} $size, $quantisation quantisation"
    }

    private fun String.isProjector() = startsWith("mmproj", ignoreCase = true)
}
