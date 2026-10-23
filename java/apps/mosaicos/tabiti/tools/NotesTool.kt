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
import apps.mosaicos.tabiti.R
import apps.mosaicos.tabiti.ui.NotesActivity
import apps.mosaicos.tabiti.ui.NotesStore
import org.json.JSONObject

internal class NotesTool(private val context: Context) : Tool {
    override val name = "notes"
    override val description = "Save a prepared note or open Notes."
    override val requiresTrustedInput = true
    override val parameters = schema(Triple("action", "string", ""), required = listOf("action"))
        .enumValues("action", "save", "open")

    override fun execute(arguments: JSONObject): ToolResult {
        return when (arguments.getString("action")) {
        "open" -> ToolRequests.action(context.getString(R.string.notes_title)) { activity ->
            activity.startActivity(Intent(activity, NotesActivity::class.java))
            NativeResult.Status(context.getString(R.string.tools_handoff), dispatched = true)
        }
        "save" -> {
            val original = ToolRequests.ticket()?.original ?: return ToolRequests.unavailable()
            val body = NoteCapture.parse(original)
            if (body == null) ToolResult.failure(context.getString(R.string.notes_capture_help)) else capture(body)
        }
        else -> ToolRequests.unavailable()
        }
    }

    fun capture(body: String): ToolResult {
        if (body.isBlank()) return ToolResult.failure(context.getString(R.string.notes_capture_help))
        if (!NoteCapture.acceptable(body)) {
            return ToolResult.failure(context.getString(R.string.notes_too_long))
        }
        val ticket = ToolRequests.ticket() ?: return ToolRequests.unavailable()
        return ToolRequests.action(context.getString(R.string.notes_title), prepare = { activity ->
            val store = NotesStore(activity)
            var transaction = false
            try {
                val db = store.writableDatabase
                db.beginTransaction()
                transaction = true
                store.save(ticket.captureId, body, ticket.source) { ToolRequests.valid(ticket) }
                NativeResult.Prepared(NativePrepared(workerCommit = true, close = {
                    try { if (transaction) db.endTransaction() } finally { store.close() }
                }) {
                    db.setTransactionSuccessful()
                    db.endTransaction()
                    transaction = false
                    NativeResult.Status(context.getString(R.string.notes_saved), dispatched = true)
                })
            } catch (failure: Throwable) {
                try { if (transaction) store.writableDatabase.endTransaction() } finally { store.close() }
                throw failure
            }
        })
    }
}
