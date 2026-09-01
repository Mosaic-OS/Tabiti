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
package app.mosaicos.assistant.client

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import app.mosaicos.assistant.IAssistantCallback
import app.mosaicos.assistant.IAssistantService

private const val TAG = "AssistantClient"

class AssistantClient(context: Context) {

    interface Listener {
        fun onToken(text: String)
        fun onAnswer(
            text: String,
            grounded: Boolean,
            action: Intent?,
            actionLabel: String?,
            autoRun: Boolean,
            quiet: Boolean,
        )
        fun onError(code: Int, message: String)
    }

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    private var service: IAssistantService? = null
    private var bound = false
    private var pendingQuery: String? = null
    private var pendingPrewarm = false
    private var listener: Listener? = null

    // True when the engine package is installed, regardless of whether a model is present.
    val isInstalled: Boolean
        get() = runCatching {
            appContext.packageManager.getPackageInfo(ENGINE_PACKAGE, 0)
        }.isSuccess

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            val connected = IAssistantService.Stub.asInterface(binder)
            service = connected
            if (pendingPrewarm) {
                pendingPrewarm = false
                runCatching { connected.prewarm() }
            }
            pendingQuery?.let { query ->
                pendingQuery = null
                dispatch(query)
            }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            service = null
            deliver { it.onError(IAssistantService.ERROR_INTERNAL, "Assistant stopped") }
        }
    }

    fun ask(query: String, listener: Listener) {
        this.listener = listener
        val connected = service
        if (connected != null) {
            dispatch(query)
            return
        }
        pendingQuery = query
        if (!ensureBound()) {
            pendingQuery = null
            deliver { it.onError(IAssistantService.ERROR_UNAVAILABLE, "Assistant unavailable") }
        }
    }

    fun prewarm() {
        val connected = service
        if (connected != null) {
            runCatching { connected.prewarm() }
            return
        }
        pendingPrewarm = true
        ensureBound()
    }

    private fun ensureBound(): Boolean {
        if (bound) return true
        val intent = Intent().setComponent(ComponentName(ENGINE_PACKAGE, ENGINE_SERVICE))
		
        // Started as well as bound, so closing the UI does not tear the engine down.
        runCatching { appContext.startService(intent) }
        bound = runCatching {
            appContext.bindService(
                intent, connection, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT
            )
        }.getOrDefault(false)
        if (!bound) Log.w(TAG, "Could not bind $ENGINE_PACKAGE")
        return bound
    }

    fun cancel() {
        pendingQuery = null
        runCatching { service?.cancel() }
    }

    // Stop any answer in progress and clear the engine's cached context
    fun forget() {
        pendingQuery = null
        runCatching { service?.forget() }
    }

    fun release() {
        cancel()
        listener = null
        if (bound) {
            runCatching { appContext.unbindService(connection) }
            bound = false
        }
        service = null
    }

    private fun dispatch(query: String) {
        val connected = service ?: return
        runCatching { connected.ask(query, callback) }
            .onFailure {
                Log.w(TAG, "ask failed", it)
                deliver { listener -> listener.onError(IAssistantService.ERROR_INTERNAL, "Assistant stopped") }
            }
    }

    private fun deliver(action: (Listener) -> Unit) {
        mainHandler.post { listener?.let(action) }
    }

    private val callback = object : IAssistantCallback.Stub() {
        override fun onToken(text: String?) {
            val chunk = text ?: return
            deliver { it.onToken(chunk) }
        }

        override fun onAnswer(
            text: String?,
            grounded: Boolean,
            action: Intent?,
            actionLabel: String?,
            autoRun: Boolean,
            quiet: Boolean,
        ) {
            val answer = text ?: return
            deliver { it.onAnswer(answer, grounded, action, actionLabel, autoRun, quiet) }
        }

        override fun onError(code: Int, message: String?) {
            deliver { it.onError(code, message.orEmpty()) }
        }
    }

    private companion object {
        const val ENGINE_PACKAGE = "app.mosaicos.assistant"
        const val ENGINE_SERVICE = "app.mosaicos.assistant.engine.AssistantService"
    }
}
