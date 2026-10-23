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

import android.app.ActivityManager
import android.content.Context
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File

internal object ToolSettings {
    const val READ_ANSWERS = "read_answers"
    fun consentKey(call: Boolean): String = if (call) "calls_consent" else "contacts_consent"
    private fun file(context: Context) =
        AtomicFile(File(context.createCredentialProtectedStorageContext().filesDir, "tool-settings.json"))
    private val cache = SettingsSnapshot<JSONObject>()
    private val fileLock = Any()
    private fun read(context: Context): JSONObject = synchronized(fileLock) {
        runCatching {
            val bytes = file(context).openRead().use { it.readNBytes(4097) }
            check(bytes.size <= 4096)
            cache.get(bytes) { JSONObject(it.toString(Charsets.UTF_8)) }
        }.getOrElse { JSONObject() }
    }

    fun enabled(context: Context, key: String): Boolean = read(context).optBoolean(key, false)

    fun totalMemoryBytes(context: Context): Long = runCatching {
        val info = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(info)
        info.totalMem
    }.getOrDefault(0L)

    // Firmware carve-outs leave 8 GB phones near 7 GiB of kernel memory and 6 GB phones near 5.5 GiB.
    fun largeMemory(context: Context): Boolean = totalMemoryBytes(context) >= 6656L * 1024 * 1024

    fun fasterAnswers(context: Context): Boolean {
        val stored = read(context).opt("faster_answers")
        return if (stored is Boolean) stored else largeMemory(context)
    }

    fun set(context: Context, key: String, value: Any) {
        require(key == "faster_answers" || key == READ_ANSWERS || key == consentKey(false) || key == consentKey(true))
        require(value is Boolean)
        synchronized(fileLock) {
            val content = JSONObject(read(context).toString()).put(key, value).toString().toByteArray(Charsets.UTF_8)
            val atomic = file(context)
            val stream = atomic.startWrite()
            try { stream.write(content); atomic.finishWrite(stream) }
            catch (failure: Exception) { atomic.failWrite(stream); throw failure }
            finally { cache.invalidate() }
        }
        ToolRequests.invalidate()
    }
}
