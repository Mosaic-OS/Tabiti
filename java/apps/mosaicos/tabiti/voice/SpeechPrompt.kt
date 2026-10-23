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

import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.provider.ContactsContract.Contacts
import apps.mosaicos.tabiti.tools.contactAccessAllowed

internal object SpeechPrompt {
    private val cache = PromptCache()
    private var observing = false
    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) { cache.invalidate() }
    }
    private val permissions = PackageManager.OnPermissionsChangedListener { uid ->
        if (uid == Process.myUid()) cache.invalidate()
    }

    @Synchronized fun build(context: Context, language: String): String {
        if (!observing) {
            observing = runCatching {
                context.applicationContext.contentResolver.registerContentObserver(Contacts.CONTENT_URI, true, observer)
                context.packageManager.addOnPermissionsChangeListener(permissions)
            }.onFailure {
                runCatching { context.contentResolver.unregisterContentObserver(observer) }
                runCatching { context.packageManager.removeOnPermissionsChangeListener(permissions) }
            }.isSuccess
        }
        val allowed = context.contactAccessAllowed(false)
        if (!observing) return SpeechPromptText.build(language)
        return cache.get(language, allowed) {
            if (allowed) read(context, language) else SpeechPromptText.build(language)
        }
    }

    private fun read(context: Context, language: String): String {
        return runCatching {
            context.contentResolver.query(Contacts.CONTENT_URI, arrayOf(Contacts.DISPLAY_NAME_PRIMARY),
                "${Contacts.HAS_PHONE_NUMBER} = ?", arrayOf("1"),
                "${Contacts.STARRED} DESC, ${Contacts.SORT_KEY_PRIMARY} ASC")?.use { cursor ->
                val names = sequence {
                    var count = 0
                    while (count++ < 128 && cursor.moveToNext()) yield(cursor.getString(0).orEmpty())
                }
                SpeechPromptText.build(language, names)
            }
        }.getOrNull() ?: SpeechPromptText.build(language)
    }
}
