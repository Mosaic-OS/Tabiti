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

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.os.IBinder
import android.os.ParcelFileDescriptor
import app.mosaicos.models.IChatModelListener
import app.mosaicos.models.IModelLease
import app.mosaicos.models.IModelStore
import app.mosaicos.models.ModelCatalog
import app.mosaicos.models.ModelSpec
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal class VerifiedModel(
    val spec: ModelSpec,
    val descriptor: ParcelFileDescriptor,
    private val store: IModelStore,
    private val lease: IModelLease,
) : AutoCloseable {
    fun corrupt() { runCatching { store.reportCorrupt(spec.id, lease) } }
    override fun close() {
        descriptor.close()
        runCatching { store.releaseModel(spec.id, lease) }
    }
}

internal class ModelAccess(
    context: Context,
    private val onChatModelChanged: ((String?) -> Unit)? = null,
    private val onLost: () -> Unit = {},
) : AutoCloseable {
    private val context = context.applicationContext
    val catalog = runCatching { ModelCatalog.read() }.getOrNull()
    @Volatile private var store: IModelStore? = null
    @Volatile private var connection: ServiceConnection? = null
    private val chatListener = object : IChatModelListener.Stub() {
        override fun onChatModelChanged(modelId: String?) { onChatModelChanged?.invoke(modelId) }
    }
    private var subscribedStore: IModelStore? = null

    private fun connect(): IModelStore? {
        store?.let { return subscribe(it) }
        connection?.let { runCatching { context.unbindService(it) } }
        connection = null
        val app = runCatching { context.packageManager.getApplicationInfo(STORE, 0) }.getOrNull()
            ?: return null
        if (app.flags and ApplicationInfo.FLAG_SYSTEM == 0) return null
        val ready = CountDownLatch(1)
        val created = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                if (connection !== this) return
                store = IModelStore.Stub.asInterface(binder)
                ready.countDown()
            }
            override fun onServiceDisconnected(name: ComponentName) {
                if (connection !== this) return
                store = null
                ready.countDown()
                onLost()
            }
            override fun onNullBinding(name: ComponentName) { ready.countDown() }
            override fun onBindingDied(name: ComponentName) { onServiceDisconnected(name) }
        }
        connection = created
        val bound = runCatching { context.bindService(Intent().setComponent(ComponentName(STORE,
            "app.grapheneos.apps.models.ModelStoreService")), created, Context.BIND_AUTO_CREATE) }
            .getOrDefault(false)
        if (!bound) { connection = null; return null }
        if (!ready.await(5, TimeUnit.SECONDS)) {
            close()
            return null
        }
        return store?.let { subscribe(it) }
    }

    private fun subscribe(connected: IModelStore): IModelStore {
        if (onChatModelChanged != null && subscribedStore !== connected) {
            connected.registerChatModelListener(chatListener)
            subscribedStore = connected
        }
        return connected
    }

    fun selectedChatModelId(): String? = runCatching {
        val id = connect()?.selectedChatModelId ?: return null
        catalog?.models?.firstOrNull { it.id == id && it.kind == "chat" && ModelCatalog.compatible(it) }?.id
    }.getOrNull()

    fun state(id: String): Int = runCatching {
        val spec = catalog?.get(id) ?: return IModelStore.INCOMPATIBLE
        if (!ModelCatalog.compatible(spec)) return IModelStore.INCOMPATIBLE
        connect()?.getState(id) ?: IModelStore.UNAVAILABLE
    }.getOrDefault(IModelStore.UNAVAILABLE)

    fun acquire(id: String): VerifiedModel? {
        val spec = catalog?.get(id) ?: return null
        if (!ModelCatalog.compatible(spec)) return null
        val connected = connect() ?: return null
        val lease = object : IModelLease.Stub() {
            override fun onRevoke() { onLost() }
        }
        val fd = runCatching { connected.openModel(id, lease) }.getOrNull() ?: return null
        return try {
            ModelCatalog.verify(fd, spec)
            VerifiedModel(spec, fd, connected, lease)
        } catch (_: Throwable) {
            runCatching { connected.reportCorrupt(id, lease) }
            fd.close()
            runCatching { connected.releaseModel(id, lease) }
            null
        }
    }

    override fun close() {
        subscribedStore?.let { runCatching { it.unregisterChatModelListener(chatListener) } }
        subscribedStore = null
        val previous = connection
        connection = null
        store = null
        previous?.let { runCatching { context.unbindService(it) } }
    }

    companion object {
        const val STORE = "apps.mosaicos.io"
        fun manageIntent(): Intent = Intent().setComponent(ComponentName(STORE,
            "app.grapheneos.apps.models.OfflineModelsActivity"))
    }
}
