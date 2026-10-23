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
package apps.mosaicos.tabiti.ui

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.UserManager
import apps.mosaicos.tabiti.tools.NoteCapture
import java.util.UUID

internal class NotesStore(context: Context) : SQLiteOpenHelper(
    context.createCredentialProtectedStorageContext(), "notes.db", null, 2,
) {
    init { check(context.getSystemService(UserManager::class.java)?.isUserUnlocked == true) }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE notes (id TEXT PRIMARY KEY, request TEXT UNIQUE NOT NULL, " +
            "created INTEGER NOT NULL, body TEXT NOT NULL, source TEXT NOT NULL, " +
            "pinned INTEGER NOT NULL DEFAULT 0, pin_order INTEGER NOT NULL DEFAULT 0, " +
            "deleted_until INTEGER NOT NULL DEFAULT 0)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        check(oldVersion == 1 && newVersion == 2)
        db.execSQL("ALTER TABLE notes ADD COLUMN pinned INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE notes ADD COLUMN pin_order INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE notes ADD COLUMN deleted_until INTEGER NOT NULL DEFAULT 0")
    }

    fun save(request: String, body: String, source: String, active: () -> Boolean): String {
        require(NoteCapture.acceptable(body))
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.query("notes", arrayOf("id", "body"), "request = ?", arrayOf(request), null, null, null).use {
                if (it.moveToFirst()) {
                    check(it.getString(1) == body)
                    check(active())
                    db.setTransactionSuccessful()
                    return it.getString(0)
                }
            }
            val id = UUID.randomUUID().toString()
            check(active())
            db.insertOrThrow("notes", null, ContentValues().apply {
                put("id", id); put("request", request); put("created", System.currentTimeMillis())
                put("body", body); put("source", source)
            })
            check(active())
            db.setTransactionSuccessful()
            return id
        } finally { db.endTransaction() }
    }

    fun countUnpinned(): Int = readableDatabase.rawQuery(
        "SELECT COUNT(*) FROM notes WHERE pinned = 0 AND deleted_until = 0", null,
    ).use { it.moveToFirst(); it.getInt(0) }

    fun list(offset: Int = 0): List<Note> {
        val pinned = read("pinned = 1 AND deleted_until = 0")
        val page = read("pinned = 0 AND deleted_until = 0", limit = "${offset.coerceAtLeast(0)},50")
        return NoteOrder.display(pinned + page)
    }

    fun pageContaining(note: Note): Int = readableDatabase.rawQuery(
        "SELECT COUNT(*) FROM notes WHERE pinned = 0 AND deleted_until = 0 " +
            "AND (created > ? OR (created = ? AND id < ?))",
        arrayOf(note.created.toString(), note.created.toString(), note.id),
    ).use { it.moveToFirst(); NoteOrder.pageOffset(it.getInt(0), countUnpinned()) }

    fun get(id: String): Note? = read("id = ? AND deleted_until = 0", arrayOf(id)).firstOrNull()

    fun setPinned(id: String, pinned: Boolean): Boolean {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val order = if (pinned) db.rawQuery("SELECT COALESCE(MAX(pin_order), 0) + 1 FROM notes", null)
                .use { it.moveToFirst(); it.getLong(0) } else 0L
            val changed = db.update("notes", ContentValues().apply {
                put("pinned", if (pinned) 1 else 0)
                put("pin_order", order)
            }, "id = ? AND deleted_until = 0", arrayOf(id)) == 1
            db.setTransactionSuccessful()
            return changed
        } finally { db.endTransaction() }
    }

    fun stageDelete(id: String, deadline: Long): Boolean {
        require(deadline > 0)
        return writableDatabase.update("notes", ContentValues().apply {
            put("deleted_until", deadline)
        }, "id = ? AND deleted_until = 0", arrayOf(id)) == 1
    }

    fun pendingDeletes(): List<Note> = read("deleted_until > 0")

    fun undoDeletes(now: Long): Int {
        val db = writableDatabase
        db.beginTransaction()
        try {
            var count = 0
            for (pending in pendingDeletes()) {
                val restored = pending.restored(now) ?: continue
                count += db.update("notes", ContentValues().apply {
                    put("deleted_until", restored.deletedUntil)
                }, "id = ? AND deleted_until = ?", arrayOf(pending.id, pending.deletedUntil.toString()))
            }
            db.setTransactionSuccessful()
            return count
        } finally { db.endTransaction() }
    }

    fun expireDeletes(now: Long) {
        writableDatabase.delete("notes", "deleted_until > 0 AND deleted_until <= ?", arrayOf(now.toString()))
    }

    fun delete(id: String): Boolean =
        writableDatabase.delete("notes", "id = ? AND deleted_until = 0", arrayOf(id)) == 1

    private fun read(selection: String, args: Array<String>? = null, limit: String? = null): List<Note> =
        readableDatabase.query("notes", null, selection, args, null, null, "created DESC, id ASC", limit)
            .use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.note()) } }

    private fun Cursor.note(): Note {
        val pin = getColumnIndex("pinned")
        return Note(
            getString(getColumnIndexOrThrow("id")),
            getLong(getColumnIndexOrThrow("created")),
            getString(getColumnIndexOrThrow("body")),
            NoteOrder.pinned(if (pin < 0 || isNull(pin)) null else getInt(pin)),
            getLong(getColumnIndexOrThrow("pin_order")),
            getLong(getColumnIndexOrThrow("deleted_until")),
        )
    }
}
