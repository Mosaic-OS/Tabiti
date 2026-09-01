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
package app.mosaicos.assistant.bubble

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Process
import android.os.SystemClock
import android.util.Log
import app.mosaicos.assistant.engine.ModelLocator
import java.io.FileInputStream
import java.io.IOException
import java.util.Locale

private const val TAG = "BubbleBootReceiver"

class BubbleBootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            if (AssistantBubbleManager.updateForSelection(context)) {
                scheduleBootWarm(context.applicationContext)
            }
        }
    }

    private fun scheduleBootWarm(context: Context) {
        val worker = try {
            Thread(bootWarm@{
                try {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                } catch (error: SecurityException) {
                    Log.w(TAG, "Boot warm could not enter background priority", error)
                    return@bootWarm
                }
                try {
                    Thread.sleep(BOOT_WARM_DELAY_MS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    Log.i(TAG, "Boot warm cancelled before start")
                    return@bootWarm
                }
                if (!AssistantBubbleManager.isSelectedAssistant(context)) {
                    AssistantBubbleManager.hide(context)
                    Log.i(TAG, "Boot warm skipped: Mosaic is no longer selected")
                    return@bootWarm
                }
                try {
                    warmModelCache(context)
                } catch (error: RuntimeException) {
                    Log.w(TAG, "Boot warm failed unexpectedly", error)
                } catch (error: OutOfMemoryError) {
                    Log.w(TAG, "Boot warm failed unexpectedly", error)
                }
            }, "mosaic-boot-model-warm")
        } catch (error: OutOfMemoryError) {
            Log.w(TAG, "Boot warm thread could not be created", error)
            return
        } catch (error: SecurityException) {
            Log.w(TAG, "Boot warm thread could not be created", error)
            return
        }
        try {
            worker.start()
            Log.i(TAG, "Boot warm scheduled in ${BOOT_WARM_DELAY_MS} ms")
        } catch (error: OutOfMemoryError) {
            Log.w(TAG, "Boot warm thread could not be started", error)
        } catch (error: SecurityException) {
            Log.w(TAG, "Boot warm thread could not be started", error)
        }
    }

    private fun warmModelCache(context: Context) {
        val started = SystemClock.elapsedRealtime()
        val modelFile = ModelLocator.find()
        if (modelFile == null) {
            Log.i(TAG, "Boot warm skipped: no model present")
            return
        }

        val modelLength = modelFile.length()
        Log.i(
            TAG,
            String.format(
                Locale.US,
                "Boot warm started: %s, %.1f MB with %d ms cap",
                modelFile.name,
                modelLength / 1_000_000.0,
                BOOT_WARM_MAX_DURATION_MS,
            )
        )
        var bytesRead = 0L
        var reachedEnd = false
        try {
            FileInputStream(modelFile).use { stream ->
                val buffer = ByteArray(BUFFER_BYTES)
                while (SystemClock.elapsedRealtime() - started < BOOT_WARM_MAX_DURATION_MS) {
                    if (!AssistantBubbleManager.isSelectedAssistant(context)) {
                        AssistantBubbleManager.hide(context)
                        Log.i(TAG, "Boot warm stopped: Mosaic is no longer selected")
                        return
                    }
                    val count = stream.read(buffer)
                    if (count < 0) {
                        reachedEnd = true
                        break
                    }
                    bytesRead += count
                }
            }
        } catch (error: IOException) {
            logBootWarmFailure(started, bytesRead, error)
            return
        } catch (error: SecurityException) {
            logBootWarmFailure(started, bytesRead, error)
            return
        } catch (error: OutOfMemoryError) {
            logBootWarmFailure(started, bytesRead, error)
            return
        }

        val elapsed = maxOf(1L, SystemClock.elapsedRealtime() - started)
        val megabytes = bytesRead / 1_000_000.0
        val rate = megabytes * 1_000.0 / elapsed
        val outcome = if (reachedEnd || bytesRead >= modelLength) {
            "completed"
        } else {
            "stopped at time limit"
        }
        Log.i(
            TAG,
            String.format(
                Locale.US,
                "Boot warm %s: %.1f MB in %d ms (%.1f MB/s)",
                outcome,
                megabytes,
                elapsed,
                rate,
            )
        )
    }

    private fun logBootWarmFailure(started: Long, bytesRead: Long, error: Throwable) {
        val elapsed = maxOf(1L, SystemClock.elapsedRealtime() - started)
        Log.w(
            TAG,
            String.format(
                Locale.US,
                "Boot warm failed after %.1f MB in %d ms",
                bytesRead / 1_000_000.0,
                elapsed,
            ),
            error,
        )
    }

    private companion object {
        const val BOOT_WARM_DELAY_MS = 75_000L
        const val BOOT_WARM_MAX_DURATION_MS = 180_000L
        const val BUFFER_BYTES = 8 * 1024 * 1024
    }
}
