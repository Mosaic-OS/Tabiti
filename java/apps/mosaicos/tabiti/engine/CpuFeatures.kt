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

import java.io.DataInputStream
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal object CpuFeatures {
    private val hasI8mm = runCatching {
        DataInputStream(FileInputStream("/proc/self/auxv")).use { input ->
            val entry = ByteArray(16)
            val pair = ByteBuffer.wrap(entry).order(ByteOrder.nativeOrder())
            var supported = false
            while (true) {
                input.readFully(entry)
                val key = pair.getLong(0)
                if (key == 0L) break
                if (key == 26L) {
                    supported = pair.getLong(8) and (1L shl 13) != 0L
                    break
                }
            }
            supported
        }
    }.getOrDefault(false)

    fun loadLibrary(name: String) {
        if (hasI8mm) {
            try {
                System.loadLibrary("${name}_i8mm")
                return
            } catch (_: UnsatisfiedLinkError) {
            }
        }
        System.loadLibrary(name)
    }
}
