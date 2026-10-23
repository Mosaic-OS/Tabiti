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
package apps.mosaicos.tabiti.bubble

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Person
import android.app.PendingIntent
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.util.Log
import java.util.concurrent.Executors
import apps.mosaicos.tabiti.R
import apps.mosaicos.tabiti.ui.AssistantActivity

private const val TAG = "AssistantBubble"


object AssistantBubbleManager {

    private val worker = Executors.newSingleThreadExecutor()
    private const val CHANNEL_ID = "assistant"
    private const val SHORTCUT_ID = "assistant"
    private const val NOTIFICATION_ID = 1

    fun updateForSelection(context: Context, force: Boolean = false, completed: () -> Unit = {}) {
        val app = context.applicationContext
        worker.execute {
            try {
                if (isSelectedAssistant(app)) {
                    runCatching {
                        val posted = app.getSystemService(NotificationManager::class.java)
                            ?.activeNotifications?.any { it.id == NOTIFICATION_ID } == true
                        if (force || !posted) post(app)
                    }.onFailure { Log.w(TAG, "Could not post the assistant bubble") }
                } else hide(app)
            } finally { completed() }
        }
    }

    fun isSelectedAssistant(context: Context): Boolean {
        val roles = context.getSystemService(RoleManager::class.java) ?: return false
        return runCatching {
            roles.isRoleHeld(RoleManager.ROLE_ASSISTANT)
        }.onFailure {
            Log.w(TAG, "Could not read the assistant selection", it)
        }.getOrDefault(false)
    }

    fun hide(context: Context) {
        runCatching {
            context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        }.onFailure {
            Log.w(TAG, "Could not cancel the assistant bubble", it)
        }

        val shortcuts = context.getSystemService(ShortcutManager::class.java) ?: return
        runCatching {
            shortcuts.removeDynamicShortcuts(listOf(SHORTCUT_ID))
        }.onFailure {
            Log.w(TAG, "Could not remove the assistant dynamic shortcut", it)
        }
        runCatching {
            shortcuts.removeLongLivedShortcuts(listOf(SHORTCUT_ID))
        }.onFailure {
            Log.w(TAG, "Could not remove the assistant long-lived shortcut", it)
        }
    }

    private fun post(context: Context) {
        val notifications = context.getSystemService(NotificationManager::class.java) ?: return
        val shortcuts = context.getSystemService(ShortcutManager::class.java) ?: return

        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.app_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply { setAllowBubbles(true) }
        notifications.createNotificationChannel(channel)

        val open = Intent(context, AssistantActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        val icon = Icon.createWithResource(context, R.drawable.ic_tabiti)
        val person = Person.Builder()
            .setName(context.getString(R.string.app_name))
            .setIcon(icon)
            .setImportant(true)
            .build()

        shortcuts.pushDynamicShortcut(
            ShortcutInfo.Builder(context, SHORTCUT_ID)
                .setLongLived(true)
                .setShortLabel(context.getString(R.string.app_name))
                .setIcon(icon)
                .setIntent(Intent(open))
                .setPerson(person)
                .build()
        )

        val bubbleIntent = PendingIntent.getActivity(
            context, 0, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        )
        val bubble = Notification.BubbleMetadata.Builder(bubbleIntent, icon)
            .setDesiredHeight(640)
            .setSuppressNotification(true)
            .build()

        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tabiti_notification)
            .setStyle(
                Notification.MessagingStyle(person)
                    .addMessage(
                        context.getString(R.string.assistant_hint),
                        System.currentTimeMillis(),
                        person,
                    )
            )
            .setShortcutId(SHORTCUT_ID)
            .setBubbleMetadata(bubble)
            .setOngoing(true)
            .build()

        notifications.notify(NOTIFICATION_ID, notification)
        if (!isSelectedAssistant(context)) hide(context)
    }
}
