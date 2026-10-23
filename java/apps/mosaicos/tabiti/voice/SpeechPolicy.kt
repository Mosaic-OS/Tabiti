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

internal object SpeechPolicy {
    const val MAX_SAMPLES = 192_000
    const val WAIT_SECONDS = 90L
}

internal class PromptCache {
    private val values = mutableMapOf<String, String>()
    private var allowed: Boolean? = null

    @Synchronized fun invalidate() { values.clear() }

    @Synchronized fun get(language: String, permission: Boolean, build: () -> String): String {
        if (allowed != permission) {
            values.clear()
            allowed = permission
        }
        return values.getOrPut(language, build)
    }
}
