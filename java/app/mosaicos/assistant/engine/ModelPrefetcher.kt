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
package app.mosaicos.assistant.engine

import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.util.Locale

private const val TAG = "ModelPrefetcher"

// Streams model weights into the shared page cache without using the inference executor
internal class ModelPrefetcher(private val modelFile: File) {

    private val lock = Any()
    private var worker: Thread? = null
    private var activeInput: FileInputStream? = null
    private var complete = false

    @Volatile
    private var cancelled = false

    @Volatile
    private var closed = false

    fun start() {
        synchronized(lock) {
            if (closed || complete || worker?.isAlive == true) return
            cancelled = false
            val created = Thread({ prefetch() }, "mosaic-model-prefetch")
            worker = created
            try {
                created.start()
            } catch (_: OutOfMemoryError) {
                worker = null
            } catch (_: SecurityException) {
                worker = null
            }
        }
    }

    fun cancel() {
        val input: FileInputStream?
        val running: Thread?
        synchronized(lock) {
            cancelled = true
            input = activeInput
            running = worker
        }
        runCatching { input?.close() }
        runCatching { running?.interrupt() }
    }

    fun close() {
        val input: FileInputStream?
        val running: Thread?
        synchronized(lock) {
            closed = true
            cancelled = true
            input = activeInput
            running = worker
        }
        runCatching { input?.close() }
        runCatching { running?.interrupt() }
        if (running != null && running !== Thread.currentThread()) {
            joinUninterruptibly(running)
        }
    }

    private fun prefetch() {
        val started = SystemClock.elapsedRealtime()
        var bytesRead = 0L
        var reachedEnd = false
        var finished = false
        var opened: FileInputStream? = null
        var failure: Throwable? = null
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            Log.i(TAG, "On-demand prefetch started at Linux nice 10")
            val input = FileInputStream(modelFile)
            opened = input
            val registered = synchronized(lock) {
                if (cancelled || closed) {
                    false
                } else {
                    activeInput = input
                    true
                }
            }
            if (!registered) {
                input.close()
                return
            }

            input.use { stream ->
                val buffer = ByteArray(CHUNK_BYTES)
                while (!cancelled && !closed) {
                    val count = stream.read(buffer)
                    if (count < 0) {
                        reachedEnd = true
                        break
                    }
                    bytesRead += count
                }
            }

            finished = synchronized(lock) {
                if (reachedEnd && !cancelled && !closed) {
                    complete = true
                    true
                } else {
                    false
                }
            }
            if (finished) {
                val elapsed = maxOf(1L, SystemClock.elapsedRealtime() - started)
                val megabytes = bytesRead / 1_000_000.0
                val rate = megabytes * 1_000.0 / elapsed
                Log.i(
                    TAG,
                    String.format(
                        Locale.US,
                        "On-demand prefetch completed: %.1f MB in %d ms (%.1f MB/s)",
                        megabytes,
                        elapsed,
                        rate,
                    )
                )
            }
        } catch (error: IOException) {
            failure = error
        } catch (error: SecurityException) {
            failure = error
        } catch (error: OutOfMemoryError) {
            failure = error
        } finally {
            synchronized(lock) {
                if (activeInput === opened) activeInput = null
            }
            if (!finished && (cancelled || closed)) {
                val elapsed = maxOf(1L, SystemClock.elapsedRealtime() - started)
                val megabytes = bytesRead / 1_000_000.0
                Log.i(
                    TAG,
                    String.format(
                        Locale.US,
                        "On-demand prefetch cancelled after %.1f MB in %d ms",
                        megabytes,
                        elapsed,
                    )
                )
            } else if (!finished && failure != null) {
                val elapsed = maxOf(1L, SystemClock.elapsedRealtime() - started)
                Log.w(
                    TAG,
                    String.format(
                        Locale.US,
                        "On-demand prefetch failed after %.1f MB in %d ms",
                        bytesRead / 1_000_000.0,
                        elapsed,
                    ),
                    failure,
                )
            }
        }
    }

    private fun joinUninterruptibly(thread: Thread) {
        val deadline = SystemClock.elapsedRealtime() + CLOSE_JOIN_TIMEOUT_MS
        var interrupted = false
        while (thread.isAlive) {
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining <= 0L) break
            try {
                thread.join(remaining)
            } catch (_: InterruptedException) {
                interrupted = true
            }
        }
        if (interrupted) Thread.currentThread().interrupt()
    }

    private companion object {
        const val CHUNK_BYTES = 8 * 1024 * 1024
        const val CLOSE_JOIN_TIMEOUT_MS = 300L
    }
}
