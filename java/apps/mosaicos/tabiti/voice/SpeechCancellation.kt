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

import java.util.concurrent.atomic.AtomicBoolean

internal class SpeechCancellation {
    val cancelled = AtomicBoolean()
    @Volatile var modelId: String? = null
    private var native = 0L

    @Synchronized fun begin(): Long {
        if (cancelled.get()) return 0L
        native = WhisperBridge.nativeCreateCancellation()
        return native
    }

    @Synchronized fun cancel() {
        cancelled.set(true)
        if (native != 0L) WhisperBridge.nativeCancel(native)
    }

    @Synchronized fun close() {
        if (native != 0L) WhisperBridge.nativeFreeCancellation(native)
        native = 0L
    }
}
