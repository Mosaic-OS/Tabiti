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
package app.mosaicos.assistant.voice

import java.io.File

internal object WhisperBridge {

    init {
        System.loadLibrary("mosaicwhisper")
    }

    @JvmStatic
    external fun nativeInit(modelPath: String): Long

    @JvmStatic
    external fun nativeFree(handle: Long)

    /** PCM must be 16 kHz mono float in [-1, 1]. */
    @JvmStatic
    external fun nativeTranscribe(handle: Long, pcm: FloatArray, threadCount: Int): String
}


internal object WhisperModel {

    private val MODEL_DIRECTORY = File("/product/etc/mosaic/models")

    fun find(): File? = MODEL_DIRECTORY
        .listFiles { file ->
            file.isFile && file.name.startsWith("whisper") && file.name.endsWith(".bin")
        }
        ?.sortedBy { it.name }
        ?.firstOrNull { it.canRead() && it.length() > 0 }
}
