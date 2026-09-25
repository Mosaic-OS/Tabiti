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
package apps.mosaicos.timty.engine

import android.content.Context
import android.os.Process
import android.util.AtomicFile
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import app.mosaicos.models.ModelSpec
import java.io.File
import java.util.concurrent.Executors

internal object ModelRuntime {
    val inference = Executors.newSingleThreadExecutor { runnable ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_FOREGROUND)
            runnable.run()
        }, "timty-inference")
    }
    private val control = Executors.newSingleThreadExecutor()
    private val stopLock = Any()
    private var pendingStops = 0
    private val initialized = mutableSetOf<String>()
    @Volatile var owner: Any? = null
    @Volatile var cancel: (() -> Unit)? = null
    @Volatile var drop: (() -> Unit)? = null
    @Volatile var stopping = false

    fun stop(context: Context, clearQuarantine: Boolean = false, completed: (Boolean) -> Unit = {}) {
        synchronized(stopLock) {
            pendingStops++
            stopping = true
        }
        control.execute {
            runCatching { cancel?.invoke() }
            inference.execute {
                val success = runCatching {
                    drop?.invoke()
                    val stores = listOf(context.createCredentialProtectedStorageContext(),
                        context.createDeviceProtectedStorageContext())
                    for (storage in stores) {
                        for (parent in listOf(storage.filesDir, storage.noBackupFilesDir)) {
                            erase(File(parent, "warmstate"))
                            if (clearQuarantine) erase(File(parent, "model-use"))
                            sync(parent)
                        }
                    }
                }.isSuccess
                synchronized(stopLock) {
                    pendingStops--
                    stopping = pendingStops != 0 || !success
                }
                completed(success)
            }
        }
    }

    private fun sync(directory: File) {
        val fd = Os.open(directory.absolutePath, OsConstants.O_RDONLY, 0)
        try { Os.fsync(fd) } finally { Os.close(fd) }
    }

    private fun erase(file: File) {
        val info = try { Os.lstat(file.absolutePath) } catch (failure: ErrnoException) {
            if (failure.errno == OsConstants.ENOENT) return else throw failure
        }
        if (OsConstants.S_ISDIR(info.st_mode)) {
            val children = file.listFiles() ?: error("Model cache unavailable")
            children.forEach { erase(it) }
            sync(file)
        }
        check(file.delete())
    }

    fun begin(context: Context, spec: ModelSpec): File {
        val storage = context.createCredentialProtectedStorageContext()
        val dir = File(storage.noBackupFilesDir, "model-use")
        check(dir.isDirectory || dir.mkdirs())
        val marker = File(dir, spec.verity)
        val markers = listOf(marker, File(dir, spec.verity + ".bak"), File(dir, spec.verity + ".new"))
        if (initialized.add(spec.verity)) {
            // Callers verify the descriptor first, and markers from a previous process do not prove corruption.
            markers.forEach { erase(it) }
            sync(dir)
        }
        check(markers.none { it.exists() })
        val atomic = AtomicFile(marker)
        val stream = atomic.startWrite()
        try {
            stream.write(spec.verity.toByteArray(Charsets.US_ASCII))
            stream.fd.sync()
            atomic.finishWrite(stream)
            check(marker.isFile && marker.length() == 64L)
            val fd = Os.open(dir.absolutePath, OsConstants.O_RDONLY, 0)
            try { Os.fsync(fd) } finally { Os.close(fd) }
        } catch (failure: Throwable) {
            atomic.failWrite(stream)
            throw failure
        }
        return marker
    }
}
