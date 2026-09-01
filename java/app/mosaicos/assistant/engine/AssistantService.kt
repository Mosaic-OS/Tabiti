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

import android.app.Service
import android.content.ComponentCallbacks2
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.RemoteException
import android.os.SystemClock
import android.util.Log
import app.mosaicos.assistant.IAssistantCallback
import app.mosaicos.assistant.IAssistantService
import app.mosaicos.assistant.bubble.AssistantBubbleManager
import app.mosaicos.assistant.tools.AppCatalog
import app.mosaicos.assistant.tools.CalculateTool
import app.mosaicos.assistant.tools.CalendarEventScope
import app.mosaicos.assistant.tools.ConvertUnitsTool
import app.mosaicos.assistant.tools.CreateEventTool
import app.mosaicos.assistant.tools.FindAppsTool
import app.mosaicos.assistant.tools.FindEventsTool
import app.mosaicos.assistant.tools.OpenEventTool
import app.mosaicos.assistant.tools.NavigateTool
import app.mosaicos.assistant.tools.OpenAppTool
import app.mosaicos.assistant.tools.OpenSettingsTool
import app.mosaicos.assistant.tools.SetAlarmTool
import app.mosaicos.assistant.tools.SetFeatureTool
import app.mosaicos.assistant.tools.SetTimerTool
import app.mosaicos.assistant.tools.TimeTool
import app.mosaicos.assistant.tools.ToolRegistry
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

private const val TAG = "AssistantService"

class AssistantService : Service() {

    private lateinit var inference: ExecutorService
    private val mainHandler = Handler(Looper.getMainLooper())
    private val requestCounter = AtomicLong()
    private val requestStateLock = Any()

    private var engine: LlamaEngine? = null
    private var session: AssistantSession? = null
    private var modelPrefetcher: ModelPrefetcher? = null
    private lateinit var registry: ToolRegistry

    @Volatile
    private var state = IAssistantService.STATE_UNAVAILABLE

    @Volatile
    private var servingUserRequest = false

    @Volatile
    private var destroying = false

    private val unloadWhenIdle = Runnable {
        if (destroying) return@Runnable
        modelPrefetcher?.cancel()
        inference.execute {
            // The KV cache dies with the model, so the transcript has to start over too
            session?.reset()
            engine?.unload()
            if (state != IAssistantService.STATE_UNAVAILABLE) {
                state = IAssistantService.STATE_IDLE
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        inference = Executors.newSingleThreadExecutor { runnable ->
            Thread({
                Process.setThreadPriority(Process.THREAD_PRIORITY_FOREGROUND)
                runnable.run()
            }, "mosaic-inference")
        }

        val modelFile = ModelLocator.find()
        val catalog = AppCatalog(this)
        val calendarScope = CalendarEventScope()
        registry = ToolRegistry(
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
            modelLabel = modelFile?.let { ModelLocator.readableName(it.name) },
        )

        if (modelFile == null) {
            Log.w(TAG, "No model present; the assistant will report itself unavailable")
        } else {
            val created = LlamaEngine(modelFile, File(filesDir, "warmstate"))
            engine = created
            session = AssistantSession(created, registry)
            modelPrefetcher = ModelPrefetcher(modelFile)
            state = IAssistantService.STATE_IDLE
        }
        ensureRuntimePermissions()
        AssistantBubbleManager.updateForSelection(this)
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
        modelPrefetcher?.close()
        inference.execute { engine?.unload() }
        inference.shutdown()
        super.onDestroy()
    }

    private val binder = object : IAssistantService.Stub() {

        override fun getEngineState(): Int = state

        override fun cancel() {
            invalidateCurrentRequest(forceCancel = false)
        }

        override fun forget() {
            invalidateCurrentRequest(forceCancel = true)
            val current = engine ?: return
            inference.execute {
                if (destroying) return@execute
                session?.reset()
                current.reset()
                if (destroying) return@execute
                // Clearing the conversation should not also cost a re-prefill
                session?.warmUp()
            }
        }

        override fun prewarm() {
            val current = engine ?: return
            val prewarmStarted = SystemClock.elapsedRealtime()
            modelPrefetcher?.start()
            mainHandler.removeCallbacks(unloadWhenIdle)
            scheduleIdleUnload()
            if (current.isLoaded) return
            inference.execute {
                if (destroying) return@execute
                if (current.isLoaded) {
                    Log.i(
                        TAG,
                        "Engine ready ${SystemClock.elapsedRealtime() - prewarmStarted} ms after prewarm"
                    )
                    return@execute
                }
                state = IAssistantService.STATE_LOADING
                if (current.load()) {
                    if (destroying) {
                        current.unload()
                        state = IAssistantService.STATE_UNAVAILABLE
                        return@execute
                    }
                    session?.warmUp()
                    state = IAssistantService.STATE_READY
                    Log.i(
                        TAG,
                        "Engine ready ${SystemClock.elapsedRealtime() - prewarmStarted} ms after prewarm"
                    )
                } else {
                    state = IAssistantService.STATE_IDLE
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

            val current = engine
            if (current == null) {
                callback.reportError(IAssistantService.ERROR_UNAVAILABLE, "No model installed")
                return
            }

            // A newer question invalidates the previous request but only interrupts the answer
            val requestId = invalidateCurrentRequest(forceCancel = false)
            mainHandler.removeCallbacks(unloadWhenIdle)

            inference.execute {
                serve(requestId, request.copy(query = text), current, callback)
            }
        }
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
                state = IAssistantService.STATE_IDLE
                callback.reportError(IAssistantService.ERROR_LOAD_FAILED, "Model failed to load")
                return
            }
            if (destroying) {
                engine.unload()
                state = IAssistantService.STATE_UNAVAILABLE
                callback.reportError(IAssistantService.ERROR_UNAVAILABLE, "Assistant stopped")
                return
            }
            session?.warmUp()
        }

        val activeSession = session ?: return
        if (!beginServingUserRequest(requestId, engine)) {
            if (!destroying) {
                state = if (engine.isLoaded) {
                    IAssistantService.STATE_READY
                } else {
                    IAssistantService.STATE_IDLE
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
            session?.reset()
            if (requestId == requestCounter.get()) {
                callback.reportError(IAssistantService.ERROR_INTERNAL, "Generation failed")
            }
        } finally {
            if (request.screenContext != null) {
                runCatching {
                    activeSession.reset()
                    engine.reset()
                    if (!destroying) activeSession.warmUp()
                }.onFailure {
                    Log.w(TAG, "Could not restore clean assistant state")
                    runCatching { activeSession.reset() }
                    runCatching { engine.unload() }
                }
            }
            finishServingUserRequest()
            if (!destroying) {
                state = if (engine.isLoaded) {
                    IAssistantService.STATE_READY
                } else {
                    IAssistantService.STATE_IDLE
                }
                scheduleIdleUnload()
            }
        }
    }

    private fun beginServingUserRequest(requestId: Long, engine: LlamaEngine): Boolean =
        synchronized(requestStateLock) {
            if (requestId != requestCounter.get() || destroying) {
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
