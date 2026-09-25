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

import android.app.Service
import android.content.ComponentCallbacks2
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.RemoteException
import android.util.Log
import apps.mosaicos.timty.IAssistantCallback
import apps.mosaicos.timty.IAssistantService
import apps.mosaicos.timty.R
import apps.mosaicos.timty.bubble.AssistantBubbleManager
import apps.mosaicos.timty.tools.AppCatalog
import apps.mosaicos.timty.tools.CalculateTool
import apps.mosaicos.timty.tools.CalendarEventScope
import apps.mosaicos.timty.tools.ConvertUnitsTool
import apps.mosaicos.timty.tools.CreateEventTool
import apps.mosaicos.timty.tools.FindAppsTool
import apps.mosaicos.timty.tools.FindEventsTool
import apps.mosaicos.timty.tools.OpenEventTool
import apps.mosaicos.timty.tools.NavigateTool
import apps.mosaicos.timty.tools.OpenAppTool
import apps.mosaicos.timty.tools.OpenSettingsTool
import apps.mosaicos.timty.tools.SetAlarmTool
import apps.mosaicos.timty.tools.SetFeatureTool
import apps.mosaicos.timty.tools.SetTimerTool
import apps.mosaicos.timty.tools.TimeTool
import apps.mosaicos.timty.tools.ToolRegistry
import java.io.File
import app.mosaicos.models.IModelStore
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

private const val TAG = "AssistantService"

class AssistantService : Service() {

    private lateinit var inference: ExecutorService
    private val mainHandler = Handler(Looper.getMainLooper())
    private val requestCounter = AtomicLong()
    private val requestStateLock = Any()

    @Volatile private var engine: LlamaEngine? = null
    private var session: AssistantSession? = null
    @Volatile private var pendingCallback: IAssistantCallback? = null
    private lateinit var modelAccess: ModelAccess
    @Volatile private var loadedChatModelId: String? = null
    private val selectionChangePending = AtomicBoolean()

    @Volatile
    private var state = IAssistantService.STATE_UNAVAILABLE

    @Volatile
    private var servingUserRequest = false

    @Volatile
    private var destroying = false

    private val unloadWhenIdle = Runnable {
        if (destroying) return@Runnable
        inference.execute { dropModel() }
    }

    override fun onCreate() {
        super.onCreate()
        inference = ModelRuntime.inference
        modelAccess = ModelAccess(this, onChatModelChanged = ::onChatModelChanged) {
            ModelRuntime.stop(this)
        }
        ModelRuntime.owner = this
        ModelRuntime.cancel = {
            invalidateCurrentRequest(forceCancel = true)
            pendingCallback?.reportError(IAssistantService.ERROR_UNAVAILABLE, "Model unavailable")
            pendingCallback = null
        }
        ModelRuntime.drop = { dropModel() }
        ensureRuntimePermissions()
        AssistantBubbleManager.updateForSelection(this)
    }

    private fun createRegistry(modelLabel: String?): ToolRegistry {
        val catalog = AppCatalog(this)
        val calendarScope = CalendarEventScope()
        return ToolRegistry(
            listOf(
                OpenAppTool(catalog),
                FindAppsTool(catalog),
                TimeTool(),
                SetTimerTool(this),
                SetAlarmTool(this),
                NavigateTool(this),
                OpenSettingsTool(this),
                SetFeatureTool(this),
                CreateEventTool(this),
                FindEventsTool(this, calendarScope),
                OpenEventTool(this, calendarScope),
                CalculateTool(),
                ConvertUnitsTool(),
            ),
            modelLabel = modelLabel,
        )
    }

    private fun onChatModelChanged(modelId: String?) {
        if (destroying || modelId == loadedChatModelId) return
        if (!selectionChangePending.compareAndSet(false, true)) return
        // Let an active warm-up finish so cancellation cannot persist an incomplete warm cache.
        val callback = synchronized(requestStateLock) {
            invalidateCurrentRequest(forceCancel = false)
            pendingCallback.also { pendingCallback = null }
        }
        callback?.reportError(IAssistantService.ERROR_UNAVAILABLE,
            getString(R.string.assistant_chat_model_changed))
        inference.execute {
            dropModel()
            selectionChangePending.set(false)
            if (!destroying && !ModelRuntime.stopping) binder.prewarm()
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            mainHandler.removeCallbacks(unloadWhenIdle)
            mainHandler.post(unloadWhenIdle)
        }
    }

    override fun onDestroy() {
        destroying = true
        mainHandler.removeCallbacks(unloadWhenIdle)
		
        // Service teardown may abort a warm-up because its cache is about to be unloaded.
        invalidateCurrentRequest(forceCancel = true)
        inference.execute {
            dropModel()
            modelAccess.close()
            if (ModelRuntime.owner === this) {
                ModelRuntime.owner = null
                ModelRuntime.cancel = null
                ModelRuntime.drop = null
            }
        }
        super.onDestroy()
    }

    private val binder = object : IAssistantService.Stub() {

        override fun getEngineState(): Int = state

        override fun cancel() {
            pendingCallback = null
            invalidateCurrentRequest(forceCancel = false)
        }

        override fun forget() {
            pendingCallback = null
            invalidateCurrentRequest(forceCancel = true)
            inference.execute {
                val current = engine ?: return@execute
                if (destroying || ModelRuntime.stopping || selectionChangePending.get()) return@execute
                session?.reset()
                current.reset()
                if (destroying) return@execute
                // Clearing the conversation should not also cost a re-prefill
                runCatching { session?.warmUp() }.onFailure { current.corrupt(); dropModel() }
            }
        }

        override fun prewarm() {
            mainHandler.removeCallbacks(unloadWhenIdle)
            inference.execute {
                if (destroying || ModelRuntime.stopping) return@execute
                val current = obtainEngine() ?: return@execute
                if (current.isLoaded) return@execute
                state = IAssistantService.STATE_LOADING
                if (current.load()) {
                    if (destroying || ModelRuntime.stopping || selectionChangePending.get()) {
                        dropModel()
                        return@execute
                    }
                    runCatching { session?.warmUp() }.onFailure { current.corrupt(); dropModel() }
                    if (engine != null) state = IAssistantService.STATE_READY
                } else {
                    dropModel()
                }
                scheduleIdleUnload()
            }
        }

        override fun ask(query: String?, callback: IAssistantCallback?) {
            if (callback == null) return
            val request = AssistantRequestCodec.decode(query.orEmpty())
            val text = request.query.trim()
            if (text.isEmpty()) {
                callback.reportError(IAssistantService.ERROR_INTERNAL, "Empty query")
                return
            }
            Log.i(
                TAG,
                "Request context=${request.screenContextLogState()} " +
                    "contextPresent=${request.screenContext != null} " +
                    "contextChars=${request.screenContext?.length ?: 0}",
            )

            // A newer question invalidates the previous request but only interrupts the answer
            val requestId = synchronized(requestStateLock) {
                val id = invalidateCurrentRequest(forceCancel = false)
                pendingCallback = callback
                id
            }
            mainHandler.removeCallbacks(unloadWhenIdle)

            inference.execute {
                try {
                    if (ModelRuntime.stopping) {
                        callback.reportError(IAssistantService.ERROR_UNAVAILABLE, "Model unavailable")
                        return@execute
                    }
                    val current = obtainEngine()
                    if (current == null) {
                        callback.reportError(IAssistantService.ERROR_UNAVAILABLE, "Model unavailable")
                        return@execute
                    }
                    serve(requestId, request.copy(query = text), current, callback)
                } catch (_: Throwable) {
                    engine?.corrupt()
                    dropModel()
                    callback.reportError(IAssistantService.ERROR_UNAVAILABLE, "Model unavailable")
                } finally {
                    synchronized(requestStateLock) {
                        if (requestId == requestCounter.get()) pendingCallback = null
                    }
                }
            }
        }
    }

    private fun obtainEngine(): LlamaEngine? {
        if (destroying || ModelRuntime.stopping || selectionChangePending.get()) return null
        val selectedId = modelAccess.selectedChatModelId()
        engine?.let {
            if (selectedId == loadedChatModelId && !selectionChangePending.get()) return it
            dropModel()
        }
        val spec = modelAccess.catalog?.let { it.get(selectedId ?: it.recommendedChat) }
        if (spec == null) {
            state = IAssistantService.STATE_INCOMPATIBLE
            return null
        }
        val modelState = modelAccess.state(spec.id)
        if (selectedId == null || modelState != IModelStore.READY) {
            state = when (modelState) {
                IModelStore.DOWNLOADING -> IAssistantService.STATE_DOWNLOADING
                IModelStore.VERIFYING, IModelStore.IMPORTING -> IAssistantService.STATE_VERIFYING
                IModelStore.INCOMPATIBLE -> IAssistantService.STATE_INCOMPATIBLE
                IModelStore.CORRUPT -> IAssistantService.STATE_CORRUPT
                else -> IAssistantService.STATE_UNAVAILABLE
            }
            return null
        }
        val verified = modelAccess.acquire(spec.id) ?: return null
        val storage = createCredentialProtectedStorageContext()
        val created = LlamaEngine(this, verified, File(storage.noBackupFilesDir, "warmstate"))
        synchronized(requestStateLock) {
            if (destroying || ModelRuntime.stopping || selectionChangePending.get()) {
                created.unload()
                return null
            }
            engine = created
            loadedChatModelId = spec.id
            session = AssistantSession(created, createRegistry(ModelLocator.readableName(spec.file)))
            state = IAssistantService.STATE_IDLE
        }
        return created
    }

    private fun dropModel() {
        session = null
        engine?.unload()
        engine = null
        loadedChatModelId = null
        state = IAssistantService.STATE_UNAVAILABLE
    }

    private fun serve(
        requestId: Long,
        request: AssistantRequest,
        engine: LlamaEngine,
        callback: IAssistantCallback,
    ) {
        if (requestId != requestCounter.get()) return
        if (destroying) {
            callback.reportError(IAssistantService.ERROR_UNAVAILABLE, "Assistant stopped")
            return
        }

        if (!engine.isLoaded) {
            state = IAssistantService.STATE_LOADING
            if (!engine.load()) {
                dropModel()
                callback.reportError(IAssistantService.ERROR_LOAD_FAILED, "Model failed to load")
                return
            }
            if (destroying) {
                engine.unload()
                state = IAssistantService.STATE_UNAVAILABLE
                callback.reportError(IAssistantService.ERROR_UNAVAILABLE, "Assistant stopped")
                return
            }
            if (selectionChangePending.get()) {
                dropModel()
                return
            }
            session?.warmUp()
        }

        val activeSession = session ?: return
        if (!beginServingUserRequest(requestId, engine)) {
            if (!destroying) {
                state = if (this.engine?.isLoaded == true) {
                    IAssistantService.STATE_READY
                } else {
                    IAssistantService.STATE_UNAVAILABLE
                }
                scheduleIdleUnload()
            }
            return
        }

        state = IAssistantService.STATE_BUSY
        try {
            val bufferedTokens = request.screenContext?.let { StringBuilder() }
            val deliverToken: (String) -> Unit = { chunk ->
                if (requestId == requestCounter.get()) {
                    runCatching { callback.onToken(chunk) }
                }
            }
            var answer = activeSession.run(request) { chunk ->
                if (bufferedTokens == null) deliverToken(chunk) else bufferedTokens.append(chunk)
            }
            if (answer.retryWithoutScreen) {
                Log.i(
                    TAG,
                    "Screen routing retry=true path=clean_validation " +
                        "contextPresent=true contextChars=${request.screenContext?.length ?: 0}",
                )
                if (requestId != requestCounter.get()) return
                activeSession.reset()
                engine.reset()
                activeSession.warmUp()
                val cleanTokens = StringBuilder()
                val cleanAnswer = activeSession.run(
                    request.copy(
                        screenContext = null,
                        screenContextUnavailable = true,
                        toolsAllowed = true,
                    )
                ) { cleanTokens.append(it) }
                if (cleanAnswer.toolCallSeen) {
                    answer = cleanAnswer
                    if (cleanTokens.isNotEmpty()) deliverToken(cleanTokens.toString())
                    Log.i(
                        TAG,
                        "Screen routing retry=true path=clean_tool " +
                            "contextPresent=false contextChars=0 toolCallSeen=true",
                    )
                } else {
                    if (requestId != requestCounter.get()) return
                    Log.i(
                        TAG,
                        "Screen routing retry=true path=screen_prose " +
                            "contextPresent=true contextChars=${request.screenContext?.length ?: 0} " +
                            "cleanToolCallSeen=false",
                    )
                    activeSession.reset()
                    engine.reset()
                    activeSession.warmUp()
                    bufferedTokens?.setLength(0)
                    answer = activeSession.run(
                        request.copy(toolsAllowed = false)
                    ) { chunk -> bufferedTokens?.append(chunk) }
                    if (bufferedTokens != null && bufferedTokens.isNotEmpty()) {
                        deliverToken(bufferedTokens.toString())
                    }
                }
            } else if (bufferedTokens != null) {
                if (bufferedTokens.isNotEmpty()) deliverToken(bufferedTokens.toString())
                Log.i(
                    TAG,
                    "Screen routing retry=false path=screen_prose " +
                        "contextPresent=true contextChars=${request.screenContext?.length ?: 0}",
                )
            } else {
                Log.i(
                    TAG,
                    "Screen routing retry=false path=direct " +
                        "context=${request.screenContextLogState()} " +
                        "contextPresent=false contextChars=0",
                )
            }
            if (requestId != requestCounter.get()) return
            if (answer.text.isEmpty() && answer.action == null && !answer.quiet) {
                callback.reportError(IAssistantService.ERROR_INTERNAL, "No answer produced")
            } else {
                runCatching {
                    callback.onAnswer(
                        answer.text,
                        answer.grounded,
                        answer.action,
                        answer.actionLabel,
                        answer.autoRun,
                        answer.quiet,
                    )
                }
            }
        } catch (error: Throwable) {
            if (request.screenContext == null) {
                Log.e(TAG, "Generation failed", error)
            } else {
                Log.e(TAG, "Screen-aware generation failed")
            }
            engine.corrupt()
            dropModel()
            if (requestId == requestCounter.get()) {
                callback.reportError(IAssistantService.ERROR_UNAVAILABLE, "Generation failed")
            }
        } finally {
            if (request.screenContext != null && this.engine != null) {
                runCatching {
                    activeSession.reset()
                    engine.reset()
                    if (!destroying && !ModelRuntime.stopping && !selectionChangePending.get()) activeSession.warmUp()
                }.onFailure {
                    Log.w(TAG, "Could not restore clean assistant state")
                    runCatching { activeSession.reset() }
                    engine.corrupt()
                    dropModel()
                }
            }
            finishServingUserRequest()
            if (!destroying) {
                state = if (this.engine?.isLoaded == true) {
                    IAssistantService.STATE_READY
                } else {
                    IAssistantService.STATE_UNAVAILABLE
                }
                scheduleIdleUnload()
            }
        }
    }

    private fun beginServingUserRequest(requestId: Long, engine: LlamaEngine): Boolean =
        synchronized(requestStateLock) {
            if (requestId != requestCounter.get() || destroying || ModelRuntime.stopping || selectionChangePending.get()) {
                false
            } else {
                engine.beginUserRequest()
                servingUserRequest = true
                true
            }
        }

    private fun finishServingUserRequest() {
        synchronized(requestStateLock) {
            servingUserRequest = false
        }
    }

    private fun invalidateCurrentRequest(forceCancel: Boolean): Long =
        synchronized(requestStateLock) {
            val requestId = requestCounter.incrementAndGet()
            if (forceCancel) {
                engine?.cancelAll()
            } else if (servingUserRequest) {
                engine?.cancel()
            }
            requestId
        }

    private fun scheduleIdleUnload() {
        mainHandler.removeCallbacks(unloadWhenIdle)
        if (!destroying) mainHandler.postDelayed(unloadWhenIdle, IDLE_UNLOAD_MILLIS)
    }

    /**
     * Platform-signed, so the app may grant its own two runtime permissions. The
     * default-permissions file covers first boot. This covers every other path, like a
     * build flashed over existing data.
     */
    private fun ensureRuntimePermissions() {
        val needed = arrayOf(
            android.Manifest.permission.BLUETOOTH_CONNECT,
            android.Manifest.permission.POST_NOTIFICATIONS,
        )
        for (permission in needed) {
            if (checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) continue
            runCatching {
                packageManager.grantRuntimePermission(
                    packageName, permission, Process.myUserHandle()
                )
            }.onFailure { Log.w(TAG, "Could not self-grant $permission", it) }
        }
    }

    private fun IAssistantCallback.reportError(code: Int, message: String) {
        try {
            onError(code, message)
        } catch (error: RemoteException) {
            Log.d(TAG, "Client went away before the error could be delivered")
        }
    }

    private fun AssistantRequest.screenContextLogState(): String = when {
        screenContext != null -> "available"
        screenContextUnavailable -> "unavailable"
        else -> "not_supplied"
    }

    private companion object {
        const val IDLE_UNLOAD_MILLIS = 300_000L
    }
}
