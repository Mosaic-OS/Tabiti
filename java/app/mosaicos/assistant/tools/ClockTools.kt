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
package app.mosaicos.assistant.tools

import android.content.Context
import android.content.Intent
import android.provider.AlarmClock
import org.json.JSONObject
import java.time.LocalTime
import java.util.Locale
import kotlin.math.roundToInt

private const val MAX_TIMER_SECONDS = 24 * 60 * 60
private const val MAX_ALARM_MINUTES = 24 * 60

class SetTimerTool(private val context: Context) : Tool {

    override val name = "set_timer"
    override val description =
        "Start a countdown timer."
    override val parameters = schema(
        Triple("seconds", "integer", "whole seconds, max 86400"),
        Triple("label", "string", ""),
        required = listOf("seconds"),
    )

    override fun execute(arguments: JSONObject): ToolResult {
        val seconds = arguments.optDouble("seconds", 0.0).takeIf { it.isFinite() }
            ?.roundToInt()
            ?: return ToolResult.failure("The timer length was not a number.")
        if (seconds !in 1..MAX_TIMER_SECONDS) {
            return ToolResult.failure("Timer length must be between 1 second and 24 hours.")
        }
        val label = arguments.optString("label").trim().take(64)

        val intent = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (label.isNotEmpty()) {
            intent.putExtra(AlarmClock.EXTRA_MESSAGE, label)
        }
        if (!context.canHandle(intent)) {
            return ToolResult.failure("No clock app on this device can set a timer.")
        }

        return ToolResult(
            payload = JSONObject().put("timer_seconds", seconds).put("label", label),
            action = intent,
            actionLabel = formatDuration(seconds),
        )
    }

    private fun formatDuration(seconds: Int): String {
        val hours = seconds / 3600
        val minutes = (seconds % 3600) / 60
        val rest = seconds % 60
        return buildList {
            if (hours > 0) add("${hours}h")
            if (minutes > 0) add("${minutes}m")
            if (rest > 0 || isEmpty()) add("${rest}s")
        }.joinToString(" ")
    }
}

class SetAlarmTool(private val context: Context) : Tool {

    override val name = "set_alarm"
    override val description =
        "Set an alarm, either at a wall-clock time or a number of minutes from now."
    override val parameters = schema(
        Triple("hour", "integer", "0-23"),
        Triple("minute", "integer", "0-59"),
        Triple("minutes_from_now", "integer", "use this instead of hour and minute for a relative alarm"),
        Triple("label", "string", ""),
    )

    override fun execute(arguments: JSONObject): ToolResult {
        val relative = arguments.optInt("minutes_from_now", 0)
        val hour: Int
        val minute: Int
        if (relative > 0) {
            if (relative > MAX_ALARM_MINUTES) {
                return ToolResult.failure("Alarms can only be set up to 24 hours ahead.")
            }
            val at = LocalTime.now().plusMinutes(relative.toLong())
            hour = at.hour
            minute = at.minute
        } else {
            hour = arguments.optInt("hour", -1)
            minute = arguments.optInt("minute", -1)
        }
        if (hour !in 0..23 || minute !in 0..59) {
            return ToolResult.failure("The alarm time is outside a 24 hour clock.")
        }
        val label = arguments.optString("label").trim().take(64)

        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, minute)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (label.isNotEmpty()) {
            intent.putExtra(AlarmClock.EXTRA_MESSAGE, label)
        }
        if (!context.canHandle(intent)) {
            return ToolResult.failure("No clock app on this device can set an alarm.")
        }

        val formatted = String.format(Locale.US, "%02d:%02d", hour, minute)
        return ToolResult(
            payload = JSONObject().put("alarm_time", formatted).put("label", label),
            action = intent,
            actionLabel = formatted,
        )
    }
}
