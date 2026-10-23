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
package apps.mosaicos.tabiti

import apps.mosaicos.tabiti.engine.EnginePolicy
import apps.mosaicos.tabiti.ui.StatusFailures
import apps.mosaicos.tabiti.voice.CaptureEndpoint
import apps.mosaicos.tabiti.voice.PromptCache
import org.junit.Assert.*
import org.junit.Test

class PerfEngineTest {
    @Test fun silenceStopsAfterFiveSeconds() {
        val endpoint = CaptureEndpoint()
        repeat(49) { assertFalse(endpoint.add(0.001)) }
        assertTrue(endpoint.add(0.001))
        assertFalse(endpoint.speechSeen)
    }

    @Test fun oneLoudChunkCountsAsSpeech() {
        val endpoint = CaptureEndpoint()
        repeat(3) { endpoint.add(0.001) }
        endpoint.add(0.2)
        assertTrue(endpoint.speechSeen)
    }

    @Test fun confirmedSpeechAndPausesNeedEightQuietChunks() {
        val endpoint = CaptureEndpoint()
        repeat(3) { endpoint.add(0.001) }
        repeat(3) { endpoint.add(0.1) }
        assertTrue(endpoint.speechSeen)
        repeat(7) { assertFalse(endpoint.add(0.001)) }
        assertFalse(endpoint.add(0.1))
        repeat(7) { assertFalse(endpoint.add(0.001)) }
        assertTrue(endpoint.add(0.001))
    }

    @Test fun softTrailingSyllablesDoNotRaiseTheThreshold() {
        val endpoint = CaptureEndpoint()
        repeat(3) { endpoint.add(0.002) }
        endpoint.add(0.2)
        repeat(6) { endpoint.add(0.011) }
        endpoint.add(0.013)
        assertTrue(endpoint.speaking)
    }

    @Test fun promptsCacheEachLanguageAndObserveContactInvalidations() {
        val cache = PromptCache()
        var reads = 0
        fun build() = "contacts-" + ++reads
        assertEquals("contacts-1", cache.get("en", true, ::build))
        assertEquals("contacts-1", cache.get("en", true, ::build))
        assertEquals("contacts-2", cache.get("hu", true, ::build))
        cache.invalidate()
        assertEquals("contacts-3", cache.get("en", true, ::build))
        assertEquals("contacts-4", cache.get("hu", true, ::build))
    }

    @Test fun permissionRevocationAndGrantInvalidateBothLanguages() {
        val cache = PromptCache()
        cache.get("en", true) { "private-name" }
        cache.get("hu", true) { "private-name" }
        assertEquals("generic", cache.get("en", false) { "generic" })
        assertEquals("generic", cache.get("hu", false) { "generic" })
        assertEquals("new-name", cache.get("en", true) { "new-name" })
    }

    @Test fun onlyTheLoadedChatIdCanStopChat() {
        assertTrue(EnginePolicy.stopChat("chat-a", "chat-a"))
        assertFalse(EnginePolicy.stopChat("speech-en", "chat-a"))
        assertFalse(EnginePolicy.stopChat("chat-b", "chat-a"))
        assertFalse(EnginePolicy.stopChat("chat-a", null))
    }

    @Test fun unusedSpeechStopDoesNotQueueBehindChat() {
        assertFalse(EnginePolicy.stopSpeech("speech-en", null, emptyList()))
        assertFalse(EnginePolicy.stopSpeech("speech-en", "speech-hu-small", listOf(null)))
        assertFalse(EnginePolicy.stopSpeech("speech-en", null, listOf("speech-hu-small")))
    }

    @Test fun speechStopWaitsForItsOwnLeaseOrTranscription() {
        assertTrue(EnginePolicy.stopSpeech("speech-en", "speech-en", emptyList()))
        assertTrue(EnginePolicy.stopSpeech("speech-en", null, listOf("speech-en")))
    }

    @Test fun forgetSkipsOnlyAnAlreadyCachedSystemTurn() {
        assertTrue(EnginePolicy.canForget("system", "system", true))
        assertFalse(EnginePolicy.canForget("system", "system", false))
        assertFalse(EnginePolicy.canForget("system-user-cancelled", "system", true))
        assertFalse(EnginePolicy.canForget("old-system", "system", true))
    }

    @Test fun readinessNeedsThreeConsecutiveFailuresAndRecoversImmediately() {
        val failures = StatusFailures()
        assertFalse(failures.unavailable(false))
        assertFalse(failures.unavailable(false))
        assertFalse(failures.unavailable(true))
        assertFalse(failures.unavailable(false))
        assertFalse(failures.unavailable(false))
        assertTrue(failures.unavailable(false))
        assertTrue(failures.unavailable(false))
        assertFalse(failures.unavailable(true))
        assertFalse(failures.unavailable(false))
    }
}
