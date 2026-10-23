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
package apps.mosaicos.tabiti.tts

import java.util.concurrent.CancellationException

internal object TtsFailurePolicy {
    fun unload(failure: Throwable, cancelled: Boolean): Boolean =
        !cancelled && failure !is CancellationException && failure !is InterruptedException

    fun quarantine(sameBoot: Boolean, matchingProcess: Boolean, nativeCrash: Boolean, signal: Int): Boolean =
        sameBoot && matchingProcess && (nativeCrash || signal in setOf(4, 6, 7, 8, 11, 31))
}
