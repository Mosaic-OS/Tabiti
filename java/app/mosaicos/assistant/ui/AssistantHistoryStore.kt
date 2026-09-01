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
package app.mosaicos.assistant.ui

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors

internal data class HistoryEntry(
    val prompt: String,
    val answer: String,
)

internal class AssistantHistoryStore(context: Context) {

    private val baseFile = File(context.applicationContext.filesDir, FILE_NAME)
    private val newFile = File(baseFile.path + ".new")
    private val backupFile = File(baseFile.path + ".bak")
    private val file = AtomicFile(baseFile)
    private val mainHandler = Handler(Looper.getMainLooper())

    fun load(callback: (List<HistoryEntry>) -> Unit) {
        execute {
            val entries = readEntries()
            mainHandler.post { callback(entries) }
        }
    }

    fun add(entry: HistoryEntry, callback: (List<HistoryEntry>) -> Unit) {
        execute {
            val clean = HistoryEntry(
                entry.prompt.take(MAX_PROMPT_CHARS),
                entry.answer.take(MAX_ANSWER_CHARS),
            )
            val previous = readEntries()
            val updated = if (clean.prompt.isBlank() || clean.answer.isBlank()) {
                previous
            } else {
                (listOf(clean) + previous).take(MAX_ENTRIES)
            }
            val fitted = fitToFile(updated)
            val result = if (fitted == previous || writeEntries(fitted)) fitted else previous
            mainHandler.post { callback(result) }
        }
    }

    fun clear(callback: (Boolean, List<HistoryEntry>) -> Unit) {
        execute {
            val cleared = runCatching {
                file.delete()
                !baseFile.exists() &&
                    !newFile.exists() &&
                    !backupFile.exists()
            }.getOrDefault(false)
            val entries = if (cleared) emptyList() else readEntries()
            mainHandler.post { callback(cleared, entries) }
        }
    }

    fun delete(index: Int, entry: HistoryEntry, callback: (Boolean, List<HistoryEntry>) -> Unit) {
        execute {
            val previous = readEntries()
            val targetIndex = if (previous.getOrNull(index) == entry) {
                index
            } else {
                previous.indexOf(entry)
            }
            val updated = if (targetIndex >= 0) {
                previous.toMutableList().apply { removeAt(targetIndex) }
            } else {
                previous
            }
            val deleted = targetIndex >= 0 && writeEntries(updated)
            mainHandler.post { callback(deleted, if (deleted) updated else previous) }
        }
    }

    private fun readEntries(): List<HistoryEntry> {
        val source = if (backupFile.exists()) backupFile else baseFile
        if (!source.exists() || source.length() !in 1L..MAX_FILE_BYTES) return emptyList()
        return runCatching {
            val text = file.openRead().bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
            val root = JSONObject(text)
            if (root.optInt("version") != FILE_VERSION) return@runCatching emptyList()
            val array = root.optJSONArray("entries") ?: return@runCatching emptyList()
            buildList {
                for (index in 0 until minOf(array.length(), MAX_ENTRIES)) {
                    val item = array.getJSONObject(index)
                    val prompt = item.optString("prompt").take(MAX_PROMPT_CHARS)
                    val answer = item.optString("answer").take(MAX_ANSWER_CHARS)
                    if (prompt.isNotBlank() && answer.isNotBlank()) {
                        add(HistoryEntry(prompt, answer))
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun writeEntries(entries: List<HistoryEntry>): Boolean {
        val bytes = encode(entries)
        if (bytes.size > MAX_FILE_BYTES) return false
        val stream = runCatching { file.startWrite() }.getOrNull() ?: return false
        return try {
            stream.write(bytes)
            file.finishWrite(stream)
            true
        } catch (_: Exception) {
            runCatching { file.failWrite(stream) }
            false
        }
    }

    private fun fitToFile(entries: List<HistoryEntry>): List<HistoryEntry> {
        var fitted = entries
        while (fitted.isNotEmpty() && encode(fitted).size > MAX_FILE_BYTES) {
            fitted = fitted.dropLast(1)
        }
        return fitted
    }

    private fun encode(entries: List<HistoryEntry>): ByteArray {
        val array = JSONArray()
        entries.forEach { entry ->
            array.put(
                JSONObject()
                    .put("prompt", entry.prompt)
                    .put("answer", entry.answer)
            )
        }
        return JSONObject()
            .put("version", FILE_VERSION)
            .put("entries", array)
            .toString()
            .toByteArray(StandardCharsets.UTF_8)
    }

    private fun execute(block: () -> Unit) {
        IO.execute {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            block()
        }
    }

    private companion object {
        const val FILE_NAME = "assistant_history.json"
        const val FILE_VERSION = 1
        const val MAX_ENTRIES = 20
        const val MAX_PROMPT_CHARS = 512
        const val MAX_ANSWER_CHARS = 8192
        const val MAX_FILE_BYTES = 256L * 1024L

        val IO = Executors.newSingleThreadExecutor { task ->
            Thread(task, "MosaicAssistantHistory")
        }
    }
}
