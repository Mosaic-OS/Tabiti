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
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Binder
import android.os.IBinder
import app.mosaicos.models.IModelConsumer
import app.mosaicos.models.IModelStopped

class ModelControlService : Service() {
    override fun onBind(intent: Intent?): IBinder = object : IModelConsumer.Stub() {
        override fun stopModel(modelId: String, callback: IModelStopped) {
            val store = packageManager.getApplicationInfo(ModelAccess.STORE, 0)
            if (Binder.getCallingUid() != store.uid || store.flags and ApplicationInfo.FLAG_SYSTEM == 0 ||
                runCatching {
                    ModelAccess.cachedCatalog?.models?.none { it.id == modelId } != false
                }.getOrDefault(true)
            ) {
                throw SecurityException("Model control caller rejected")
            }
            val completed: (Boolean) -> Unit = { success -> runCatching { callback.onStopped(success) }; Unit }
            when (ModelAccess.cachedCatalog?.get(modelId)?.kind) {
                "speech" -> apps.mosaicos.tabiti.voice.SpeechRuntime.stop(modelId, completed)
                "chat" -> ModelRuntime.stopChat?.invoke(modelId, completed) ?: completed(true)
                else -> completed(true)
            }
        }
    }
}
