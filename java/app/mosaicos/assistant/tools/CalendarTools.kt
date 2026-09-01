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

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.CalendarContract
import app.mosaicos.assistant.permission.CalendarAccessActivity
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

private const val MAX_TITLE_CHARS = 120
private const val MAX_EVENTS = 8
private const val DEFAULT_DURATION_MINUTES = 60
private const val DEFAULT_DAYS_AHEAD = 14
private const val MAX_DAYS_AHEAD = 365

/**
 * Event ids handed to the model by [FindEventsTool].
 *
 * [OpenEventTool] will only act on an id that appeared in a real query result, so a made-up
 * number cannot be used to open an arbitrary event out of the calendar.
 * Not fully tested.
 */
class CalendarEventScope {
    private val offered = LinkedHashSet<Long>()

    fun offer(ids: Collection<Long>) {
        offered.clear()
        offered.addAll(ids)
    }

    fun isOffered(id: Long): Boolean = offered.contains(id)
}

private fun Context.hasCalendarAccess(): Boolean =
    checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

// Sends the user to the grant screen rather than silently returning nothing
private fun Context.calendarAccessFailure(): ToolResult = ToolResult(
    payload = JSONObject().put("error", "Calendar access has not been granted yet."),
    action = Intent(this, CalendarAccessActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    actionLabel = "Grant calendar access",
)

private fun parseStart(value: String): LocalDateTime? {
    val text = value.trim().replace(' ', 'T')
    return runCatching { LocalDateTime.parse(text) }.getOrNull()
        ?: runCatching {
            LocalDateTime.parse(text, DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm"))
        }.getOrNull()
}

/**
 * Proposes a new event.
 *
 * This hands back an insert intent rather than writing to the calendar, so the calendar app
 * opens pre-filled and the user saves it. That needs no calendar permission at all, and a
 * misheard time is visible before anything is stored.
 */
class CreateEventTool(private val context: Context) : Tool {

    override val name = "create_event"
    override val description =
        "Create a calendar event. Opens the calendar pre-filled for the user to save."
    override val parameters = schema(
        Triple("title", "string", ""),
        Triple("start", "string", "local start time as YYYY-MM-DDTHH:MM"),
        Triple("duration_minutes", "integer", "defaults to 60"),
        Triple("location", "string", ""),
        required = listOf("title", "start"),
    )

    override fun execute(arguments: JSONObject): ToolResult {
        val title = arguments.optString("title").trim().take(MAX_TITLE_CHARS)
        if (title.isEmpty()) {
            return ToolResult.failure("No event title was given.")
        }
        val start = parseStart(arguments.optString("start"))
            ?: return ToolResult.failure("The start time was not in YYYY-MM-DDTHH:MM form.")
        val minutes = arguments.optInt("duration_minutes", DEFAULT_DURATION_MINUTES)
            .coerceIn(1, MAX_DAYS_AHEAD * 24 * 60)

        val zone = ZoneId.systemDefault()
        val beginMillis = start.atZone(zone).toInstant().toEpochMilli()
        val endMillis = start.plusMinutes(minutes.toLong()).atZone(zone).toInstant().toEpochMilli()

        val intent = Intent(Intent.ACTION_INSERT)
            .setData(CalendarContract.Events.CONTENT_URI)
            .putExtra(CalendarContract.Events.TITLE, title)
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, beginMillis)
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endMillis)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val location = arguments.optString("location").trim().take(MAX_TITLE_CHARS)
        if (location.isNotEmpty()) {
            intent.putExtra(CalendarContract.Events.EVENT_LOCATION, location)
        }
        if (!context.canHandle(intent)) {
            return ToolResult.failure("No calendar app on this device can add events.")
        }

        val readable = start.format(DateTimeFormatter.ofPattern("EEE d MMM HH:mm", Locale.US))
        return ToolResult(
            payload = JSONObject().put("title", title).put("start", readable)
                .put("duration_minutes", minutes),
            action = intent,
            actionLabel = title,
        )
    }
}

// Lists upcoming events so the model can talk about them, or point [OpenEventTool] at one
class FindEventsTool(
    private val context: Context,
    private val scope: CalendarEventScope,
) : Tool {

    override val name = "find_events"
    override val description = "List upcoming calendar events, optionally matching a word."
    override val parameters = schema(
        Triple("query", "string", "optional word to match in the title"),
        Triple("days_ahead", "integer", "defaults to 14"),
    )

    override fun execute(arguments: JSONObject): ToolResult {
        if (!context.hasCalendarAccess()) {
            return context.calendarAccessFailure()
        }
        val days = arguments.optInt("days_ahead", DEFAULT_DAYS_AHEAD)
            .coerceIn(1, MAX_DAYS_AHEAD)
        val needle = arguments.optString("query").trim().lowercase(Locale.getDefault())

        val now = System.currentTimeMillis()
        val until = now + days * 24L * 60 * 60 * 1000
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
            .also { ContentUris.appendId(it, now) }
            .also { ContentUris.appendId(it, until) }
            .build()
        val projection = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.EVENT_LOCATION,
        )

        val found = JSONArray()
        val ids = mutableListOf<Long>()
        val stamp = DateTimeFormatter.ofPattern("EEE d MMM HH:mm", Locale.US)
        val zone = ZoneId.systemDefault()

        val failure = runCatching {
            context.contentResolver.query(
                uri, projection, null, null, "${CalendarContract.Instances.BEGIN} ASC"
            )?.use { cursor ->
                while (cursor.moveToNext() && found.length() < MAX_EVENTS) {
                    val title = cursor.getString(1).orEmpty()
                    if (needle.isNotEmpty() &&
                        !title.lowercase(Locale.getDefault()).contains(needle)
                    ) {
                        continue
                    }
                    val id = cursor.getLong(0)
                    val begins = java.time.Instant.ofEpochMilli(cursor.getLong(2))
                        .atZone(zone).format(stamp)
                    ids += id
                    found.put(
                        JSONObject()
                            .put("id", id)
                            .put("title", title)
                            .put("starts", begins)
                            .put("location", cursor.getString(3).orEmpty())
                    )
                }
            }
        }.exceptionOrNull()
        if (failure != null) {
            return ToolResult.failure("The calendar could not be read.")
        }

        scope.offer(ids)
        if (found.length() == 0) {
            return ToolResult.failure(
                if (needle.isEmpty()) "Nothing is scheduled in the next $days days."
                else "No event in the next $days days matches \"$needle\"."
            )
        }
        return ToolResult(JSONObject().put("events", found))
    }
}

/**
 * Opens one event in the calendar app.
 *
 * Editing and deleting happen there rather than here: this app holds no write permission,
 * so a misidentified event costs the user a glance rather than a lost appointment.
 */
class OpenEventTool(
    private val context: Context,
    private val scope: CalendarEventScope,
) : Tool {

    override val name = "open_event"
    override val description =
        "Open a calendar event found by find_events, so the user can change or delete it."
    override val parameters = schema(
        Triple("id", "integer", "an id returned by find_events"),
        required = listOf("id"),
    )

    override fun execute(arguments: JSONObject): ToolResult {
        val id = arguments.optLong("id", -1)
        if (id <= 0) {
            return ToolResult.failure("No event id was given.")
        }
        if (!scope.isOffered(id)) {
            return ToolResult.failure("That event id did not come from find_events; search first.")
        }
        val intent = Intent(Intent.ACTION_VIEW)
            .setData(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (!context.canHandle(intent)) {
            return ToolResult.failure("No calendar app on this device can open events.")
        }
        return ToolResult(
            payload = JSONObject().put("opened_event", id),
            action = intent,
            actionLabel = "Open event",
        )
    }
}
