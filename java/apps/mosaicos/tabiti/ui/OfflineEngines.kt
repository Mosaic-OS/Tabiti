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

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.speech.tts.TextToSpeech

internal class OfflineEngines(private val context: Context) {
    fun packages(): List<String> = runCatching {
        context.packageManager.queryIntentServices(Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), 0)
            .mapNotNull { it.serviceInfo?.takeIf { service -> service.enabled }?.packageName }
            .distinct().filter { uid(it) != null }
            .sortedWith(compareBy<String> { when (it) {
                OfflineEnginePolicy.HUNGARIAN -> 0
                OfflineEnginePolicy.PREFERRED -> 1
                else -> 2
            } }.thenBy { it })
    }.getOrDefault(emptyList())

    fun uid(packageName: String): Int? = runCatching {
        val pm = context.packageManager
        val app = pm.getApplicationInfo(packageName, 0)
        val packageNetwork = pm.checkPermission(Manifest.permission.INTERNET, packageName)
        val uidNetwork = context.checkPermission(Manifest.permission.INTERNET, -1, app.uid)
        app.uid.takeIf { OfflineEnginePolicy.eligible(app.enabled,
            packageNetwork != PackageManager.PERMISSION_DENIED, uidNetwork != PackageManager.PERMISSION_DENIED) }
    }.getOrNull()

    fun label(packageName: String): String? = runCatching {
        context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(packageName, 0))
            .toString().take(120)
    }.getOrNull()
}
