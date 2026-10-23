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
#include <chrono>
#include <cmath>
#include <new>
#include <memory>
#include <string>
#include <cstdio>
#include <fcntl.h>
#include <unistd.h>
#include <vector>

#include "core_affinity.h"
#include "whisper.h"

#define LOG_TAG "MosaicWhisper"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

#ifndef MOSAIC_CPU_VARIANT
#define MOSAIC_CPU_VARIANT "armv8.2-a+dotprod+fp16"
#endif
constexpr char CPU_VARIANT[] = MOSAIC_CPU_VARIANT;

using Clock = std::chrono::steady_clock;

jlong elapsedMillis(Clock::time_point started) {
    return std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now() - started).count();
}

struct LoadTiming {
    JNIEnv *env;
    jlongArray output;
    Clock::time_point started = Clock::now();

    ~LoadTiming() {
        if (output == nullptr || env->ExceptionCheck() || env->GetArrayLength(output) < 4) return;
        const jlong ms = elapsedMillis(started);
        env->SetLongArrayRegion(output, 0, 1, &ms);
    }
};

struct Whisper {
    whisper_context *ctx = nullptr;
    int64_t cpuMask = 0;
    std::string prompt;
    std::vector<whisper_token> promptTokens;
    ~Whisper() { if (ctx != nullptr) whisper_free(ctx); }
};

struct TranscriptionTiming {
    int encoderRuns = 0;
    std::atomic<int> attempts{0};
    Clock::time_point firstEncoder;
};

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_apps_mosaicos_tabiti_voice_WhisperBridge_nativeCreateCancellation(JNIEnv *, jclass) {
    return reinterpret_cast<jlong>(new (std::nothrow) std::atomic<bool>(false));
}

JNIEXPORT void JNICALL
Java_apps_mosaicos_tabiti_voice_WhisperBridge_nativeCancel(JNIEnv *, jclass, jlong handle) {
    if (handle != 0) reinterpret_cast<std::atomic<bool> *>(handle)->store(true);
}

JNIEXPORT void JNICALL
Java_apps_mosaicos_tabiti_voice_WhisperBridge_nativeFreeCancellation(JNIEnv *, jclass, jlong handle) {
    delete reinterpret_cast<std::atomic<bool> *>(handle);
}


JNIEXPORT jstring JNICALL
Java_apps_mosaicos_tabiti_voice_WhisperBridge_nativeCpuVariant(JNIEnv *env, jclass /*clazz*/) {
    return env->NewStringUTF(CPU_VARIANT);
}

JNIEXPORT jlong JNICALL
Java_apps_mosaicos_tabiti_voice_WhisperBridge_nativeInit(
        JNIEnv *env, jclass /*clazz*/, jint modelFd, jlong cancellation, jlong cpuMask, jlongArray timings) try {
    auto *cancel = reinterpret_cast<std::atomic<bool> *>(cancellation);
    if (cancel == nullptr || cancel->load()) return 0;
    auto held = std::make_unique<Whisper>();
    held->cpuMask = cpuMask;
    const LoadTiming loadTiming{env, timings};
    const int retained = fcntl(modelFd, F_DUPFD_CLOEXEC, 0);
    if (retained < 0) return 0;
    FILE *file = fdopen(retained, "rb");
    if (file == nullptr) {
        close(retained);
        return 0;
    }
    if (fseeko(file, 0, SEEK_SET) != 0) {
        fclose(file);
        return 0;
    }
    whisper_model_loader loader{};
    loader.context = file;
    loader.read = [](void *source, void *output, size_t size) {
        return fread(output, 1, size, static_cast<FILE *>(source));
    };
    loader.eof = [](void *source) { return feof(static_cast<FILE *>(source)) != 0; };
    // The retained FILE is closed here so read errors can be checked after the loader returns.
    loader.close = [](void *) {};
    // Whisper debug traces can contain private prompt tokens.
    whisper_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
    whisper_context_params params = whisper_context_default_params();
    params.use_gpu = false;
    const std::unique_ptr<FILE, decltype(&fclose)> input(file, fclose);
    held->ctx = whisper_init_with_params(&loader, params);
    const bool readFailed = ferror(file) != 0;
    posix_fadvise(fileno(file), 0, 0, POSIX_FADV_DONTNEED);
    if (readFailed || cancel->load()) return 0;
    if (held->ctx == nullptr) {
        LOGE("Could not load whisper model");
        return 0;
    }
    LOGI("Whisper model loaded");
    return reinterpret_cast<jlong>(held.release());
} catch (...) {
    return 0;
}

JNIEXPORT void JNICALL
Java_apps_mosaicos_tabiti_voice_WhisperBridge_nativeFree(
        JNIEnv * /*env*/, jclass /*clazz*/, jlong handle) {
    if (handle != 0) {
        delete reinterpret_cast<Whisper *>(handle);
    }
}

JNIEXPORT jstring JNICALL
Java_apps_mosaicos_tabiti_voice_WhisperBridge_nativeTranscribe(
        JNIEnv *env, jclass /*clazz*/, jlong handle, jfloatArray pcm, jint threadCount, jint language,
        jbyteArray initialPrompt, jlong cancellation, jlongArray timings) try {
    auto *held = reinterpret_cast<Whisper *>(handle);
    auto *cancel = reinterpret_cast<std::atomic<bool> *>(cancellation);
    if (held == nullptr || cancel == nullptr || cancel->load()) return env->NewStringUTF("");
    auto *ctx = held->ctx;
    if (ctx == nullptr || pcm == nullptr || (language != 0 && language != 1) ||
            (language == 1 && !whisper_is_multilingual(ctx))) {
        return env->NewStringUTF("");
    }

    const jsize sampleCount = env->GetArrayLength(pcm);
    if (sampleCount <= 0 || sampleCount > 192000) return env->NewStringUTF("");
    std::vector<float> samples(sampleCount);
    env->GetFloatArrayRegion(pcm, 0, sampleCount, samples.data());
    if (env->ExceptionCheck()) return nullptr;
    for (float &sample : samples) {
        if (!std::isfinite(sample)) return env->NewStringUTF("");
        sample = std::clamp(sample, -1.0f, 1.0f);
    }

    std::string prompt;
    if (initialPrompt != nullptr) {
        const jsize bytes = env->GetArrayLength(initialPrompt);
        if (bytes > 0 && bytes <= 1024) {
            prompt.resize(bytes);
            env->GetByteArrayRegion(initialPrompt, 0, bytes, reinterpret_cast<jbyte *>(prompt.data()));
            if (env->ExceptionCheck()) return nullptr;
            if (prompt.find('\0') != std::string::npos) prompt.clear();
        }
    }
    if (held->prompt != prompt) {
        // Whole words are dropped to fit a 160-token budget below Whisper's 224-token prompt window.
        std::string trimmed = prompt;
        std::vector<whisper_token> tokens(160);
        int count = 0;
        while ((count = whisper_tokenize(ctx, trimmed.c_str(), tokens.data(), 160)) < 0) {
            const size_t lastWord = trimmed.rfind(' ');
            if (lastWord == std::string::npos) trimmed.clear();
            else trimmed.resize(lastWord);
        }
        tokens.resize(count);
        held->prompt = prompt;
        held->promptTokens = std::move(tokens);
    }
    whisper_full_params params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    params.prompt_tokens = held->promptTokens.empty() ? nullptr : held->promptTokens.data();
    params.prompt_n_tokens = static_cast<int>(held->promptTokens.size());
    params.no_context = true;
    params.abort_callback_user_data = cancel;
    params.abort_callback = [](void *data) { return static_cast<std::atomic<bool> *>(data)->load(); };
    params.language = language == 1 ? "hu" : "en";
    params.translate = false;
    params.n_threads = threadCount;
    params.no_timestamps = true;
	
    // One utterance in, one line out; the assistant never feeds it long audio.
    params.single_segment = true;
    params.suppress_blank = true;
    params.print_progress = false;
    params.print_realtime = false;
    params.print_special = false;

    TranscriptionTiming timing;
    params.encoder_begin_callback_user_data = &timing;
    params.encoder_begin_callback = [](whisper_context *, whisper_state *, void *data) {
        auto *value = static_cast<TranscriptionTiming *>(data);
        if (value->encoderRuns++ == 0) value->firstEncoder = Clock::now();
        return true;
    };
    params.logits_filter_callback_user_data = &timing;
    // An empty decoder sequence marks one temperature attempt, before any output token is sampled.
    params.logits_filter_callback = [](whisper_context *, whisper_state *, const whisper_token_data *,
                                      int count, float *, void *data) {
        if (count == 0) static_cast<TranscriptionTiming *>(data)->attempts.fetch_add(1, std::memory_order_relaxed);
    };

    whisper_reset_timings(ctx);
    mosaic::pinToCores(held->cpuMask, threadCount);
    const int result = whisper_full(ctx, params, samples.data(), sampleCount);
    const jlong decodingWindowMs = timing.encoderRuns == 0 ? 0 : elapsedMillis(timing.firstEncoder);
    jlong encodeMs = -1;
    jlong decodeMs = -1;
    if (result == 0) {
        const std::unique_ptr<whisper_timings> measured(whisper_get_timings(ctx));
        if (measured != nullptr) {
            encodeMs = static_cast<jlong>(measured->encode_ms * timing.encoderRuns);
            decodeMs = std::max<jlong>(0, decodingWindowMs - encodeMs);
        }
    }
    const jlong values[] = {encodeMs, decodeMs, std::max(0, timing.attempts.load() - timing.encoderRuns)};
    if (timings != nullptr && !env->ExceptionCheck() && env->GetArrayLength(timings) >= 4) {
        env->SetLongArrayRegion(timings, 1, 3, values);
    }
    if (cancel->load()) return env->NewStringUTF("");
    if (result != 0) {
        LOGE("Transcription failed");
        jclass error = env->FindClass("java/io/IOException");
        if (error != nullptr) env->ThrowNew(error, "Speech model unavailable");
        return nullptr;
    }

    std::string text;
    const int segments = whisper_full_n_segments(ctx);
    for (int i = 0; i < segments; ++i) {
        const char *segment = whisper_full_get_segment_text(ctx, i);
        if (segment != nullptr) {
            text += segment;
        }
    }
    LOGI("Transcribed %d samples into %zu chars", static_cast<int>(sampleCount), text.size());
    return env->NewStringUTF(text.c_str());
} catch (...) {
    jclass error = env->FindClass("java/io/IOException");
    if (error != nullptr) env->ThrowNew(error, "Speech model unavailable");
    return nullptr;
}

}  // extern "C"
