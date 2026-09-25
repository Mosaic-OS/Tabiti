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

#include <jni.h>
#include <android/log.h>

#include <algorithm>
#include <atomic>
#include <cstring>
#include <cstdio>
#include <fcntl.h>
#include <unistd.h>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

#include "llama.h"

#define LOG_TAG "MosaicLlm"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

struct MosaicLlm {
    FILE *modelFile = nullptr;
    llama_model *model = nullptr;
    llama_context *ctx = nullptr;
    const llama_vocab *vocab = nullptr;
    std::atomic<bool> cancel{false};

    // Tokens currently held in the KV cache, and the exact text they were built from, so
    // the next prompt can be recognised as an extension of it.
    std::vector<llama_token> cached;
    std::string cachedText;

    ~MosaicLlm() {
        if (ctx != nullptr) {
            llama_free(ctx);
        }
        if (model != nullptr) {
            llama_model_free(model);
        }
        if (modelFile != nullptr) fclose(modelFile);
    }
};

MosaicLlm *fromHandle(jlong handle) {
    return reinterpret_cast<MosaicLlm *>(handle);
}

void forwardLog(ggml_log_level level, const char *text, void * /*userData*/) {
    if (level == GGML_LOG_LEVEL_ERROR) {
        LOGE("%s", text);
    }
}

/**
 * Returns how many trailing bytes of the buffer belong to a UTF-8 sequence that is not
 * finished yet, so a multi-byte character is never split across two callbacks.
 */
size_t danglingUtf8Bytes(const std::string &buffer) {
    const size_t size = buffer.size();
    const size_t maxLookback = size < 4 ? size : 4;
    for (size_t back = 1; back <= maxLookback; ++back) {
        const auto byte = static_cast<unsigned char>(buffer[size - back]);
        if ((byte & 0xC0) == 0x80) {
            continue;  // Continuation byte, keep walking backwards.
        }
        size_t expected = 1;
        if ((byte & 0xE0) == 0xC0) {
            expected = 2;
        } else if ((byte & 0xF0) == 0xE0) {
            expected = 3;
        } else if ((byte & 0xF8) == 0xF0) {
            expected = 4;
        }
        return back < expected ? back : 0;
    }
    return 0;
}

std::string jstringToUtf8(JNIEnv *env, jstring value) {
    if (value == nullptr) {
        return {};
    }
    const char *chars = env->GetStringUTFChars(value, nullptr);
    if (chars == nullptr) {
        return {};
    }
    std::string result(chars, env->GetStringUTFLength(value));
    env->ReleaseStringUTFChars(value, chars);
    return result;
}

std::vector<llama_token> tokenize(const MosaicLlm *llm, const std::string &text, bool addSpecial) {
    const int32_t needed = -llama_tokenize(
            llm->vocab, text.data(), static_cast<int32_t>(text.size()),
            nullptr, 0, addSpecial, /* parse_special */ true);
    if (needed <= 0) {
        return {};
    }
    std::vector<llama_token> tokens(needed);
    const int32_t written = llama_tokenize(
            llm->vocab, text.data(), static_cast<int32_t>(text.size()),
            tokens.data(), needed, addSpecial, /* parse_special */ true);
    if (written < 0) {
        return {};
    }
    tokens.resize(written);
    return tokens;
}

std::string tokenToPiece(const MosaicLlm *llm, llama_token token) {
    char stack[128];
    int32_t length = llama_token_to_piece(
            llm->vocab, token, stack, sizeof(stack), 0, /* special */ false);
    if (length >= 0) {
        return {stack, static_cast<size_t>(length)};
    }
    std::string heap(-length, '\0');
    length = llama_token_to_piece(
            llm->vocab, token, heap.data(), static_cast<int32_t>(heap.size()), 0, false);
    if (length < 0) {
        return {};
    }
    heap.resize(length);
    return heap;
}

/** Returns the matched stop string, or an empty string when the text does not end with one. */
std::string matchStopString(const std::string &text, const std::vector<std::string> &stops) {
    for (const auto &stop : stops) {
        if (stop.empty() || text.size() < stop.size()) {
            continue;
        }
        if (text.compare(text.size() - stop.size(), stop.size(), stop) == 0) {
            return stop;
        }
    }
    return {};
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_apps_mosaicos_timty_engine_LlamaBridge_nativeLoad(
        JNIEnv * /*env*/, jclass /*clazz*/, jint modelFd, jint contextSize, jint threadCount,
        jint batchThreadCount) {
    static std::once_flag backendOnce;
    std::call_once(backendOnce, []() {
        llama_log_set(forwardLog, nullptr);
        llama_backend_init();
    });

    const int retained = fcntl(modelFd, F_DUPFD_CLOEXEC, 0);
    if (retained < 0) return 0;
    auto llm = std::make_unique<MosaicLlm>();
    llm->modelFile = fdopen(retained, "rb");
    if (llm->modelFile == nullptr) {
        close(retained);
        return 0;
    }
    if (fseeko(llm->modelFile, 0, SEEK_SET) != 0) return 0;

    llama_model_params modelParams = llama_model_default_params();
    modelParams.n_gpu_layers = 0;
    // Weight pages stay file-backed and therefore evictable, which is what makes a
    // multi-gigabyte model survivable next to the rest of the system on an 8 GB device.
    // Deliberately not MMAP_MLOCK: pinning the weights would defeat exactly that.
    modelParams.load_mode = LLAMA_LOAD_MODE_MMAP;

    llm->model = llama_model_load_from_file_ptr(llm->modelFile, modelParams);
    if (llm->model == nullptr) {
        LOGE("Failed to load verified model descriptor");
        return 0;
    }
    llm->vocab = llama_model_get_vocab(llm->model);

    llama_context_params contextParams = llama_context_default_params();
    contextParams.n_ctx = static_cast<uint32_t>(contextSize);
    contextParams.n_batch = 256;
    contextParams.n_ubatch = 256;
    // Decode is bandwidth-bound, so the little cores only add stragglers to each step.
    // Prefill is a compute-bound GEMM that parallelises across tokens, so it takes them all.
    contextParams.n_threads = threadCount;
    contextParams.n_threads_batch = batchThreadCount;
    contextParams.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_AUTO;

    llm->ctx = llama_init_from_model(llm->model, contextParams);
    if (llm->ctx == nullptr) {
        LOGE("Failed to create a model context");
        return 0;
    }

    LOGI("Loaded verified model (ctx=%d, threads=%d, batch threads=%d)",
         contextSize, threadCount, batchThreadCount);
    return reinterpret_cast<jlong>(llm.release());
}

JNIEXPORT void JNICALL
Java_apps_mosaicos_timty_engine_LlamaBridge_nativeFree(
        JNIEnv * /*env*/, jclass /*clazz*/, jlong handle) {
    delete fromHandle(handle);
}

JNIEXPORT jint JNICALL
Java_apps_mosaicos_timty_engine_LlamaBridge_nativeContextSize(
        JNIEnv * /*env*/, jclass /*clazz*/, jlong handle) {
    MosaicLlm *llm = fromHandle(handle);
    return llm == nullptr ? 0 : static_cast<jint>(llama_n_ctx(llm->ctx));
}

JNIEXPORT jint JNICALL
Java_apps_mosaicos_timty_engine_LlamaBridge_nativeTokenCount(
        JNIEnv *env, jclass /*clazz*/, jlong handle, jstring text) {
    MosaicLlm *llm = fromHandle(handle);
    if (llm == nullptr) {
        return 0;
    }
    return static_cast<jint>(tokenize(llm, jstringToUtf8(env, text), false).size());
}

JNIEXPORT void JNICALL
Java_apps_mosaicos_timty_engine_LlamaBridge_nativeReset(
        JNIEnv * /*env*/, jclass /*clazz*/, jlong handle) {
    MosaicLlm *llm = fromHandle(handle);
    if (llm == nullptr) {
        return;
    }
    llama_memory_clear(llama_get_memory(llm->ctx), true);
    llm->cached.clear();
    llm->cachedText.clear();
    LOGI("Context cleared");
}

JNIEXPORT jboolean JNICALL
Java_apps_mosaicos_timty_engine_LlamaBridge_nativeSaveState(
        JNIEnv *env, jclass /*clazz*/, jlong handle, jstring pathText) {
    MosaicLlm *llm = fromHandle(handle);
    if (llm == nullptr || llm->cached.empty()) {
        return JNI_FALSE;
    }
    const std::string path = jstringToUtf8(env, pathText);
    if (path.empty()) {
        return JNI_FALSE;
    }
    const size_t written = llama_state_seq_save_file(
            llm->ctx, path.c_str(), 0, llm->cached.data(), llm->cached.size());
    if (written == 0) {
        LOGE("Could not save warm state to %s", path.c_str());
        return JNI_FALSE;
    }
    LOGI("Saved %zu tokens of warm state, %zu bytes", llm->cached.size(), written);
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_apps_mosaicos_timty_engine_LlamaBridge_nativeRestoreState(
        JNIEnv *env, jclass /*clazz*/, jlong handle, jstring pathText, jstring promptText) {
    MosaicLlm *llm = fromHandle(handle);
    if (llm == nullptr) {
        return JNI_FALSE;
    }
    const std::string path = jstringToUtf8(env, pathText);
    const std::string prompt = jstringToUtf8(env, promptText);
    if (path.empty() || prompt.empty()) {
        return JNI_FALSE;
    }

    const std::vector<llama_token> expected = tokenize(llm, prompt, /* addSpecial */ false);
    if (expected.empty()) {
        return JNI_FALSE;
    }

    llama_memory_t memory = llama_get_memory(llm->ctx);
    llama_memory_clear(memory, true);

    std::vector<llama_token> restored(expected.size());
    size_t count = 0;
    const size_t read = llama_state_seq_load_file(
            llm->ctx, path.c_str(), 0, restored.data(), restored.size(), &count);

    // A file written by an earlier build tokenizes differently; prefilling is the fallback,
    // and accepting a mismatch would answer from a KV cache that is not this prompt.
    if (read == 0 || count != expected.size()
            || !std::equal(expected.begin(), expected.end(), restored.begin())) {
        llama_memory_clear(memory, true);
        llm->cached.clear();
        llm->cachedText.clear();
        LOGI("Warm state unusable, prefilling instead");
        return JNI_FALSE;
    }

    llm->cached = expected;
    llm->cachedText = prompt;
    LOGI("Restored %zu tokens of warm state", count);
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_apps_mosaicos_timty_engine_LlamaBridge_nativeCancel(
        JNIEnv * /*env*/, jclass /*clazz*/, jlong handle) {
    MosaicLlm *llm = fromHandle(handle);
    if (llm != nullptr) {
        llm->cancel.store(true);
    }
}

JNIEXPORT jstring JNICALL
Java_apps_mosaicos_timty_engine_LlamaBridge_nativeGenerate(
        JNIEnv *env, jclass /*clazz*/, jlong handle, jstring promptText, jint maxTokens,
        jfloat temperature, jfloat topP, jint topK, jfloat presencePenalty,
        jobjectArray stopStrings, jobject listener) {
    MosaicLlm *llm = fromHandle(handle);
    if (llm == nullptr) {
        return env->NewStringUTF("");
    }
    llm->cancel.store(false);

    std::vector<std::string> stops;
    if (stopStrings != nullptr) {
        const jsize count = env->GetArrayLength(stopStrings);
        stops.reserve(count);
        for (jsize i = 0; i < count; ++i) {
            auto element = reinterpret_cast<jstring>(env->GetObjectArrayElement(stopStrings, i));
            stops.push_back(jstringToUtf8(env, element));
            env->DeleteLocalRef(element);
        }
    }

    jmethodID onToken = nullptr;
    if (listener != nullptr) {
        jclass listenerClass = env->GetObjectClass(listener);
        onToken = env->GetMethodID(listenerClass, "onToken", "(Ljava/lang/String;)V");
        env->DeleteLocalRef(listenerClass);
    }

    const std::string prompt = jstringToUtf8(env, promptText);

    std::vector<llama_token> tokens;
    size_t reuse = 0;
    const size_t heldBefore = llm->cached.size();
    if (!llm->cachedText.empty() && prompt.size() > llm->cachedText.size()
            && prompt.compare(0, llm->cachedText.size(), llm->cachedText) == 0) {
        std::vector<llama_token> suffix =
                tokenize(llm, prompt.substr(llm->cachedText.size()), /* addSpecial */ false);
        if (!suffix.empty()) {
            tokens = llm->cached;
            tokens.insert(tokens.end(), suffix.begin(), suffix.end());
            reuse = llm->cached.size();
        }
    }
    if (reuse == 0) {
        tokens = tokenize(llm, prompt, /* addSpecial */ false);
        llm->cachedText.clear();
    }
    if (tokens.empty()) {
        LOGE("Prompt tokenized to nothing");
        return env->NewStringUTF("");
    }

    const auto contextSize = static_cast<int32_t>(llama_n_ctx(llm->ctx));
    if (static_cast<int32_t>(tokens.size()) >= contextSize) {
        LOGE("Prompt of %zu tokens does not fit in a context of %d", tokens.size(), contextSize);
        return env->NewStringUTF("");
    }

    if (reuse == 0) {
        llama_memory_clear(llama_get_memory(llm->ctx), true);
    }
    llm->cached.resize(reuse);

    llama_sampler *sampler = llama_sampler_chain_init(llama_sampler_chain_default_params());
    if (presencePenalty > 0.0f) {
        llama_sampler_chain_add(sampler, llama_sampler_init_penalties(
                llama_vocab_n_tokens(llm->vocab),
                /* penalty_last_n */ 256, /* penalty_repeat */ 1.0f,
                /* penalty_freq */ 0.0f, presencePenalty));
    }
    llama_sampler_chain_add(sampler, llama_sampler_init_top_k(topK));
    llama_sampler_chain_add(sampler, llama_sampler_init_top_p(topP, 1));
    llama_sampler_chain_add(sampler, llama_sampler_init_temp(temperature));
    llama_sampler_chain_add(sampler, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));

    std::string full;
    std::string pending;
    auto position = static_cast<int32_t>(reuse);

    // Prefill in n_batch-sized chunks so a long prompt cannot overrun the batch.
    const int32_t batchSize = 256;
    bool decodeFailed = false;
    bool engineFailed = false;
    for (size_t offset = reuse; offset < tokens.size(); offset += batchSize) {
        if (llm->cancel.load()) {
            decodeFailed = true;
            break;
        }
        const auto chunk = static_cast<int32_t>(
                std::min<size_t>(batchSize, tokens.size() - offset));
        llama_batch batch = llama_batch_get_one(tokens.data() + offset, chunk);
        if (llama_decode(llm->ctx, batch) != 0) {
            LOGE("llama_decode failed during prefill");
            engineFailed = !llm->cancel.load();
            decodeFailed = true;
            break;
        }
        position += chunk;
    }
    if (decodeFailed) {
        llm->cached.clear();
        llm->cachedText.clear();
    } else {
        llm->cached = tokens;
        llm->cachedText = prompt;
        // "held" distinguishes a cache that was wiped from one whose prompt diverged early.
        LOGI("Prefill: %zu tokens, %zu reused (cache held %zu)",
             tokens.size(), reuse, heldBefore);
    }
    int32_t generatedCount = 0;

    for (int32_t generated = 0; !decodeFailed && generated < maxTokens; ++generated) {
        if (llm->cancel.load()) {
            break;
        }

        const llama_token token = llama_sampler_sample(sampler, llm->ctx, -1);
        if (llama_vocab_is_eog(llm->vocab, token)) {
            break;
        }

        const std::string piece = tokenToPiece(llm, token);
        full += piece;
        pending += piece;

        const std::string matched = matchStopString(full, stops);
        if (!matched.empty()) {
            full.resize(full.size() - matched.size());
            break;
        }

        if (onToken != nullptr) {
            const size_t dangling = danglingUtf8Bytes(pending);
            if (pending.size() > dangling) {
                const std::string flushable = pending.substr(0, pending.size() - dangling);
                pending.erase(0, flushable.size());
                jstring chunk = env->NewStringUTF(flushable.c_str());
                env->CallVoidMethod(listener, onToken, chunk);
                env->DeleteLocalRef(chunk);
                if (env->ExceptionCheck()) {
                    env->ExceptionClear();
                    break;
                }
            }
        }

        if (position >= contextSize - 1) {
            LOGE("Ran out of context at %d tokens", position);
            break;
        }

        llama_batch batch = llama_batch_get_one(const_cast<llama_token *>(&token), 1);
        if (llama_decode(llm->ctx, batch) != 0) {
            LOGE("llama_decode failed during generation");
            engineFailed = !llm->cancel.load();
            llm->cached.clear();
            llm->cachedText.clear();
            break;
        }
        // Only tokens that actually reached the cache may be claimed as cached.
        llm->cached.push_back(token);
        llm->cachedText += piece;
        position += 1;
        generatedCount = generated + 1;
    }
    LOGI("Generated %d tokens", generatedCount);

    llama_sampler_free(sampler);
    if (engineFailed) {
        jclass error = env->FindClass("java/io/IOException");
        if (error != nullptr) env->ThrowNew(error, "Model inference unavailable");
        return nullptr;
    }
    return env->NewStringUTF(full.c_str());
}

}  // extern "C"
