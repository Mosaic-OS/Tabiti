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
package apps.mosaicos.tabiti.voice

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.ServiceSpecificException
import android.os.SharedMemory
import android.system.OsConstants
import apps.mosaicos.tabiti.IAssistantService
import apps.mosaicos.tabiti.ISpeechService
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal data class SpeechResult(val text: String = "", val error: Int? = null)

internal class SpeechClient {
    private val token = Binder()
    private val cancelled = AtomicBoolean()
    @Volatile private var service: ISpeechService? = null

    fun cancel() {
        cancelled.set(true)
        runCatching { service?.cancel(token) }
    }

    fun transcribe(context: Context, pcm: FloatArray, endpointMs: Long): SpeechResult {
        if (cancelled.get()) return SpeechResult(error = IAssistantService.ERROR_CANCELLED)
        val future = runCatching { calls.submit<SpeechResult> { call(context, pcm, endpointMs) } }.getOrNull()
            ?: return SpeechResult(error = IAssistantService.ERROR_BUSY)
        return try { future.get(SpeechPolicy.WAIT_SECONDS + 6, TimeUnit.SECONDS) }
        catch (_: Exception) {
            cancel()
            future.cancel(false)
            SpeechResult(error = IAssistantService.ERROR_UNAVAILABLE)
        }
    }

    private fun call(context: Context, pcm: FloatArray, endpointMs: Long): SpeechResult {
        if (pcm.isEmpty() || pcm.size > SpeechPolicy.MAX_SAMPLES || pcm.any { !it.isFinite() }) {
            return SpeechResult(error = IAssistantService.ERROR_NO_SPEECH)
        }
        val ready = CountDownLatch(1)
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
        if (cancelled.get()) return SpeechResult(error = IAssistantService.ERROR_CANCELLED)
        val bound = runCatching { app.bindService(Intent(app, SpeechService::class.java), connection,
            Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT) }.getOrDefault(false)
        if (!bound) return SpeechResult(error = IAssistantService.ERROR_UNAVAILABLE)
        return try {
            if (!ready.await(5, TimeUnit.SECONDS)) return SpeechResult(error = IAssistantService.ERROR_UNAVAILABLE)
            val connected = service ?: return SpeechResult(error = IAssistantService.ERROR_UNAVAILABLE)
            if (cancelled.get()) return SpeechResult(error = IAssistantService.ERROR_CANCELLED)
            SharedMemory.create("tabiti-speech", pcm.size * 4).use { memory ->
                val buffer = memory.mapReadWrite()
                try {
                    val floats = buffer.order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                    pcm.forEach { floats.put(it.coerceIn(-1f, 1f)) }
                } finally { SharedMemory.unmap(buffer) }
                check(memory.setProtect(OsConstants.PROT_READ))
                if (cancelled.get()) return SpeechResult(error = IAssistantService.ERROR_CANCELLED)
                val text = connected.transcribe(memory, pcm.size, endpointMs, token).orEmpty()
                if (text.isBlank()) SpeechResult(error = IAssistantService.ERROR_NO_SPEECH) else SpeechResult(text)
            }
        } catch (failure: ServiceSpecificException) {
            SpeechResult(error = failure.errorCode)
        } catch (_: Exception) {
            SpeechResult(error = IAssistantService.ERROR_UNAVAILABLE)
        } finally {
            service = null
            runCatching { app.unbindService(connection) }
        }
    }

    private companion object {
        val calls = ThreadPoolExecutor(0, 2, 30L, TimeUnit.SECONDS, SynchronousQueue<Runnable>())
    }
}
