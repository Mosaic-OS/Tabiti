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
package apps.mosaicos.tabiti.tts

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Process
import android.provider.Settings
import android.util.Log

internal class TtsNativeGuard(context: Context) {
    private val preferences = context.createDeviceProtectedStorageContext()
        .getSharedPreferences("tts_native_guard", Context.MODE_PRIVATE)
    private val boot = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
    @Volatile var blocked = preferences.getInt("failed_boot", -2) == boot
        private set

    init {
        if (preferences.getInt("pending_boot", -2) == boot) {
            val pid = preferences.getInt("pending_pid", -1)
            val armed = preferences.getLong("pending_at", Long.MAX_VALUE)
            val previous = runCatching {
                context.getSystemService(ActivityManager::class.java)
                    ?.getHistoricalProcessExitReasons(context.packageName, pid, 8)
                    ?.firstOrNull { it.pid == pid && it.processName == context.packageName + ":tts" &&
                        it.timestamp >= armed }
            }.getOrNull()
            blocked = blocked || TtsFailurePolicy.quarantine(true, previous != null,
                previous?.reason == ApplicationExitInfo.REASON_CRASH_NATIVE,
                if (previous?.reason == ApplicationExitInfo.REASON_SIGNALED) previous.status else 0)
        }
        val update = preferences.edit().remove("pending_boot").remove("pending_pid").remove("pending_at")
        if (blocked) update.putInt("failed_boot", boot)
        if (!update.commit()) blocked = true
        if (blocked) Log.w("TabitiTts", "Hungarian voice quarantined for boot $boot after a native fault")
    }

    fun begin(cleanup: Boolean = false) {
        check(cleanup || !blocked)
        // A native fault leaves this marker set so a rebound service cannot enter a crash loop during the same boot.
        if (!preferences.edit().putInt("pending_boot", boot).putInt("pending_pid", Process.myPid())
                .putLong("pending_at", System.currentTimeMillis()).commit()) {
            blocked = true
            error("TTS guard unavailable")
        }
    }

    fun finish(success: Boolean) {
        if (!success) blocked = true
        val update = preferences.edit().remove("pending_boot").remove("pending_pid").remove("pending_at")
        if (blocked) update.putInt("failed_boot", boot)
        if (!update.commit()) blocked = true
    }
}
