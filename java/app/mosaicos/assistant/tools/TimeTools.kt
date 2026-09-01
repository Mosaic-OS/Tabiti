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

import org.json.JSONObject
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/**
 * Answers time and date questions from the platform clock and the tzdata already on the
 * device, so the model never has to recall a timezone offset it would get wrong
 */
class TimeTool(private val locale: Locale = Locale.getDefault()) : Tool {

    override val name = "get_time"
    override val description =
        "Current time and date, here or in any city or country."
    override val parameters = schema(
        Triple("location", "string", "Optional city, country or timezone"),
    )

    override fun execute(arguments: JSONObject): ToolResult {
        val requested = arguments.optString("location").trim()
        val zone = when {
            requested.isEmpty() -> ZoneId.systemDefault()
            else -> resolveZone(requested)
                ?: return ToolResult.failure("Unknown place or timezone: \"$requested\".")
        }

        val now = ZonedDateTime.now(zone)
        return ToolResult.of(
            "time" to now.format(DateTimeFormatter.ofPattern("HH:mm", locale)),
            "date" to now.format(DateTimeFormatter.ofPattern("yyyy-MM-dd", locale)),
            "weekday" to now.dayOfWeek.getDisplayName(TextStyle.FULL, locale),
            "timezone" to zone.id,
            "utc_offset" to now.offset.id,
        )
    }

    private fun resolveZone(query: String): ZoneId? {
        val needle = query.lowercase(locale).replace(' ', '_').trim()

        ALIASES[needle]?.let { return runCatching { ZoneId.of(it) }.getOrNull() }
        runCatching { ZoneId.of(query) }.getOrNull()?.let { return it }

        val available = ZoneId.getAvailableZoneIds()
        val exact = available.firstOrNull { it.substringAfterLast('/').lowercase(locale) == needle }
        if (exact != null) return ZoneId.of(exact)

        val partial = available.firstOrNull {
            it.substringAfterLast('/').lowercase(locale).startsWith(needle)
        }
        return partial?.let { ZoneId.of(it) }
    }

    private companion object {
        val ALIASES = mapOf(
            "uk" to "Europe/London",
            "england" to "Europe/London",
            "britain" to "Europe/London",
            "united_kingdom" to "Europe/London",
            "usa" to "America/New_York",
            "us" to "America/New_York",
            "united_states" to "America/New_York",
            "america" to "America/New_York",
            "hungary" to "Europe/Budapest",
            "magyarorszag" to "Europe/Budapest",
            "germany" to "Europe/Berlin",
            "france" to "Europe/Paris",
            "spain" to "Europe/Madrid",
            "italy" to "Europe/Rome",
            "netherlands" to "Europe/Amsterdam",
            "poland" to "Europe/Warsaw",
            "austria" to "Europe/Vienna",
            "switzerland" to "Europe/Zurich",
            "sweden" to "Europe/Stockholm",
            "norway" to "Europe/Oslo",
            "russia" to "Europe/Moscow",
            "china" to "Asia/Shanghai",
            "japan" to "Asia/Tokyo",
            "india" to "Asia/Kolkata",
            "south_korea" to "Asia/Seoul",
            "korea" to "Asia/Seoul",
            "australia" to "Australia/Sydney",
            "brazil" to "America/Sao_Paulo",
            "canada" to "America/Toronto",
            "mexico" to "America/Mexico_City",
            "turkey" to "Europe/Istanbul",
            "egypt" to "Africa/Cairo",
            "south_africa" to "Africa/Johannesburg",
            "new_zealand" to "Pacific/Auckland",
        )
    }
}
