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

// Settings screens by keyword, shared so the navigation fast path never treats one as a place.
internal object SettingsSections {
    const val DEFAULT_ASSISTANT_SETTINGS_ACTION = "android.settings.VOICE_INPUT_SETTINGS"
    const val MANAGE_DEFAULT_APPS_SETTINGS_ACTION = "android.settings.MANAGE_DEFAULT_APPS_SETTINGS"

    /**
     * Literal action strings on purpose: several screens have no public constant, and
     * the canHandle guard already refuses anything a given build does not resolve.
     */
    val ACTIONS: Map<String, String> = buildMap {
        fun screen(action: String, vararg keys: String) = keys.forEach { put(it, action) }
        screen("android.settings.SETTINGS", "settings", "main")
        screen("android.settings.WIFI_SETTINGS", "wifi", "wi-fi", "wlan")
        screen("android.settings.BLUETOOTH_SETTINGS", "bluetooth")
        screen("android.settings.NFC_SETTINGS", "nfc")
        screen("android.settings.AIRPLANE_MODE_SETTINGS", "airplane", "flight")
        screen("android.settings.WIRELESS_SETTINGS", "network", "internet", "mobile", "cellular", "sim")
        screen("android.settings.DATA_USAGE_SETTINGS", "data", "data_usage")
        screen("android.settings.TETHER_SETTINGS", "hotspot", "tethering", "tether")
        screen("android.settings.VPN_SETTINGS", "vpn")
        screen("android.settings.DISPLAY_SETTINGS", "display", "screen", "brightness")
        screen("android.settings.NIGHT_DISPLAY_SETTINGS", "night_light", "nightlight")
        screen("android.settings.DARK_THEME_SETTINGS", "dark", "dark_mode", "theme")
        screen("android.settings.SOUND_SETTINGS", "sound", "volume", "audio", "ringtone")
        screen("android.settings.ZEN_MODE_SETTINGS", "dnd", "do_not_disturb", "zen")
        screen("android.settings.NOTIFICATION_SETTINGS", "notifications", "notification")
        screen("android.settings.APPLICATION_SETTINGS", "apps", "applications")
        screen(MANAGE_DEFAULT_APPS_SETTINGS_ACTION, "default_apps", "defaults")
        screen("android.settings.INTERNAL_STORAGE_SETTINGS", "storage", "memory")
        screen("android.settings.BATTERY_SAVER_SETTINGS", "battery_saver", "saver")
        screen("android.intent.action.POWER_USAGE_SUMMARY", "battery", "power")
        screen("android.settings.LOCATION_SOURCE_SETTINGS", "location", "gps")
        screen("android.settings.SECURITY_SETTINGS", "security", "lock", "screen_lock")
        screen("android.settings.PRIVACY_SETTINGS", "privacy", "permissions")
        screen("android.settings.BIOMETRIC_ENROLL", "fingerprint", "biometric", "face")
        screen("android.settings.SYNC_SETTINGS", "accounts", "account", "sync")
        screen("android.settings.USER_SETTINGS", "users", "user", "profiles")
        screen("android.settings.LOCALE_SETTINGS", "language", "languages", "locale")
        screen("android.settings.INPUT_METHOD_SETTINGS", "keyboard", "input", "ime")
        screen("android.settings.DATE_SETTINGS", "date", "time", "clock", "timezone")
        screen("android.settings.ACCESSIBILITY_SETTINGS", "accessibility")
        screen("android.settings.APPLICATION_DEVELOPMENT_SETTINGS", "developer", "development", "dev")
        screen("android.settings.DEVICE_INFO_SETTINGS", "about", "device_info", "phone_info")
        screen("android.settings.CAST_SETTINGS", "cast", "screen_cast")
        screen("android.settings.ACTION_PRINT_SETTINGS", "print", "printing")
        screen("android.settings.HOME_SETTINGS", "home", "launcher")
        screen(
            DEFAULT_ASSISTANT_SETTINGS_ACTION,
            "assistant", "assistant_settings", "assistant settings",
            "ai_assistant", "ai assistant", "ai-assistant", "ai_assistant_settings", "ai",
            "tabiti", "tabiti_assistant", "tabiti assistant",
            "on_device_assistant", "on-device assistant",
            "digital_assistant", "digital assistant",
        )
    }
}
