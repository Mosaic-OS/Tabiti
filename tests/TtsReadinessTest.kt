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

import apps.mosaicos.tabiti.ui.OfflineEnginePolicy
import apps.mosaicos.tabiti.ui.OfflineVoice
import org.junit.Assert.*
import org.junit.Test

class TtsReadinessTest {
    @Test fun coldResultRemainsUsableAfterTheOldDeadline() {
        val state = TtsReadyState()
        val ticket = state.ticket()
        assertFalse(state.available(400))
        assertTrue(state.complete(ticket, true, 1_500))
        assertTrue(state.available(1_501))
    }

    @Test fun everyNonReadyResultFailsClosed() {
        val state = TtsReadyState()
        assertFalse(state.available(0))
        state.complete(state.ticket(), true, 100)
        assertFalse(state.complete(state.ticket(), false, 101))
        assertFalse(state.available(101))
    }

    @Test fun stopDeleteOrLeaseLossRejectsLateReadyResults() {
        val state = TtsReadyState()
        val beforeStop = state.ticket()
        state.complete(beforeStop, true, 100)
        state.invalidate()
        assertFalse(state.available(101))
        assertFalse(state.complete(beforeStop, true, 102))
        assertFalse(state.available(102))
        assertTrue(state.complete(state.ticket(), true, 103))
        assertTrue(state.available(103))
    }

    @Test fun expiredOrReversedClockCannotKeepAReadyResult() {
        val state = TtsReadyState()
        state.complete(state.ticket(), true, 100)
        assertFalse(state.available(99))
        assertTrue(state.available(100 + TtsReadyState.MAX_AGE_MS))
        assertFalse(state.available(101 + TtsReadyState.MAX_AGE_MS))
    }

    @Test fun discoveryWaitsForKnownInstalledAnnaButIsBounded() {
        assertTrue(OfflineEnginePolicy.waitForHungarian(true, false, false))
        assertFalse(OfflineEnginePolicy.waitForHungarian(false, false, false))
        assertFalse(OfflineEnginePolicy.waitForHungarian(true, true, false))
        assertFalse(OfflineEnginePolicy.waitForHungarian(true, false, true))
    }

    @Test fun annaWinsOnceReadyAndNetworkOrMissingVoicesNeverWin() {
        val own = OfflineEnginePolicy.HUNGARIAN
        val fallback = "example.offline.engine"
        val other = OfflineVoice(fallback, "voice", "hu", false, true)
        val anna = OfflineVoice(own, "anna", "hu", false, true)
        val engines = setOf(own, fallback)
        assertEquals(other, OfflineEnginePolicy.choose("hu", listOf(other), engines))
        assertEquals(anna, OfflineEnginePolicy.choose("hu", listOf(other, anna), engines))
        assertEquals(other, OfflineEnginePolicy.choose("hu", listOf(other, anna.copy(installed = false)), engines))
        assertEquals(other, OfflineEnginePolicy.choose("hu", listOf(other, anna.copy(network = true)), engines))
        assertEquals(other, OfflineEnginePolicy.choose("hu", listOf(other, anna), setOf(fallback)))
    }
}
