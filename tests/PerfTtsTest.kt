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

import apps.mosaicos.tabiti.tools.*
import apps.mosaicos.tabiti.tts.*
import apps.mosaicos.tabiti.ui.OfflineEnginePolicy
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

class PerfTtsTest {
    @Test fun preparationReusesAllUnchangedBindings() {
        val engines = listOf("anna", "english")
        val bound = engines.toSet()
        repeat(5) {
            assertFalse(OfflineEnginePolicy.needsPrepare(true, false, true))
            assertTrue(OfflineEnginePolicy.newBindings(engines, bound).isEmpty())
        }
        assertEquals(listOf("anna"), OfflineEnginePolicy.newBindings(engines, setOf("english")))
        assertTrue(OfflineEnginePolicy.needsPrepare(true, true, true))
        assertTrue(OfflineEnginePolicy.needsPrepare(true, false, false))
        assertTrue(OfflineEnginePolicy.needsPrepare(false, false, true))
    }

    @Test fun stopsAndOrtTerminationPreserveTheLoadedSession() {
        assertFalse(TtsFailurePolicy.unload(CancellationException(), false))
        assertFalse(TtsFailurePolicy.unload(InterruptedException(), false))
        assertFalse(TtsFailurePolicy.unload(IllegalStateException("ORT terminate"), true))
        assertTrue(TtsFailurePolicy.unload(IllegalStateException("ORT failure"), false))
    }

    @Test fun staleReadinessRemainsAvailableWhileOnlyOneGenerationCanRefreshIt() {
        val state = TtsReadyState()
        assertFalse(state.known())
        assertFalse(state.fresh(1))
        val ticket = state.ticket()
        assertTrue(state.complete(ticket, true, 100))
        assertTrue(state.fresh(200))
        assertFalse(state.fresh(100_000))
        assertTrue(state.cached())
        state.invalidate()
        assertFalse(state.cached())
        assertFalse(state.complete(ticket, true, 100_001))
        assertFalse(state.known())
        state.complete(state.ticket(), false, 100_002)
        assertTrue(state.known())
        assertTrue(state.fresh(100_100))
        assertFalse(state.fresh(103_000))
    }

    @Test fun onlyMatchingNativeFaultsQuarantine() {
        assertTrue(TtsFailurePolicy.quarantine(true, true, true, 0))
        for (signal in listOf(4, 6, 7, 8, 11, 31)) {
            assertTrue(TtsFailurePolicy.quarantine(true, true, false, signal))
        }
        for (signal in listOf(0, 9, 15)) assertFalse(TtsFailurePolicy.quarantine(true, true, false, signal))
        assertFalse(TtsFailurePolicy.quarantine(false, true, true, 11))
        assertFalse(TtsFailurePolicy.quarantine(true, false, true, 11))
    }

    @Test fun longTextStreamsThroughBoundedBatchesWithTheSamePhonemes() {
        val sentence = HungarianPhonemizer.phonemize("alma.").single()
        val batches = HungarianPhonemizer.batches("alma. ".repeat(130)).toList()
        assertEquals(listOf(64, 64, 2), batches.map { it.size })
        assertTrue(batches.flatten().all { it == sentence })
        assertTrue(runCatching { HungarianPhonemizer.batches("a".repeat(4001)).toList() }.isFailure)
        assertTrue(runCatching { HungarianPhonemizer.batches("a".repeat(500)).toList() }.isFailure)
    }

    @Test fun normalizedIndexScoresAreBitIdenticalToTheBaseline() {
        val names = listOf("Anna", "Albert", "Kov\u00e1cs Anna", "Kovacs Anna", "Anna M\u00e1ria",
            "Nagy B\u00e9la", "Bela Nagy", "O'Connor", "J\u00f3zsef", "M\u00e1rton", "Dr. Kiss", "", "A".repeat(121))
        val queries = names + listOf("Ann\u00e1t", "Albertt", "Kov\u00e1cs Ann\u00e1t", "B\u00e9l\u00e1t",
            "Nagy Bel", "Ann", "Anma", "M\u00e1rtont", "Jozsef", "Anna Anna", "Unknown")
        for (hungarian in listOf(false, true)) for (cap in listOf(1.0, 0.98, 0.97, 0.75)) {
            for (query in queries) for (name in names) {
                val values = listOf(name to cap)
                assertEquals("$query / $name", LegacyContactNames.score(query, values, hungarian),
                    ContactNames.scoreIndexed(query, ContactNames.index(values), hungarian), 0.0)
            }
            val values = names.map { it to cap }
            for (query in queries) assertEquals(LegacyContactNames.score(query, values, hungarian),
                ContactNames.scoreIndexed(query, ContactNames.index(values), hungarian), 0.0)
        }
        assertFalse(ContactChoicePolicy.automatic(listOf(1.0), true, true))
        assertFalse(ContactChoicePolicy.automatic(listOf(0.95, 0.85), false, true))
    }

    @Test fun settingsParseOnceUntilTheirBytesChangeOrAnExplicitWriteInvalidatesThem() {
        val cache = SettingsSnapshot<String>()
        var parses = 0
        fun get(text: String) = cache.get(text.toByteArray()) { "v${++parses}" }
        assertEquals("v1", get("{\"sms\":true}"))
        repeat(10) { assertEquals("v1", get("{\"sms\":true}")) }
        assertEquals("v2", get("{\"sms\":fals}"))
        assertEquals("v3", get("{\"sms\":true}"))
        cache.invalidate()
        assertEquals("v4", get("{\"sms\":true}"))
        assertEquals(4, parses)
    }

    @Test fun calendarLikeEscapesMetacharactersAndBroadensUnicodeForTheExactPostfilter() {
        assertEquals("%100!%!_!!%", CalendarTitleFilter.pattern("100%_!"))
        assertEquals("%", CalendarTitleFilter.pattern("\uD83D\uDE00"))
        assertEquals("%rte%ezlet%", CalendarTitleFilter.pattern("\u00e9rtekezlet"))
        assertEquals("%l%er%", CalendarTitleFilter.pattern("i\u0307lker"))
    }
}
