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
package apps.mosaicos.tabiti.client

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import apps.mosaicos.tabiti.IAssistantCallback
import apps.mosaicos.tabiti.IAssistantService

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

    interface StreamingListener : Listener {
        fun onPartialAnswer(text: String)
    }

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    private var service: IAssistantService? = null
    private var stateObserver: IAssistantCallback? = null
    private var stateListener: ((Int) -> Unit)? = null
    private var cachedState = IAssistantService.STATE_UNAVAILABLE

    fun observeState(listener: ((Int) -> Unit)?) {
        stateListener = listener
        listener?.invoke(cachedState)
    }

    private fun updateState(value: Int) {
        cachedState = value
        stateListener?.invoke(value)
    }
    private var bound = false
    private var pendingQuery: String? = null
    private var pendingPrewarm = false
    private var pendingForget = false
    private var requestGeneration = 0L
    private var bindStartedAt = 0L
    private var replay: ((Listener) -> Unit)? = null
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
            stateObserver = callbackFor(requestGeneration, binder).also {
                runCatching { connected.observeState(it) }
            }
            Log.i(TAG, "Engine bind uid=${Process.myUid()} ms=${SystemClock.elapsedRealtime() - bindStartedAt}")
            if (pendingForget) {
                pendingForget = false
                runCatching { connected.forget() }
            }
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
            updateState(IAssistantService.STATE_UNAVAILABLE)
            deliver(requestGeneration) { it.onError(IAssistantService.ERROR_UNAVAILABLE, "Assistant stopped") }
        }
    }

    fun attach(listener: Listener?) {
        this.listener = listener
        if (listener != null) replay?.invoke(listener)
    }

    fun ask(query: String, listener: Listener) {
        requestGeneration++
        replay = null
        this.listener = listener
        val connected = service
        if (connected != null) {
            dispatch(query)
            return
        }
        pendingQuery = query
        if (!ensureBound()) {
            pendingQuery = null
            deliver(requestGeneration) { it.onError(IAssistantService.ERROR_UNAVAILABLE, "Assistant unavailable") }
        }
    }

    fun engineState(): Int = cachedState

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
        bindStartedAt = SystemClock.elapsedRealtime()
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
        requestGeneration++
        replay = null
        pendingQuery = null
        runCatching { service?.cancel() }
    }

    fun forget() {
        cancel()
        pendingForget = true
        val connected = service
        if (connected != null) {
            if (runCatching { connected.forget() }.isSuccess) pendingForget = false
        } else {
            ensureBound()
        }
    }

    fun release() {
        cancel()
        listener = null
        pendingPrewarm = false
        pendingForget = false
        disconnect()
    }

    fun releasePrewarm() {
        pendingPrewarm = false
        disconnect()
    }

    // The engine's cancel is global, so a surface replaced by a newer one only drops its own callbacks.
    fun detach() {
        requestGeneration++
        replay = null
        pendingQuery = null
        listener = null
        pendingPrewarm = false
        pendingForget = false
        disconnect()
    }

    private fun disconnect() {
        stateObserver?.let { runCatching { service?.removeStateObserver(it) } }
        stateObserver = null
        updateState(IAssistantService.STATE_UNAVAILABLE)
        if (bound) {
            runCatching { appContext.unbindService(connection) }
            bound = false
        }
        service = null
    }

    private fun dispatch(query: String) {
        val connected = service ?: return
        runCatching { connected.ask(query, callbackFor(requestGeneration)) }
            .onFailure {
                Log.w(TAG, "ask failed", it)
                deliver(requestGeneration) { listener -> listener.onError(IAssistantService.ERROR_UNAVAILABLE, "Assistant stopped") }
            }
    }

    private fun deliver(epoch: Long, remember: Boolean = true, action: (Listener) -> Unit) {
        mainHandler.post {
            if (epoch != requestGeneration) return@post
            if (remember) replay = action
            listener?.let(action)
        }
    }

    private fun callbackFor(epoch: Long, observedBinder: IBinder? = null) = object : IAssistantCallback.Stub() {
        override fun onStateChanged(state: Int) {
            mainHandler.post {
                if (observedBinder != null && service?.asBinder() == observedBinder) updateState(state)
            }
        }

        override fun onToken(text: String?) {
            val chunk = text ?: return
            deliver(epoch, remember = false) {
                if (it !is StreamingListener) it.onToken(chunk)
            }
        }

        override fun onPartialAnswer(text: String?) {
            val preview = text ?: return
            deliver(epoch) { (it as? StreamingListener)?.onPartialAnswer(preview) }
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
            deliver(epoch) { it.onAnswer(answer, grounded, action, actionLabel, autoRun, quiet) }
        }

        override fun onError(code: Int, message: String?) {
            deliver(epoch) { it.onError(code, message.orEmpty()) }
        }
    }

    private companion object {
        const val ENGINE_PACKAGE = "apps.mosaicos.tabiti"
        const val ENGINE_SERVICE = "apps.mosaicos.tabiti.engine.AssistantService"
    }
}
