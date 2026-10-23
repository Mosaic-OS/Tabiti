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
package apps.mosaicos.tabiti;

import apps.mosaicos.tabiti.IAssistantCallback;

interface IAssistantService {

    /** No model file is present on the device, so the assistant is unavailable. */
    const int STATE_UNAVAILABLE = 0;
    /** A model is present but not resident in memory; the next ask will load it. */
    const int STATE_IDLE = 1;
    const int STATE_LOADING = 2;
    const int STATE_READY = 3;
    const int STATE_BUSY = 4;
    const int STATE_DOWNLOADING = 5;
    const int STATE_VERIFYING = 6;
    const int STATE_INCOMPATIBLE = 7;
    const int STATE_CORRUPT = 8;

    const int ERROR_UNAVAILABLE = 1;
    const int ERROR_LOAD_FAILED = 2;
    const int ERROR_BUSY = 3;
    const int ERROR_INTERNAL = 4;

    /**
     * Loads the model and prefills the system prompt, so the first question only pays for
     * its own tokens. Safe to call repeatedly; does nothing once the model is resident.
     */
    oneway void prewarm();

    /** Queues a query; replaces any request already in flight from the same caller. */
    oneway void ask(String query, IAssistantCallback callback);

    oneway void cancel();

    /** Cancels anything running and drops the cached context, system prompt included. */
    oneway void forget();

    int getEngineState();

    const int ERROR_MODEL_MISSING = 5;
    const int ERROR_MODEL_REPAIR = 6;
    const int ERROR_NO_SPEECH = 7;
    const int ERROR_MIC_PERMISSION = 8;
    const int ERROR_CONTEXT_FULL = 9;
    const int ERROR_CANCELLED = 10;
    const int ERROR_SPEECH_MODEL_MISSING = 11;
    const int STATE_TRANSCRIBING = 9;

    oneway void observeState(IAssistantCallback callback);
    oneway void removeStateObserver(IAssistantCallback callback);
}
