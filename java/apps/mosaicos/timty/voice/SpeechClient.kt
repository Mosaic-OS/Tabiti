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
package apps.mosaicos.timty.voice

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import apps.mosaicos.timty.ISpeechService
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal object SpeechClient {
    fun isAvailable(context: Context): Boolean =
        apps.mosaicos.timty.engine.ModelAccess(context).use {
            it.state("speech-en") == app.mosaicos.models.IModelStore.READY
        }

    fun transcribe(context: Context, pcm: FloatArray): String {
        val ready = CountDownLatch(1)
        var service: ISpeechService? = null
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                service = ISpeechService.Stub.asInterface(binder)
                ready.countDown()
            }
            override fun onServiceDisconnected(name: ComponentName) { service = null; ready.countDown() }
            override fun onNullBinding(name: ComponentName) { ready.countDown() }
            override fun onBindingDied(name: ComponentName) { ready.countDown() }
        }
        val app = context.applicationContext
        val bound = runCatching { app.bindService(Intent(app, SpeechService::class.java),
            connection, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
        if (!bound) return ""
        return try {
            if (!ready.await(5, TimeUnit.SECONDS)) ""
            else runCatching { service?.transcribe(pcm).orEmpty() }.getOrDefault("")
        } finally {
            app.unbindService(connection)
        }
    }
}
