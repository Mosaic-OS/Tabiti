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
package app.mosaicos.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechModelSelectionTest {
    @Test fun hungarianSpeechIdsAreRetiredAndCannotBeSelected() {
        for (id in listOf("speech-hu", "speech-hu-small")) {
            assertTrue(id in SpeechModels.retiredIds)
            assertNull(SpeechModels.language(id))
            assertNull(SpeechModels.choose("en", id, setOf(id)))
            assertNull(SpeechModels.choose("hu", id, setOf(id)))
        }
        assertTrue(SpeechModels.ids("hu").isEmpty())
    }

    @Test fun choicesStayWithinTheRequestedLanguage() {
        val ready = setOf("speech-en", "speech-en-small", "speech-hu", "speech-hu-small")
        assertEquals("speech-en-small", SpeechModels.choose("en", "speech-en-small", ready))
        assertNull(SpeechModels.choose("hu", "speech-hu", ready))
        assertEquals("speech-en", SpeechModels.choose("en", "speech-hu-small", ready))
        assertNull(SpeechModels.choose("hu", "speech-en-small", ready))
        assertNull(SpeechModels.choose("de", null, ready))
    }

    @Test fun retiredModelsNeverSatisfyEitherLanguage() {
        val ready = setOf("speech-en", "speech-base", "speech-small")
        assertNull(SpeechModels.choose("hu", "speech-base", ready))
        assertNull(SpeechModels.choose("hu", null, ready))
        assertEquals("speech-en", SpeechModels.choose("en", "speech-base", ready))
        assertNull(SpeechModels.choose("hu", "speech-base", ready + "speech-hu-small"))
        assertNull(SpeechModels.choose("en", "speech-base", setOf("speech-base")))
        assertNull(SpeechModels.choose("hu", "speech-small", setOf("speech-small")))
    }

    @Test fun missingAndCorruptPreferencesUseReadyCompatibleModelsOnly() {
        assertEquals("speech-en", SpeechModels.choose("en", "speech-en-small", setOf("speech-en")))
        assertNull(SpeechModels.choose("hu", "speech-hu-small", setOf("speech-hu")))
        assertNull(SpeechModels.choose("hu", null, setOf("speech-en")))
        assertNull(SpeechModels.choose("hu", "speech-hu-small", emptySet()))
    }
}
