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

// Thin JNI surface over llama.cpp; see jni/mosaic_llm_jni.cpp
internal object LlamaBridge {

    fun interface TokenListener {
        fun onToken(utf8: ByteArray)
    }

    init {
        CpuFeatures.loadLibrary("mosaicllm")
    }

    @JvmStatic
    external fun nativeLoad(
        modelFd: Int,
        contextSize: Int,
        threadCount: Int,
        batchThreadCount: Int,
        repack: Boolean,
        cpuMask: Long,
    ): Long

    @JvmStatic
    external fun nativeCpuVariant(): String

    @JvmStatic
    external fun nativeCacheFormat(): String

    @JvmStatic
    external fun nativeConfiguration(handle: Long): String

    // The array holds new prompt tokens, reused tokens, prefill ms, generated tokens, and decode ms.
    @JvmStatic
    external fun nativeGenerationTimings(handle: Long): LongArray

    @JvmStatic
    external fun nativeFree(handle: Long)

    @JvmStatic
    external fun nativeContextSize(handle: Long): Int

    @JvmStatic
    external fun nativeTokenCount(handle: Long, text: String): Int

    @JvmStatic
    external fun nativeCancel(handle: Long)

    @JvmStatic
    external fun nativeNeedsRestore(handle: Long): Boolean

    @JvmStatic
    external fun nativeIsCached(handle: Long, text: String): Boolean

    @JvmStatic
    external fun nativeClearCancel(handle: Long)


    @JvmStatic
    external fun nativeReset(handle: Long)

    @JvmStatic
    external fun nativeSaveState(handle: Long, path: String): Boolean

    @JvmStatic
    external fun nativeRestoreState(handle: Long, path: String, prompt: String): Boolean

    @JvmStatic
    external fun nativeGenerate(
        handle: Long,
        prompt: String,
        maxTokens: Int,
        temperature: Float,
        topP: Float,
        topK: Int,
        presencePenalty: Float,
        toolCallOpen: String,
        stopStrings: Array<String>,
        listener: TokenListener?,
    ): ByteArray
}
