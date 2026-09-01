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

// Thin JNI surface over llama.cpp; see jni/mosaic_llm_jni.cpp
internal object LlamaBridge {

    fun interface TokenListener {
        fun onToken(text: String)
    }

    init {
        System.loadLibrary("mosaicllm")
    }

    @JvmStatic
    external fun nativeLoad(
        modelPath: String,
        contextSize: Int,
        threadCount: Int,
        batchThreadCount: Int,
    ): Long

    @JvmStatic
    external fun nativeFree(handle: Long)

    @JvmStatic
    external fun nativeContextSize(handle: Long): Int

    @JvmStatic
    external fun nativeTokenCount(handle: Long, text: String): Int

    @JvmStatic
    external fun nativeCancel(handle: Long)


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
        stopStrings: Array<String>,
        listener: TokenListener?,
    ): String
}
