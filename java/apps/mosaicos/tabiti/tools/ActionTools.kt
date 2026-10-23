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

import android.content.Context
import android.content.Intent
import android.net.Uri
import org.json.JSONObject
import java.util.Locale

private const val MAX_DESTINATION_CHARS = 200

// Starts turn-by-turn navigation
class NavigateTool(private val context: Context) : Tool {

    override val name = "navigate"
    override val description =
        "Start navigation to a place. The installed maps app is picked automatically."
    override val parameters = schema(
        Triple("destination", "string", "address or place name"),
        Triple("app", "string", "optional, for example waze"),
        required = listOf("destination"),
    )

    override fun execute(arguments: JSONObject): ToolResult {
        val destination = arguments.optString("destination").trim().take(MAX_DESTINATION_CHARS)
        if (destination.isEmpty()) {
            return ToolResult.failure("No destination was given.")
        }
        val encoded = Uri.encode(destination)
        val preferred = arguments.optString("app").trim().lowercase(Locale.US)

        fun of(uri: String) =
            Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        val waze = of("waze://?q=$encoded&navigate=yes")
        val googleNav = of("google.navigation:q=$encoded")
        val geo = of("geo:0,0?q=$encoded")

        // Waze also registers for Google's scheme but drops the destination from it, so
        // whenever Waze is the app that would answer, it is spoken to in its own scheme.
        val googleNavResolver = context.packageManager
            .resolveActivity(googleNav, 0)?.activityInfo?.packageName
        val intent = when {
            preferred.contains("waze") && context.canHandle(waze) -> waze
            (preferred.contains("maps") || preferred.contains("google")) &&
                googleNavResolver != null -> googleNav
            googleNavResolver == "com.waze" && context.canHandle(waze) -> waze
            googleNavResolver != null -> googleNav
            context.canHandle(waze) -> waze
            context.canHandle(geo) -> geo
            else -> return ToolResult.failure("No maps app on this device can navigate there.")
        }

        return ToolResult(
            payload = JSONObject().put("destination", destination),
            action = intent,
            actionLabel = destination,
        )
    }
}


// Opens a system settings screen
class OpenSettingsTool(private val context: Context) : Tool {

    override val name = "open_settings"
    override val description =
        "Open any phone settings screen by keyword, e.g. wifi nfc display battery developer."
    override val parameters = schema(
        Triple("section", "string", "keyword for the screen"),
        required = listOf("section"),
    )

    override fun execute(arguments: JSONObject): ToolResult {
        val section = arguments.optString("section").trim().lowercase(Locale.US)
        val action = SECTIONS[section]
            ?: return ToolResult.failure(
                "There is no \"$section\" settings screen. Known ones: ${SECTIONS.keys.joinToString(", ")}."
            )
        val actions = if (action == DEFAULT_ASSISTANT_SETTINGS_ACTION) {
            listOf(action, MANAGE_DEFAULT_APPS_SETTINGS_ACTION)
        } else {
            listOf(action)
        }
        val intent = actions.asSequence()
            .map { Intent(it).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            .firstOrNull { context.canHandle(it) }
            ?: return ToolResult.failure("This device has no $section settings screen.")
        return ToolResult(
            payload = JSONObject().put("section", section),
            action = intent,
            actionLabel = if (action == DEFAULT_ASSISTANT_SETTINGS_ACTION) {
                "Default assistant"
            } else {
                section.replaceFirstChar { it.uppercase(Locale.getDefault()) }
            },
        )
    }

    private companion object {
        val SECTIONS = SettingsSections.ACTIONS
        const val DEFAULT_ASSISTANT_SETTINGS_ACTION = SettingsSections.DEFAULT_ASSISTANT_SETTINGS_ACTION
        const val MANAGE_DEFAULT_APPS_SETTINGS_ACTION = SettingsSections.MANAGE_DEFAULT_APPS_SETTINGS_ACTION
    }
}
