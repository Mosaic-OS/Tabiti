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

import apps.mosaicos.tabiti.engine.CpuFeatures

internal enum class SpeechLanguage(val tag: String, val nativeCode: Int) {
    ENGLISH("en", 0);
}

internal object WhisperBridge {

    init {
        CpuFeatures.loadLibrary("mosaicwhisper")
    }

    @JvmStatic
    external fun nativeCpuVariant(): String

    // Both calls share an array of load ms, encode ms, decode ms, and fallback attempts.
    @JvmStatic
    external fun nativeInit(modelFd: Int, cancellation: Long, cpuMask: Long, timings: LongArray): Long

    @JvmStatic
    external fun nativeCreateCancellation(): Long

    @JvmStatic
    external fun nativeCancel(cancellation: Long)

    @JvmStatic
    external fun nativeFreeCancellation(cancellation: Long)

    @JvmStatic
    external fun nativeFree(handle: Long)

    /** PCM must be 16 kHz mono float in [-1, 1]. */
    @JvmStatic
    external fun nativeTranscribe(
        handle: Long,
        pcm: FloatArray,
        threadCount: Int,
        language: Int,
        initialPrompt: ByteArray,
        cancellation: Long,
        timings: LongArray,
    ): String
}
