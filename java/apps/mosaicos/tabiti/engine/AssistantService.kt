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

import android.app.Service
import android.content.ComponentCallbacks2
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.RemoteException
import android.os.RemoteCallbackList
import android.os.PowerManager
import java.util.concurrent.atomic.AtomicInteger
import apps.mosaicos.tabiti.voice.SpeechRuntime
import android.os.SystemClock
import android.util.Log
import apps.mosaicos.tabiti.IAssistantCallback
import apps.mosaicos.tabiti.IAssistantService
import apps.mosaicos.tabiti.R
import apps.mosaicos.tabiti.bubble.AssistantBubbleManager
import apps.mosaicos.tabiti.tools.AppCatalog
import apps.mosaicos.tabiti.tools.CalculateTool
import apps.mosaicos.tabiti.tools.CalendarEventScope
import apps.mosaicos.tabiti.tools.ConvertUnitsTool
import apps.mosaicos.tabiti.tools.CreateEventTool
import apps.mosaicos.tabiti.tools.FindAppsTool
import apps.mosaicos.tabiti.tools.FindEventsTool
import apps.mosaicos.tabiti.tools.OpenEventTool
import apps.mosaicos.tabiti.tools.NavigateTool
import apps.mosaicos.tabiti.tools.OpenAppTool
import apps.mosaicos.tabiti.tools.OpenSettingsTool
import apps.mosaicos.tabiti.tools.SetAlarmTool
import apps.mosaicos.tabiti.tools.SetFeatureTool
import apps.mosaicos.tabiti.tools.SetTimerTool
import apps.mosaicos.tabiti.tools.TimeTool
import apps.mosaicos.tabiti.tools.ToolRegistry
import apps.mosaicos.tabiti.tools.ToolRequests
import apps.mosaicos.tabiti.tools.ContactScope
import apps.mosaicos.tabiti.tools.FindContactsTool
import apps.mosaicos.tabiti.tools.CallContactTool
import apps.mosaicos.tabiti.tools.OpenChatTool
import apps.mosaicos.tabiti.tools.MediaTool
import apps.mosaicos.tabiti.tools.NotesTool
import apps.mosaicos.tabiti.tools.NoteCapture
import apps.mosaicos.tabiti.tools.FastCommandParser
import apps.mosaicos.tabiti.tools.FastCommandRunner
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
    private val stateObservers = RemoteCallbackList<IAssistantCallback>()
    private val observerLock = Any()
    private val pendingWork = AtomicInteger()
    private val idleGeneration = AtomicLong()
    @Volatile private var hasBoundClients = false
    @Volatile private var screenOff = false

    @Volatile private var engine: LlamaEngine? = null
    private var session: AssistantSession? = null
    @Volatile private var pendingCallback: IAssistantCallback? = null
    private lateinit var modelAccess: ModelAccess
    @Volatile private var loadedChatModelId: String? = null
    private val selectionChangePending = AtomicBoolean()
    private val permissionChanges = PackageManager.OnPermissionsChangedListener { uid ->
        if (uid == Process.myUid()) ToolRequests.invalidate()
    }
    private val scopeChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            ToolRequests.invalidate()
            if (intent.action == Intent.ACTION_SCREEN_OFF) {
                screenOff = true
                scheduleIdleUnload()
            } else if (intent.action == Intent.ACTION_SCREEN_ON) {
                screenOff = false
                scheduleIdleUnload()
            }
        }
    }

    @Volatile
    private var state = IAssistantService.STATE_UNAVAILABLE
        set(value) {
            field = value
            publishState()
        }

    @Volatile
    private var servingUserRequest = false

    @Volatile
    private var destroying = false

    private val unloadWhenIdle = Runnable {
        if (destroying) return@Runnable
        val expected = idleGeneration.get()
        inference.execute {
            if (destroying || expected != idleGeneration.get() || pendingWork.get() != 0 ||
                SpeechRuntime.hasPendingWork) {
                scheduleIdleUnload()
                return@execute
            }
            Log.i("TabitiPerf", "engine unload reason=idle screen_off=$screenOff bound=$hasBoundClients")
            runCatching { dropModel() }
            runCatching { SpeechRuntime.drop() }
            modelAccess.close()
            mainHandler.post {
                if (!destroying && !hasBoundClients && expected == idleGeneration.get() &&
                    pendingWork.get() == 0 && !SpeechRuntime.hasPendingWork) stopSelf()
            }
        }
    }

    private fun enqueue(work: () -> Unit) {
        idleGeneration.incrementAndGet()
        pendingWork.incrementAndGet()
        mainHandler.removeCallbacks(unloadWhenIdle)
        inference.execute {
            try { work() } catch (failure: Throwable) {
                Log.w(TAG, "Engine work unavailable")
                if (failure is EngineFailure) runCatching { dropModel() }
            } finally {
                pendingWork.decrementAndGet()
                scheduleIdleUnload()
            }
        }
    }

    private fun engineState(): Int = apps.mosaicos.tabiti.voice.SpeechService.inferenceState
        .takeIf { it != IAssistantService.STATE_IDLE } ?: state

    private fun publishState() {
        synchronized(observerLock) {
            val count = stateObservers.beginBroadcast()
            try {
                val current = engineState()
                for (index in 0 until count) {
                    runCatching { stateObservers.getBroadcastItem(index).onStateChanged(current) }
                }
            } finally { stateObservers.finishBroadcast() }
        }
    }

    override fun onCreate() {
        super.onCreate()
        ToolRequests.initialize(this)
        ToolRequests.permissionTrackingReady = runCatching {
            packageManager.addOnPermissionsChangeListener(permissionChanges)
            registerReceiver(scopeChanges, IntentFilter().apply {
                addAction(Intent.ACTION_USER_BACKGROUND)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
            }, Context.RECEIVER_NOT_EXPORTED)
        }.isSuccess
        inference = ModelRuntime.inference
        screenOff = getSystemService(PowerManager::class.java)?.isInteractive == false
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
        ModelRuntime.stateChanged = ::publishState
        ModelRuntime.stopChat = { id, completed ->
            val applies = synchronized(requestStateLock) {
                if (EnginePolicy.stopChat(id, loadedChatModelId)) {
                    invalidateCurrentRequest(forceCancel = true)
                    true
                } else false
            }
            if (applies) {
                enqueue {
                    val success = runCatching {
                        if (EnginePolicy.stopChat(id, loadedChatModelId)) dropModel()
                    }.isSuccess
                    completed(success)
                }
            } else completed(true)
        }
        ensureRuntimePermissions()
        AssistantBubbleManager.updateForSelection(this)
    }

    private fun createRegistry(modelLabel: String?): ToolRegistry {
        val catalog = AppCatalog.get(this)
        val calendarScope = CalendarEventScope()
        val contactScope = ContactScope(this)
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
                FindContactsTool(this, contactScope),
                CallContactTool(this, contactScope),
                OpenChatTool(this, contactScope),
                MediaTool(this),
                NotesTool(this),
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
        enqueue {
            dropModel()
            selectionChangePending.set(false)
        }
    }

    override fun onBind(intent: Intent?): IBinder {
        hasBoundClients = true
        idleGeneration.incrementAndGet()
        scheduleIdleUnload()
        return binder
    }

    override fun onRebind(intent: Intent?) {
        hasBoundClients = true
        idleGeneration.incrementAndGet()
        scheduleIdleUnload()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        hasBoundClients = false
        scheduleIdleUnload()
        return true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        idleGeneration.incrementAndGet()
        scheduleIdleUnload()
        return START_STICKY
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        Log.i("TabitiPerf", "engine trim level=$level")
        // Large phones keep a backgrounded engine until its idle timer, so each invocation skips a full reload.
        val keepWarm = level == ComponentCallbacks2.TRIM_MEMORY_BACKGROUND &&
            apps.mosaicos.tabiti.tools.ToolSettings.largeMemory(this)
        if (!keepWarm && (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)) {
            mainHandler.removeCallbacks(unloadWhenIdle)
            mainHandler.post(unloadWhenIdle)
        }
    }

    override fun onDestroy() {
        runCatching { packageManager.removeOnPermissionsChangeListener(permissionChanges) }
        runCatching { unregisterReceiver(scopeChanges) }
        ToolRequests.permissionTrackingReady = false
        destroying = true
        synchronized(observerLock) { stateObservers.kill() }
        mainHandler.removeCallbacks(unloadWhenIdle)
		
        // Service teardown may abort a warm-up because its cache is about to be unloaded.
        invalidateCurrentRequest(forceCancel = true)
        enqueue {
            dropModel()
            modelAccess.close()
            if (ModelRuntime.owner === this) {
                ModelRuntime.owner = null
                ModelRuntime.cancel = null
                ModelRuntime.drop = null
                ModelRuntime.stopChat = null
                ModelRuntime.stateChanged = null
            }
        }
        super.onDestroy()
    }

    private val binder = object : IAssistantService.Stub() {

        override fun getEngineState(): Int = engineState()

        override fun observeState(callback: IAssistantCallback?) {
            if (callback == null) return
            synchronized(observerLock) {
                stateObservers.register(callback)
                runCatching { callback.onStateChanged(engineState()) }
            }
        }

        override fun removeStateObserver(callback: IAssistantCallback?) {
            if (callback != null) synchronized(observerLock) { stateObservers.unregister(callback) }
        }

        override fun cancel() {
            pendingCallback = null
            invalidateCurrentRequest(forceCancel = false)
        }

        override fun forget() {
            pendingCallback = null
            invalidateCurrentRequest(forceCancel = false)
            enqueue {
                val current = engine ?: return@enqueue
                if (destroying || !ModelRuntime.prepare() || selectionChangePending.get()) return@enqueue
                if (session?.canForget() == true) {
                    ToolRequests.resetHandles()
                    scheduleIdleUnload()
                    return@enqueue
                }
                session?.reset()
                current.reset()
                if (destroying) return@enqueue
                // Clearing the conversation should not also cost a re-prefill
                runCatching { session?.warmUp() }.onFailure { dropModel() }
                scheduleIdleUnload()
            }
        }

        override fun prewarm() {
            mainHandler.removeCallbacks(unloadWhenIdle)
            enqueue {
                try {
                    if (destroying || !ModelRuntime.prepare()) return@enqueue
                    val current = obtainEngine() ?: return@enqueue
                    if (current.isLoaded) return@enqueue
                    state = IAssistantService.STATE_LOADING
                    if (!current.load() || destroying || ModelRuntime.stopping || selectionChangePending.get()) {
                        dropModel()
                        return@enqueue
                    }
                    session?.warmUp()
                    state = IAssistantService.STATE_READY
                } catch (_: Throwable) {
                    Log.w(TAG, "Warm-up unavailable")
                    dropModel()
                } finally {
                    scheduleIdleUnload()
                }
            }
        }

        override fun ask(query: String?, callback: IAssistantCallback?) {
            if (callback == null) return
            val requestedAt = SystemClock.elapsedRealtime()
            val request = AssistantRequestCodec.decode(query.orEmpty())
            val perf = TabitiPerf.Request(request.source, requestedAt)
            if (request.query.isBlank()) {
                perf.log()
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

            enqueue {
                TabitiPerf.start(perf)
                try {
                    if (requestId != requestCounter.get()) return@enqueue
                    if (!ModelRuntime.prepare()) {
                        callback.reportError(IAssistantService.ERROR_UNAVAILABLE, "Model unavailable")
                        return@enqueue
                    }
                    ToolRequests.begin(request.query, request.screenOrigin, request.captureId, request.source) {
                        requestId == requestCounter.get() && !destroying && !ModelRuntime.stopping
                    }
                    val capture = NoteCapture.parse(request.query)
                    if (capture != null) {
                        perf.path = "note"
                        val result = ToolRequests.invoke(true) {
                            perf.toolCalls++
                            NotesTool(this@AssistantService).capture(capture)
                        }
                        runCatching { callback.onAnswer(result.payload.optString("error"), true,
                            result.action, result.actionLabel, result.autoRun, false) }
                        return@enqueue
                    }
                    if (request.query.length > 512) {
                        callback.onAnswer(getString(R.string.tools_input_too_long), true, null, null, false, false)
                        return@enqueue
                    }
                    if (!ModelRuntime.prepare()) {
                        callback.reportError(IAssistantService.ERROR_UNAVAILABLE, "Model unavailable")
                        return@enqueue
                    }
                    val command = FastCommandParser.parse(request.query)
                    if (command != null && request.toolsAllowed) {
                        val reply = FastCommandRunner(this@AssistantService).run(command)
                        if (reply != null) {
                            perf.path = command.family.path
                            if (requestId == requestCounter.get() && !destroying && !ModelRuntime.stopping) {
                                runCatching {
                                    callback.onAnswer(reply.text, !reply.result.payload.has("error"),
                                        reply.result.action, reply.result.actionLabel, reply.result.autoRun,
                                        reply.result.quiet)
                                }
                            }
                            return@enqueue
                        }
                    }
                    val current = TabitiPerf.acquire { obtainEngine() }
                    if (current == null) {
                        callback.reportError(modelUnavailableCode(), "Model unavailable")
                        return@enqueue
                    }
                    current.recordPerformance()
                    serve(requestId, request, current, callback, requestedAt)
                } catch (failure: Throwable) {
                    if (failure is EngineFailure) dropModel()
                    callback.reportError(IAssistantService.ERROR_UNAVAILABLE, "Model unavailable")
                } finally {
                    synchronized(requestStateLock) {
                        if (requestId == requestCounter.get()) pendingCallback = null
                    }
                    scheduleIdleUnload()
                    TabitiPerf.finish(perf)
                }
            }
        }
    }

    private fun modelUnavailableCode(): Int {
        val catalog = modelAccess.catalog ?: return IAssistantService.ERROR_MODEL_REPAIR
        val id = modelAccess.selectedChatModelId() ?: catalog.recommendedChat
        return when (modelAccess.state(id)) {
            IModelStore.ABSENT, IModelStore.DOWNLOADING, IModelStore.IMPORTING, IModelStore.VERIFYING ->
                IAssistantService.ERROR_MODEL_MISSING
            IModelStore.CORRUPT, IModelStore.INCOMPATIBLE -> IAssistantService.ERROR_MODEL_REPAIR
            else -> IAssistantService.ERROR_UNAVAILABLE
        }
    }

    private fun obtainEngine(): LlamaEngine? {
        if (destroying || ModelRuntime.stopping || selectionChangePending.get()) return null
        val selectedId = modelAccess.selectedChatModelId()
        val repack = apps.mosaicos.tabiti.tools.ToolSettings.fasterAnswers(this)
        engine?.let {
            if (selectedId == loadedChatModelId && it.repackRequested == repack &&
                !selectionChangePending.get()) return it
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
        val created = LlamaEngine(this, verified, File(storage.noBackupFilesDir, "warmstate"), repack)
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
        val current = engine
        engine = null
        loadedChatModelId = null
        try { current?.unload() } finally { state = IAssistantService.STATE_UNAVAILABLE }
    }

    private fun serve(
        requestId: Long,
        request: AssistantRequest,
        engine: LlamaEngine,
        callback: IAssistantCallback,
        requestedAt: Long,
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
            var lastPreview = ""
            var lastPreviewAt = 0L
            var firstVisible = true
            val isActive = { requestId == requestCounter.get() && !destroying && !ModelRuntime.stopping }
            val preview: (String) -> Unit = { text ->
                val now = SystemClock.elapsedRealtime()
                if (isActive() && text != lastPreview &&
                    (text.isEmpty() || now - lastPreviewAt >= 50L)) {
                    lastPreview = text
                    lastPreviewAt = now
                    if (firstVisible && text.isNotEmpty()) {
                        firstVisible = false
                        Log.i(TAG, "First visible text uid=${Process.myUid()} ms=${now - requestedAt}")
                    }
                    runCatching { callback.onPartialAnswer(text) }
                }
            }
            val answer = activeSession.run(request, isActive, preview)
            if (requestId != requestCounter.get()) return
            if (answer.text.isEmpty() && answer.action == null && !answer.quiet) {
                callback.reportError(IAssistantService.ERROR_INTERNAL, "No answer produced")
            } else {
                runCatching {
                    callback.onToken(answer.text)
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
            if (error is ContextFullException) {
                // The model is healthy; only this conversation ran out of room, so start a clean one.
                runCatching {
                    activeSession.reset()
                    engine.reset()
                    activeSession.warmUp()
                }.onFailure { dropModel() }
            } else if (error is EngineFailure) {
                dropModel()
            }
            if (requestId == requestCounter.get()) {
                val code = if (error is ContextFullException) IAssistantService.ERROR_CONTEXT_FULL
                    else IAssistantService.ERROR_UNAVAILABLE
                callback.reportError(code, "Generation failed")
            }
        } finally {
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
            if (requestId != requestCounter.get() || destroying || ModelRuntime.stopping ||
                selectionChangePending.get()) {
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
            ToolRequests.invalidate()
            if (forceCancel) {
                engine?.cancelAll()
            } else if (servingUserRequest) {
                engine?.cancel()
            }
            requestId
        }

    private fun scheduleIdleUnload() {
        mainHandler.removeCallbacks(unloadWhenIdle)
        if (!destroying) {
            val delay = if (screenOff && !hasBoundClients) 60_000L else IDLE_UNLOAD_MILLIS
            mainHandler.postDelayed(unloadWhenIdle, delay)
        }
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
