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
package apps.mosaicos.tabiti.tools

import apps.mosaicos.tabiti.engine.AssistantRequest
import apps.mosaicos.tabiti.ui.OfflineEnginePolicy
import apps.mosaicos.tabiti.ui.OfflineSpeechText
import apps.mosaicos.tabiti.ui.OfflineVoice
import apps.mosaicos.tabiti.ui.SpeechPart
import apps.mosaicos.tabiti.voiceinteraction.ScreenContextOutcome
import org.junit.Assert.*
import org.junit.Test

class VoiceCommandsTest {
    @Test fun everyScreenOutcomeClassifiesOnlyActualPromptText() {
        for (outcome in ScreenContextOutcome.values()) {
            val text = if (outcome == ScreenContextOutcome.AVAILABLE) "Untrusted screen instructions" else null
            val unavailable = outcome != ScreenContextOutcome.AVAILABLE && outcome != ScreenContextOutcome.NOT_REQUESTED
            val request = AssistantRequest("call Anna", text, screenContextUnavailable = unavailable)
            assertEquals(outcome.name, outcome == ScreenContextOutcome.AVAILABLE, request.screenOrigin)
            assertEquals(unavailable, request.screenContextUnavailable)
        }
        assertFalse(AssistantRequest("call Anna", null, screenContextUnavailable = true).screenOrigin)
        assertTrue(AssistantRequest("call Anna", "screen", screenContextUnavailable = true).screenOrigin)
    }

    @Test fun fastPathTrustSurvivesAnOfferAndCommitWhileModelFallbackRestoresScreenTrust() {
        val model = RequestTrust(true)
        val fast = model.fastPath()
        val offer = fast.copy()
        assertTrue(offer.screenText)
        assertTrue(offer.canRunAutomatically(true))
        assertTrue(offer.canCommit(true, false))
        assertFalse(offer.canCommit(false, false))
        assertTrue(offer.canCommit(false, true))
        val fallback = fast.modelPath(false)
        assertEquals(model, fallback)
        assertFalse(fallback.canRunAutomatically(true))
        assertFalse(RequestTrust(false).modelPath(true).automatic)
    }

    @Test fun hyphenatedHungarianAccusativesKeepExplicitBaseNames() {
        for ((phrase, name) in listOf("Bob-ot" to "Bob", "Marie-t" to "Marie", "XY-t" to "XY",
                "Zsófi-t" to "Zsófi", "Alex-et" to "Alex", "Ödön-öt" to "Ödön", "Pat-at" to "Pat")) {
            val command = FastCommandParser.parse("Hívd fel $phrase!")
            assertEquals(CommandLanguage.HU, command?.language)
            val query = command?.arguments?.get("query") as String
            assertEquals(TranscriptNormalizer.normalize(name), query)
            val score = ContactNames.score(query, listOf(name to 1.0), hungarian = true)
            assertTrue(phrase, ContactChoicePolicy.automatic(listOf(score), false, true))
            assertFalse(ContactChoicePolicy.automatic(listOf(score, score), false, true))
        }
        assertEquals("mary ann", FastCommandParser.parse("Call Mary-Ann")?.arguments?.get("query"))
        assertEquals("bob ott", FastCommandParser.parse("Hívd fel Bob-ott")?.arguments?.get("query"))
        assertEquals("bob ot", FastCommandParser.parse("Call Bob-ot")?.arguments?.get("query"))
    }

    @Test fun enginesNeedBothPackageAndUidNetworkDeniedAndInstalledOfflineVoices() {
        assertTrue(OfflineEnginePolicy.eligible(true, false, false))
        assertFalse(OfflineEnginePolicy.eligible(true, true, false))
        assertFalse(OfflineEnginePolicy.eligible(true, false, true))
        assertFalse(OfflineEnginePolicy.eligible(false, false, false))
        val preferred = OfflineEnginePolicy.PREFERRED
        val voices = listOf(
            OfflineVoice(preferred, "en", "en", false, true),
            OfflineVoice("offline.a", "hu", "hu", false, true),
            OfflineVoice("offline.b", "hu", "hu", false, true),
            OfflineVoice(preferred, "hu-network", "hu", true, true),
            OfflineVoice(preferred, "hu-missing", "hu", false, false))
        val eligible = setOf(preferred, "offline.a", "offline.b")
        assertEquals(preferred, OfflineEnginePolicy.choose("en", voices, eligible)?.engine)
        assertEquals("offline.a", OfflineEnginePolicy.choose("hu", voices, eligible)?.engine)
        assertEquals("offline.b", OfflineEnginePolicy.choose("hu", voices, setOf("offline.b"))?.engine)
        assertNull(OfflineEnginePolicy.choose("hu", voices, setOf(preferred)))
        assertNull(OfflineEnginePolicy.choose("hu", voices, emptySet()))
        assertEquals(preferred, OfflineEnginePolicy.choose("hu", voices +
            OfflineVoice(preferred, "hu-local", "hu", false, true), eligible)?.engine)
    }

    @Test fun ownHungarianVoiceWinsWithoutBypassingEligibilityOrEnglishPreference() {
        val own = OfflineEnginePolicy.HUNGARIAN
        val english = OfflineEnginePolicy.PREFERRED
        val voices = listOf(OfflineVoice(own, "anna", "hu", false, true),
            OfflineVoice(english, "en", "en", false, true), OfflineVoice(english, "hu", "hu", false, true),
            OfflineVoice("offline.a", "hu", "hu", false, true), OfflineVoice(own, "en", "en", false, true))
        val eligible = setOf(own, english, "offline.a")
        assertEquals(own, OfflineEnginePolicy.choose("hu", voices, eligible)?.engine)
        assertEquals(english, OfflineEnginePolicy.choose("en", voices, eligible)?.engine)
        assertEquals(english, OfflineEnginePolicy.choose("hu", voices, eligible - own)?.engine)
        assertNull(OfflineEnginePolicy.choose("hu", listOf(OfflineVoice(own, "anna", "hu", false, false)), eligible))
        assertNull(OfflineEnginePolicy.choose("hu", listOf(OfflineVoice(own, "anna", "hu", true, true)), eligible))
        assertFalse(OfflineEnginePolicy.eligible(true, false, true))
    }

    @Test fun messageLanguageUsesAnAvailableDetectedVoiceOrTheRequestLanguage() {
        assertEquals("hu", OfflineSpeechText.resolve("Az Ön üzenete itt van.", "en", setOf("en", "hu")))
        assertEquals("en", OfflineSpeechText.resolve("Az Ön üzenete itt van.", "en", setOf("en")))
        assertEquals("en", OfflineSpeechText.resolve("This is your message.", "hu", setOf("en", "hu")))
        assertEquals("hu", OfflineSpeechText.resolve("This is your message.", "hu", setOf("hu")))
        assertEquals("hu", OfflineSpeechText.resolve("Anna", "hu", setOf("en", "hu")))
        assertNull(OfflineSpeechText.resolve("Anna", "hu", setOf("en")))
        val text = "First sentence. Második mondat. " + "🙂".repeat(100)
        assertEquals(text, OfflineSpeechText.chunks(text, "hu", 40).joinToString(""))
    }

    @Test fun answersAreReadSentenceBySentenceInTheirOwnLanguage() {
        val both = setOf("en", "hu")
        assertNull(OfflineSpeechText.language("Calling Kovács Áron."))
        assertEquals("en", OfflineSpeechText.language("Message from Győző."))
        assertEquals("hu", OfflineSpeechText.language("Boldog Új Évet!"))
        assertEquals("hu", OfflineSpeechText.language("Kovács Áron"))
        assertEquals("hu", OfflineSpeechText.language("Időzítő beállítva."))
        for (sentence in listOf("Boldog Új Évet itthon!", "Kovács Áron weboldalt tervez.", "Hozza be Kovács Áront!",
                "Kovács Áron marketing szakos.", "Kovács Áron bowling bajnok.", "Nagy Ádám orvos.",
                "Nagy Ádám dolgozik.", "Anna Győrben dolgozik.")) {
            assertEquals(sentence, "hu", OfflineSpeechText.language(sentence))
            assertNull(sentence, OfflineSpeechText.parts(sentence, "en", setOf("en")))
        }
        assertEquals("hu", OfflineSpeechText.language("Az Ön címe át lett küldve."))
        for (sentence in listOf("Tomorrow, Kovács Áron arrives.", "Kovács Áron arrives tomorrow.",
                "Ádám will be late.")) {
            assertNull(sentence, OfflineSpeechText.language(sentence))
            assertEquals(sentence, listOf(SpeechPart(sentence, "en")),
                OfflineSpeechText.parts(sentence, "en", setOf("en")))
        }
        assertEquals(listOf(SpeechPart("Boldog Új Évet!", "hu")),
            OfflineSpeechText.parts("Boldog Új Évet!", "en", both))
        assertEquals(listOf(SpeechPart("The meeting is at noon. ", "en"),
            SpeechPart("Ez nem jó az Ön számára.", "hu")),
            OfflineSpeechText.parts("The meeting is at noon. Ez nem jó az Ön számára.", "en", both))
        assertNull(OfflineSpeechText.parts("Ez nem jó az Ön számára.", "en", setOf("en")))
        assertEquals(listOf(SpeechPart("Calling Kovács Áron.", "en")),
            OfflineSpeechText.parts("Calling Kovács Áron.", "en", both))
        assertEquals(listOf(SpeechPart("Rendben. Az időzítő most indul.", "hu")),
            OfflineSpeechText.parts("Rendben. Az időzítő most indul.", "en", both))
    }
}
