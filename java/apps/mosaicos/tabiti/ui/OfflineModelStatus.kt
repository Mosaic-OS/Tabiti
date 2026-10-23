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
package apps.mosaicos.tabiti.ui

import android.content.Context
import android.os.Handler
import android.os.Looper
import apps.mosaicos.tabiti.engine.ModelAccess
import app.mosaicos.models.IModelStore
import java.util.concurrent.Executors

internal data class ModelSetupState(
    val chatState: Int,
    val chatId: String?,
    val recommendedChat: String?,
    val speechReady: Boolean,
    val language: String,
) {
    val chatReady: Boolean get() = chatState == IModelStore.READY
    val recommendedSpeech: String get() = "speech-en"
}

internal class OfflineModelStatus(
    private val context: Context,
    private val onReadyChanged: (ModelSetupState) -> Unit,
) : AutoCloseable {
    private val access = ModelAccess(context,
        onChatModelChanged = { handler.post { refreshNow() } },
        onLost = { handler.post { refreshNow() } })
    private val chatFailures = StatusFailures()
    private val speechFailures = StatusFailures()
    private var previous: ModelSetupState? = null
    private val worker = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var closed = false
    private var refreshing = false
    private var refreshPending = false
    private val refresh = object : Runnable {
        override fun run() {
            if (closed) return
            if (refreshing) { refreshPending = true; return }
            refreshing = true
            worker.execute {
                val id = access.selectedChatModelId() ?: access.catalog?.recommendedChat
                val state = if (id == null) IModelStore.INCOMPATIBLE else access.state(id)
                val language = "en"
                val speechId = access.selectedSpeechModelId(language)
                val speechReady = speechId != null
                val chatUnavailable = chatFailures.unavailable(state == IModelStore.READY)
                val speechUnavailable = speechFailures.unavailable(speechReady)
                val last = previous
                val stableChat = if (last?.chatReady == true && !chatUnavailable &&
                    state != IModelStore.READY) last.chatState else state
                val stableSpeech = speechReady || (last?.speechReady == true && last.language == language &&
                    !speechUnavailable)
                val snapshot = ModelSetupState(stableChat, id, access.catalog?.recommendedChat, stableSpeech, language)
                previous = snapshot
                handler.post {
                    refreshing = false
                    if (!closed) {
                        onReadyChanged(snapshot)
                        if (refreshPending) {
                            refreshPending = false
                            handler.post(this)
                        } else if (state != IModelStore.READY || !speechReady) handler.postDelayed(this, 2000)
                    }
                }
            }
        }
    }

    init { handler.post(refresh) }

    fun refreshNow() {
        handler.removeCallbacks(refresh)
        refresh.run()
    }

    override fun close() {
        if (closed) return
        closed = true
        handler.removeCallbacksAndMessages(null)
        worker.execute { access.close() }
        worker.shutdown()
    }
}
