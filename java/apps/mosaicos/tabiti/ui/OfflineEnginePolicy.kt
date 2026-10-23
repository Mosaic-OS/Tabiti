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
package apps.mosaicos.tabiti.ui

internal data class OfflineVoice(
    val engine: String, val name: String, val language: String, val network: Boolean, val installed: Boolean,
)

internal object OfflineEnginePolicy {
    const val PREFERRED = "app.grapheneos.speechservices"
    const val HUNGARIAN = "apps.mosaicos.tabiti"

    private fun priority(engine: String, language: String): Int = when (language) {
        "hu" -> if (engine == HUNGARIAN) 0 else 1
        "en" -> if (engine == PREFERRED) 0 else 1
        else -> 1
    }

    fun newBindings(packages: List<String>, bound: Set<String>): List<String> = packages.filter { it !in bound }

    fun needsPrepare(prepared: Boolean, invalidated: Boolean, modelFresh: Boolean): Boolean =
        !prepared || invalidated || !modelFresh

    fun waitForHungarian(modelReady: Boolean, voiceReady: Boolean, expired: Boolean): Boolean =
        modelReady && !voiceReady && !expired

    fun eligible(enabled: Boolean, packageHasInternet: Boolean, uidHasInternet: Boolean): Boolean =
        enabled && !packageHasInternet && !uidHasInternet

    fun choose(language: String, voices: List<OfflineVoice>, eligibleEngines: Set<String>): OfflineVoice? =
        voices.filter { it.engine in eligibleEngines && it.language == language && !it.network && it.installed }
            .minWithOrNull(compareBy<OfflineVoice> { priority(it.engine, language) }
                .thenBy { it.engine }.thenBy { it.name })
}
