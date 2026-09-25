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
package apps.mosaicos.timty.ui

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.TextView
import apps.mosaicos.timty.R
import apps.mosaicos.timty.engine.ModelAccess
import app.mosaicos.models.IModelStore
import java.util.concurrent.Executors

internal class OfflineModelStatus(
    context: Context,
    private val label: TextView,
    private val onReadyChanged: (Boolean, Boolean) -> Unit,
) : AutoCloseable {
    private val access = ModelAccess(context)
    private val worker = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var closed = false
    private var refreshing = false
    private val refresh = object : Runnable {
        override fun run() {
            if (closed || refreshing) return
            refreshing = true
            worker.execute {
                val id = access.selectedChatModelId() ?: access.catalog?.recommendedChat
                val state = if (id == null) IModelStore.INCOMPATIBLE else access.state(id)
                val speechReady = access.state("speech-en") == IModelStore.READY
                val resource = when (state) {
                    IModelStore.ABSENT -> R.string.assistant_model_absent
                    IModelStore.DOWNLOADING -> R.string.assistant_model_downloading
                    IModelStore.IMPORTING, IModelStore.VERIFYING -> R.string.assistant_model_verifying
                    IModelStore.INCOMPATIBLE -> R.string.assistant_model_incompatible
                    IModelStore.CORRUPT -> R.string.assistant_model_corrupt
                    IModelStore.READY -> R.string.assistant_model_ready
                    else -> R.string.assistant_model_unavailable
                }
                handler.post {
                    refreshing = false
                    if (!closed) {
                        label.setText(resource)
                        onReadyChanged(state == IModelStore.READY, speechReady)
                        handler.postDelayed(this, 2000)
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
        closed = true
        handler.removeCallbacksAndMessages(null)
        worker.execute { access.close() }
        worker.shutdown()
    }
}
