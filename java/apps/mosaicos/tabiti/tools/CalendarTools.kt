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

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.CalendarContract
import android.os.SystemClock
import apps.mosaicos.tabiti.R
import apps.mosaicos.tabiti.permission.CalendarAccessActivity
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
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
    data class Occurrence(val event: Long, val begin: Long, val end: Long, val allDay: Boolean)
    private val offered = linkedMapOf<Long, Occurrence>()
    private var stamp = ""
    private var expires = 0L

    @Synchronized fun clear() {
        offered.clear()
        stamp = ToolRequests.stamp()
        expires = SystemClock.elapsedRealtime() + 120_000L
    }

    @Synchronized fun offer(event: Occurrence): Long {
        var id: Long
        do { id = java.security.SecureRandom().nextInt(Int.MAX_VALUE).toLong() + 1 } while (id in offered)
        offered[id] = event
        return id
    }

    @Synchronized fun get(id: Long): Occurrence? = if (stamp == ToolRequests.stamp() &&
        SystemClock.elapsedRealtime() < expires) offered[id] else null

    @Synchronized fun consume(id: Long): Occurrence? = get(id)?.also { offered.remove(id) }
}

private fun Context.hasCalendarAccess(): Boolean =
    checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

// Sends the user to the grant screen rather than silently returning nothing
private fun Context.calendarAccessFailure(): ToolResult = ToolResult(
    payload = JSONObject().put("error", "Calendar access has not been granted yet."),
    action = Intent(this, CalendarAccessActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    actionLabel = getString(R.string.calendar_permission),
    state = ToolState.PERMISSION_REQUIRED,
)

private fun parseStart(value: String): LocalDateTime? {
    val text = value.trim().replace(' ', 'T')
    return runCatching { LocalDateTime.parse(text) }.getOrNull()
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
        scope.clear()
        val needle = arguments.optString("query").trim().lowercase(Locale.getDefault())
        val pattern = if (needle.isBlank() || needle.length > MAX_TITLE_CHARS) null
            else CalendarTitleFilter.pattern(needle)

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
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
        )

        val found = JSONArray()
        val stamp = DateTimeFormatter.ofPattern("EEE d MMM HH:mm", Locale.getDefault())
        val zone = ZoneId.systemDefault()

        val failure = runCatching {
            context.contentResolver.query(
                uri, projection,
                pattern?.let { "${CalendarContract.Instances.TITLE} LIKE ? ESCAPE '!'" },
                pattern?.let { arrayOf(it) }, "${CalendarContract.Instances.BEGIN} ASC"
            )?.use { cursor ->
                var scanned = 0
                while (cursor.moveToNext() && found.length() < MAX_EVENTS) {
                    if (++scanned > 4096) error("Calendar search limit reached")
                    val title = cursor.getString(1).orEmpty()
                    if (needle.isNotEmpty() &&
                        !title.lowercase(Locale.getDefault()).contains(needle)
                    ) {
                        continue
                    }
                    val id = cursor.getLong(0)
                    val begins = java.time.Instant.ofEpochMilli(cursor.getLong(2))
                        .atZone(zone).format(stamp)
                    val handle = scope.offer(CalendarEventScope.Occurrence(id, cursor.getLong(2),
                        cursor.getLong(4), cursor.getInt(5) != 0))
                    found.put(
                        JSONObject()
                            .put("id", handle)
                            .put("title", title.take(MAX_TITLE_CHARS))
                            .put("starts", begins)
                            .put("location", cursor.getString(3).orEmpty().take(MAX_TITLE_CHARS))
                    )
                }
            } ?: error("Calendar unavailable")
        }.exceptionOrNull()
        if (failure != null) {
            return ToolResult.failure("The calendar could not be read.")
        }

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
    override val requiresTrustedInput = true
    override val description =
        "Open a calendar event found by find_events, so the user can change or delete it."
    override val parameters = schema(
        Triple("id", "integer", "an id returned by find_events"),
        Triple("mode", "string", ""),
        Triple("title", "string", ""),
        Triple("start", "string", "YYYY-MM-DDTHH:MM"),
        Triple("duration_minutes", "integer", ""),
        Triple("location", "string", ""),
        required = listOf("id"),
    ).enumValues("mode", "view", "edit")

    override fun execute(arguments: JSONObject): ToolResult {
        if (!context.hasCalendarAccess()) return context.calendarAccessFailure()
        val id = arguments.getLong("id")
        val occurrence = scope.get(id) ?: return ToolResult.failure(context.getString(R.string.tools_expired))
        val edit = arguments.optString("mode", "view") == "edit"
        val fields = listOf("title", "start", "duration_minutes", "location")
        if (!edit && fields.any { arguments.has(it) }) return ToolRequests.unavailable()
        for (field in listOf("title", "location")) if (arguments.has(field)) {
            val value = arguments.getString(field)
            if (value.length > 120 || (field == "title" && value.isBlank())) return ToolRequests.unavailable()
        }
        if (occurrence.allDay && (arguments.has("start") || arguments.has("duration_minutes"))) {
            return ToolRequests.unavailable()
        }
        var begin = occurrence.begin
        if (arguments.has("start")) {
            val value = arguments.getString("start")
            if (!Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}").matches(value)) return ToolRequests.unavailable()
            val local = parseStart(value) ?: return ToolRequests.unavailable()
            val zone = ZoneId.systemDefault()
            if (zone.rules.getValidOffsets(local).size != 1) return ToolRequests.unavailable()
            begin = local.atZone(zone).toInstant().toEpochMilli()
        }
        val minutes = if (arguments.has("duration_minutes")) arguments.getLong("duration_minutes") else null
        if (minutes != null && minutes !in 1L..525600L) return ToolRequests.unavailable()
        val end = begin + (minutes?.times(60_000L) ?: (occurrence.end - occurrence.begin))
        if (end <= begin) return ToolRequests.unavailable()
        val ticket = ToolRequests.ticket() ?: return ToolRequests.unavailable()
        return ToolRequests.action(context.getString(R.string.calendar_open_editor), prepare = prepare@{ activity ->
            val selected = scope.consume(id)
            if (selected != occurrence || !context.hasCalendarAccess()) {
                return@prepare NativeResult.Status(context.getString(R.string.tools_expired))
            }
            val range = CalendarContract.Instances.CONTENT_URI.buildUpon()
                .also { ContentUris.appendId(it, occurrence.begin) }
                .also { ContentUris.appendId(it, occurrence.end.coerceAtLeast(occurrence.begin + 1)) }.build()
            val exists = context.contentResolver.query(range,
                arrayOf(CalendarContract.Instances.BEGIN, CalendarContract.Instances.END),
                "${CalendarContract.Instances.EVENT_ID} = ?", arrayOf(occurrence.event.toString()), null
            )?.use { cursor ->
                var found = false
                while (cursor.moveToNext()) {
                    if (cursor.getLong(0) == occurrence.begin && cursor.getLong(1) == occurrence.end) {
                        found = true
                    }
                }
                found
            } == true
            if (!exists || !ToolRequests.valid(ticket)) {
                return@prepare NativeResult.Status(context.getString(R.string.tools_expired))
            }
            val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, occurrence.event)
            val view = Intent(Intent.ACTION_VIEW, uri)
                .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, occurrence.begin)
                .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, occurrence.end)
            val intent = if (edit) Intent(Intent.ACTION_EDIT, uri)
                .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, begin)
                .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end)
                .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, occurrence.allDay).apply {
                    if (arguments.has("title")) putExtra(CalendarContract.Events.TITLE, arguments.getString("title"))
                    if (arguments.has("location")) {
                        putExtra(CalendarContract.Events.EVENT_LOCATION, arguments.getString("location"))
                    }
                } else view
            val target = if (context.canHandle(intent)) intent else view
            if (!context.canHandle(target) || !ToolRequests.valid(ticket)) {
                return@prepare NativeResult.Status(context.getString(R.string.tools_unavailable))
            }
            NativeResult.Prepared(NativePrepared {
                try { activity.startActivity(target) } catch (_: android.content.ActivityNotFoundException) {
                    if (!ToolRequests.valid(ticket)) {
                        return@NativePrepared NativeResult.Status(context.getString(R.string.tools_expired))
                    }
                    activity.startActivity(view)
                }
                NativeResult.Status(context.getString(R.string.calendar_save_in_app), dispatched = true)
            })
        })
    }
}
