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

import apps.mosaicos.tabiti.voice.SpeechPromptText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechCommandsTest {
    @Test fun punctuationWhitespaceAndCanonicalAccentsNormalize() {
        assertEquals("hívd fel annát", TranscriptNormalizer.normalize("  HÍVD\tfel, „Anna\u0301t”!  "))
        assertEquals("anna mária", TranscriptNormalizer.normalize("Anna—Mária;.:!?\""))
        assertEquals("call anna", TranscriptNormalizer.normalize("CALL: 'Anna'"))
        assertEquals("árvíztűrő tükörfúrógép", TranscriptNormalizer.normalize("ÁRVÍZTŰRŐ TÜKÖRFÚRÓGÉP"))
    }

    @Test fun hungarianVerbVariantsKeepTheNameForContactValidation() {
        val verbs = listOf("Hívd fel", "Hívj", "Hívj fel", "Hívjad", "Hívjad fel", "Hív fel", "Hív felre", "Hívja fel")
        for (verb in verbs) {
            val command = FastCommandParser.parse("$verb, Annát!")
            assertEquals(verb, CommandFamily.CALL, command?.family)
            assertEquals(verb, "annát", command?.arguments?.get("query"))
        }
        assertEquals("anna", FastCommandParser.parse("Call, \"Anna\"!")?.arguments?.get("query"))
        assertEquals("anna mária", FastCommandParser.parse("Call Anna-Mária")?.arguments?.get("query"))
    }

    @Test fun clearNavigationRequestsSkipTheModelWithTheSpokenDestination() {
        val expected = mapOf(
            "Navigate to the airport." to "the airport",
            "navigate me to Budapest Keleti Pályaudvar" to "budapest keleti pályaudvar",
            "Navigate me to Budapest, Calatipaia, Udvar." to "budapest, calatipaia, udvar",
            "Take me to 12 Main Street please" to "12 main street",
            "Drive me to Central Station" to "central station",
            "Take me home" to "home",
            "Take me to the transit center." to "the transit center",
            "Drive me to the driving school." to "the driving school",
            "Navigate to Madison, WI." to "madison, wi",
            "Navigate to Saltburn-by-the-Sea." to "saltburn-by-the-sea",
            "Take me to the nearest Wi-Fi cafe." to "the nearest wi-fi cafe",
            "Navigate to Battery Park" to "battery park",
            "Navigate to On the Bus Cafe." to "on the bus cafe",
            "Navigate to Mobile." to "mobile",
            "Navigate to home" to "home",
        )
        for ((phrase, destination) in expected) {
            val command = FastCommandParser.parse(phrase)
            assertEquals(phrase, CommandFamily.NAVIGATE, command?.family)
            assertEquals(phrase, destination, command?.arguments?.get("destination"))
        }
        for (phrase in listOf("Navigate to wifi settings", "Navigate to Marks and Spencer",
                "Navigate to the airport then call Anna", "Navigate to McDonald's", "Take me to",
                "Navigate to Budapest using Waze.", "Navigate to the home screen.", "Get directions to bake a cake.",
                "Get directions to Central Station", "Navigate to the Maps app", "Navigate to Wi-Fi.",
                "Take me to Bluetooth.", "Navigate to notifications.", "Navigate to Budapest on foot.",
                "Drive me to the airport avoiding tolls", "Navigate to Display.", "Navigate to Privacy.",
                "Navigate to Budapest on a bike.", "Navigate to Budapest on the bus.",
                "Navigate to Budapest, walking.", "Navigate to Budapest by public transportation.",
                "Take me to the airport in my car.", "Navigate to the assistant.", "Navigate to Printing.",
                "Navigate to Cast.", "Navigate to the SIM.", "Navigate to text to speech.",
                "Take me to Do Not Disturb.")) {
            assertNull(phrase, FastCommandParser.parse(phrase))
        }
    }

    @Test fun realNamesAreRequiredAndUncertainMatchesCannotSkipThePicker() {
        for (phrase in listOf("Hívd fel Annát", "Hívd fel, Annát!", "Hív felre Annát")) {
            val query = FastCommandParser.parse(phrase)?.arguments?.get("query") as String
            val score = ContactNames.score(query, listOf("Anna" to 1.0))
            assertTrue(ContactChoicePolicy.automatic(listOf(score), false, true))
            assertEquals(0.0, ContactNames.score(query, emptyList()), 0.0)
            assertTrue(ContactNames.score(query, listOf("Annamária" to 1.0)) < 0.95)
        }
        assertFalse(ContactChoicePolicy.automatic(listOf(0.89), false, true))
        assertFalse(ContactChoicePolicy.automatic(listOf(0.98), true, true))
        assertFalse(ContactChoicePolicy.automatic(emptyList(), false, true))
    }

    @Test fun aSimilarContactKeepsThePickerEvenWithOneCallableNumberEach() {
        val query = "Annát"
        val scores = listOf("Anna", "Kovács Anna").map {
            ContactNames.score(query, listOf(it to 1.0))
        }.sortedDescending()
        assertFalse(ContactChoicePolicy.automatic(scores, false, true))
        val accents = listOf("Kovács Anna", "Kovacs Anna").map {
            ContactNames.score("Kovács Annát", listOf(it to 1.0))
        }.sortedDescending()
        assertFalse(ContactChoicePolicy.automatic(accents, false, true))
    }

    @Test fun hungarianBareAccusativesReachTheirContactOnlyFromHungarianCalls() {
        val names = listOf("Pétert" to "Péter", "Gábort" to "Gábor", "Istvánt" to "István", "Jánost" to "János",
            "Lászlót" to "László", "Katit" to "Kati", "Gergelyt" to "Gergely", "Balázst" to "Balázs")
        for ((spoken, contact) in names) {
            val command = FastCommandParser.parse("Hívd fel, $spoken!")
            assertEquals(spoken, CommandLanguage.HU, command?.language)
            val query = command?.arguments?.get("query") as String
            assertTrue(spoken, ContactChoicePolicy.automatic(
                listOf(ContactNames.score(query, listOf(contact to 1.0), hungarian = true)), false, true))
            assertTrue(spoken, ContactNames.score(query, listOf(contact to 1.0)) < 0.95)
        }
        assertEquals(0.96, ContactNames.score("Pétert", listOf("Kovács Péter" to 1.0), hungarian = true), 0.0001)
        assertEquals(0.98, ContactNames.score("Albert", listOf("Alber" to 1.0), hungarian = true), 0.0001)
        val both = listOf("Péter", "Pétert").map {
            ContactNames.score("Pétert", listOf(it to 1.0), hungarian = true)
        }.sortedDescending()
        assertFalse(ContactChoicePolicy.automatic(both, false, true))
        assertEquals(CommandLanguage.EN, FastCommandParser.parse("Call Albert")?.language)
    }

    @Test fun oneNumberOrOneDefaultCanProceedButConflictingNumbersCannot() {
        assertEquals(0, ContactChoicePolicy.numberIndex(listOf(1), listOf(false), null))
        assertNull(ContactChoicePolicy.numberIndex(listOf(1, 2), listOf(false, false), null))
        assertEquals(1, ContactChoicePolicy.numberIndex(listOf(1, 2), listOf(false, true), null))
        assertNull(ContactChoicePolicy.numberIndex(listOf(1, 2), listOf(true, true), null))
        assertEquals(0, ContactChoicePolicy.numberIndex(listOf(1, 2), listOf(false, true), 1))
        assertNull(ContactChoicePolicy.numberIndex(listOf(1, 1), listOf(false, true), 1))
        assertFalse(ContactChoicePolicy.automatic(listOf(1.0), false, false))
        assertTrue(ContactChoicePolicy.automatic(listOf(1.0), false, true))
    }

    @Test fun negationsQuotedCommandsCompoundsAndNumbersStayOutOfTheFastCallPath() {
        for (phrase in listOf("Ne hívd fel, Annát!", "Hív felre Annát majd Bélát",
                "Don't call Anna", "\"Call Anna\"", "Call Anna; turn Wi-Fi off", "Call 112",
                "Hív fel 112", "Hív felre +36123456789", "Hívd fel Annát holnap")) {
            assertNull(phrase, FastCommandParser.parse(phrase))
        }
    }

    @Test fun promptsUseOnlyCleanDeduplicatedNamesWithinTheirBounds() {
        val hu = SpeechPromptText.build("hu", sequenceOf("Anna", "ANNA", "Kovács, Béla!", "<|hu|>", ""))
        assertTrue(hu.startsWith("call open "))
        assertEquals(1, Regex("Anna").findAll(hu).count())
        assertFalse(Regex("\\p{P}").containsMatchIn(hu))
        assertTrue(hu.contains("Kovács Béla"))
        assertEquals(SpeechPromptText.build("en"), SpeechPromptText.build("en", emptySequence()))
        val names = (0..80).map { "Név" + ('A'.code + it).toChar() }
        val result = SpeechPromptText.build("hu", names.asSequence())
        assertTrue(result.toByteArray(Charsets.UTF_8).size <= SpeechPromptText.MAX_BYTES)
        assertTrue(Regex("Név").findAll(result).count() <= SpeechPromptText.MAX_NAMES)
        val long = SpeechPromptText.build("hu", (0..50).asSequence().map { "Ő".repeat(110) + it })
        assertTrue(long.toByteArray(Charsets.UTF_8).size <= SpeechPromptText.MAX_BYTES)
    }
}
