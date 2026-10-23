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
import android.content.res.Configuration
import apps.mosaicos.tabiti.R
import apps.mosaicos.tabiti.engine.TabitiPerf
import org.json.JSONObject
import java.util.Locale

internal data class FastReply(val text: String, val result: ToolResult)

internal class FastCommandRunner(private val context: Context) {
    fun run(command: FastCommand): FastReply? {
        val ticket = ToolRequests.ticket()
        val language = if (ticket?.source == "voice") "en" else RequestLanguage.system(context)
        return ToolRequests.fastPath(language) { runTrusted(command, language) }
    }

    private fun runTrusted(command: FastCommand, language: String): FastReply? {
        val locale = Locale.forLanguageTag(language)
        val localized = context.createConfigurationContext(Configuration(context.resources.configuration).apply {
            setLocale(locale)
        })
        val arguments = JSONObject(command.arguments)
        var matched = true
        val result = try {
            when (command.family) {
                CommandFamily.TIME -> execute(TimeTool(locale), arguments)
                CommandFamily.CALC -> execute(CalculateTool(), arguments)
                CommandFamily.CONVERT -> execute(ConvertUnitsTool(), arguments)
                else -> {
                    val ticket = ToolRequests.ticket() ?: return null
                    if (!ToolRequests.valid(ticket)) return null
                    ToolRequests.invoke(true) {
                        effect(command, localized, arguments) ?: ToolRequests.unavailable().also { matched = false }
                    }
                }
            }
        } catch (_: Exception) {
            ToolRequests.unavailable()
        }
        if (!matched) return null
        return FastReply(render(localized, command, result), result)
    }

    private fun effect(command: FastCommand, localized: Context, arguments: JSONObject): ToolResult? =
        when (command.family) {
            CommandFamily.TIMER -> execute(SetTimerTool(localized), arguments)
            CommandFamily.ALARM -> execute(SetAlarmTool(localized), arguments)
            CommandFamily.TOGGLE -> execute(SetFeatureTool(localized), arguments)
            CommandFamily.MEDIA -> execute(MediaTool(localized), arguments)
            CommandFamily.CALL -> call(localized, arguments, command.language == CommandLanguage.HU)
            CommandFamily.APP -> openApp(command, localized, arguments)
            CommandFamily.NAVIGATE -> execute(NavigateTool(localized), arguments)
            else -> null
        }

    private fun openApp(command: FastCommand, localized: Context, arguments: JSONObject): ToolResult? {
        val tool = OpenAppTool(AppCatalog.get(context))
        val opened = FastCommandParser.appNames(arguments.getString("name"), command.language)
            .firstNotNullOfOrNull { tool.executeExact(it, localized) } ?: return null
        TabitiPerf.current?.let { it.toolCalls++ }
        return ToolRequests.wrap(opened, true)
    }

    private fun execute(tool: Tool, arguments: JSONObject): ToolResult {
        if (!tool.validate(arguments)) return ToolRequests.unavailable()
        if (tool.name == "set_feature") ToolRequests.markEffectAttempted()
        TabitiPerf.current?.let { it.toolCalls++ }
        return ToolRequests.wrap(tool.execute(arguments), true)
    }

    private fun call(context: Context, arguments: JSONObject, hungarian: Boolean): ToolResult? {
        val scope = ContactScope(context)
        val found = execute(FindContactsTool(context, scope, exactNames = true, hungarian = hungarian), arguments)
        if (found.action != null || found.payload.has("error")) return found
        val contacts = found.payload.optJSONArray("contacts") ?: return ToolRequests.unavailable()
        // "Call it a day" names no contact, so the model answers it instead.
        if (contacts.length() == 0) return null
        val choices = (0 until contacts.length()).map { contacts.getJSONObject(it) }
        val recipient = choices.firstOrNull { !it.optBoolean("choice_required", true) } ?: choices.first()
        return execute(CallContactTool(context, scope),
            JSONObject().put("recipient_id", recipient.getString("recipient_id")))
    }

    private fun render(context: Context, command: FastCommand, result: ToolResult): String {
        if (result.state == ToolState.PERMISSION_REQUIRED) return result.payload.optString("error")
        if (result.action != null || result.quiet) return ""
        val unavailable = context.getString(R.string.fast_command_unavailable)
        if (result.payload.has("error")) {
            return if (command.family == CommandFamily.CALL) {
                result.payload.optString("error").ifBlank { unavailable }
            } else unavailable
        }
        fun number(key: String): String? = result.payload.optString(key)
            .takeIf { it.toDoubleOrNull()?.isFinite() == true }
            ?.let { if (command.language == CommandLanguage.HU) it.replace('.', ',') else it }
        return when (command.family) {
            CommandFamily.TIME -> {
                val time = result.payload.optString("time")
                if (!Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9]").matches(time)) unavailable
                else context.getString(R.string.fast_time_result, time)
            }
            CommandFamily.CALC -> number("result")?.let { context.getString(R.string.fast_calculation_result, it) }
                ?: unavailable
            CommandFamily.CONVERT -> {
                val value = number("value")
                val converted = number("result")
                val from = result.payload.optString("from")
                val to = result.payload.optString("to")
                if (value == null || converted == null ||
                    from != command.arguments["from"] || to != command.arguments["to"]) unavailable
                else context.getString(R.string.fast_conversion_result, value, from, converted, to)
            }
            else -> unavailable
        }
    }
}
