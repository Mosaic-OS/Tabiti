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
package apps.mosaicos.tabiti.engine

import android.content.Context
import android.os.Process
import android.util.Log
import apps.mosaicos.tabiti.voice.SpeechRuntime
import java.util.concurrent.Executors

internal object ModelRuntime {
    val inference = Executors.newSingleThreadExecutor { runnable ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_FOREGROUND)
            runnable.run()
        }, "tabiti-inference")
    }
    private val control = Executors.newSingleThreadExecutor()
    private val stopLock = Any()
    private var pendingStops = 0
    private var retryDrop = false
    @Volatile var owner: Any? = null
    @Volatile var cancel: (() -> Unit)? = null
    @Volatile var drop: (() -> Unit)? = null
    @Volatile var stopChat: ((String, (Boolean) -> Unit) -> Unit)? = null
    @Volatile var stateChanged: (() -> Unit)? = null
    @Volatile var stopping = false

    fun stop(context: Context, completed: (Boolean) -> Unit = {}) {
        Log.i("TabitiPerf", "engine unload reason=store_lost")
        synchronized(stopLock) {
            pendingStops++
            stopping = true
        }
        control.execute {
            runCatching { cancel?.invoke() }
            SpeechRuntime.cancelAll()
            inference.execute {
                val success = release()
                synchronized(stopLock) {
                    pendingStops--
                    retryDrop = !success
                    stopping = pendingStops != 0 || retryDrop
                }
                completed(success)
            }
        }
    }

    private fun release(): Boolean {
        val chat = runCatching { drop?.invoke() }.isSuccess
        val speech = runCatching { SpeechRuntime.drop() }.isSuccess
        return chat && speech
    }

    fun prepare(): Boolean = synchronized(stopLock) {
        if (pendingStops != 0) false else {
            if (retryDrop) retryDrop = !release()
            stopping = retryDrop
            !stopping
        }
    }
}
