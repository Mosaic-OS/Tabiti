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

internal class TtsReadyState {
    private var generation = 0L
    private var ready = false
    private var checkedAt = Long.MIN_VALUE

    @Synchronized fun ticket(): Long = generation

    @Synchronized fun complete(ticket: Long, available: Boolean, now: Long): Boolean {
        if (ticket != generation) return false
        ready = available
        checkedAt = now
        return available
    }

    @Synchronized fun available(now: Long): Boolean = ready && now - checkedAt in 0..MAX_AGE_MS
    @Synchronized fun cached(): Boolean = ready
    @Synchronized fun known(): Boolean = checkedAt != Long.MIN_VALUE
    @Synchronized fun fresh(now: Long): Boolean = known() && now - checkedAt in
        0..(if (ready) MAX_AGE_MS else 2_000L)

    @Synchronized fun invalidate() {
        generation++
        ready = false
        checkedAt = Long.MIN_VALUE
    }

    companion object {
        const val MAX_AGE_MS = 90_000L
    }
}
