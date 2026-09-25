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

#include <string>
#include <cstdio>
#include <fcntl.h>
#include <unistd.h>
#include <vector>

#include "whisper.h"

#define LOG_TAG "MosaicWhisper"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

extern "C" {

JNIEXPORT jlong JNICALL
Java_apps_mosaicos_timty_voice_WhisperBridge_nativeInit(
        JNIEnv * /*env*/, jclass /*clazz*/, jint modelFd) {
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
    whisper_context_params params = whisper_context_default_params();
    params.use_gpu = false;
    whisper_context *ctx = whisper_init_with_params(&loader, params);
    const bool readFailed = ferror(file) != 0;
    fclose(file);
    if (readFailed && ctx != nullptr) {
        whisper_free(ctx);
        return 0;
    }
    if (ctx == nullptr) {
        LOGE("Could not load whisper model");
        return 0;
    }
    LOGI("Whisper model loaded");
    return reinterpret_cast<jlong>(ctx);
}

JNIEXPORT void JNICALL
Java_apps_mosaicos_timty_voice_WhisperBridge_nativeFree(
        JNIEnv * /*env*/, jclass /*clazz*/, jlong handle) {
    if (handle != 0) {
        whisper_free(reinterpret_cast<whisper_context *>(handle));
    }
}

JNIEXPORT jstring JNICALL
Java_apps_mosaicos_timty_voice_WhisperBridge_nativeTranscribe(
        JNIEnv *env, jclass /*clazz*/, jlong handle, jfloatArray pcm, jint threadCount) {
    auto *ctx = reinterpret_cast<whisper_context *>(handle);
    if (ctx == nullptr || pcm == nullptr) {
        return env->NewStringUTF("");
    }

    const jsize sampleCount = env->GetArrayLength(pcm);
    std::vector<float> samples(sampleCount);
    env->GetFloatArrayRegion(pcm, 0, sampleCount, samples.data());

    whisper_full_params params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    params.language = "en";
    params.translate = false;
    params.n_threads = threadCount;
    params.no_timestamps = true;
	
    // One utterance in, one line out; the assistant never feeds it long audio.
    params.single_segment = true;
    params.suppress_blank = true;
    params.print_progress = false;
    params.print_realtime = false;
    params.print_special = false;

    if (whisper_full(ctx, params, samples.data(), sampleCount) != 0) {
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
}

}  // extern "C"
