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
package apps.mosaicos.tabiti.tools

import android.Manifest
import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Process
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.UserManager
import apps.mosaicos.tabiti.R
import apps.mosaicos.tabiti.ui.NativeToolActivity
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.Executors

internal data class RequestTicket(
    val id: String,
    val captureId: String,
    val source: String,
    val original: String,
    val trust: RequestTrust,
    val language: String,
    val profile: Int,
    val permissions: List<Int>,
    val expires: Long,
    val isActive: () -> Boolean,
)

internal data class NativeChoice(
    val label: String,
    val detail: String? = null,
    val digits: String? = null,
    val prepare: ((Activity) -> NativeResult)? = null,
    val run: (Activity) -> NativeResult = { error("Preparation required") },
) {
    val handle: String = UUID.randomUUID().toString()
}

internal data class NativeEffect(
    val request: RequestTicket,
    val title: String,
    val choices: List<NativeChoice>,
    val automatic: Boolean,
    val trustedOnly: Boolean,
    val subtitle: String? = null,
    val stamp: String = ToolRequests.stamp(),
    val id: String = UUID.randomUUID().toString(),
)

internal class NativePrepared(
    val workerCommit: Boolean = false,
    val close: () -> Unit = {},
    val commit: () -> NativeResult,
)

internal sealed class NativeResult {
    data class Prepared(val value: NativePrepared) : NativeResult()
    data class Status(val text: String, val dispatched: Boolean = false) : NativeResult()
    data class Pick(val effect: NativeEffect) : NativeResult()
}

internal object ToolRequests {
    const val EXTRA_TOKEN = "apps.mosaicos.tabiti.NATIVE_EFFECT"
    const val EXTRA_VOICE = "apps.mosaicos.tabiti.VOICE_RESULT"
    const val EXTRA_STATUS = "apps.mosaicos.tabiti.NATIVE_STATUS"
    private lateinit var context: Context
    private var current: RequestTicket? = null
    private val pending = mutableMapOf<String, NativeEffect>()
    private val usedChoices = mutableSetOf<String>()
    private val usedEffects = mutableSetOf<String>()
    private var generation = 0L
    private val expiryHandler = Handler(Looper.getMainLooper())
    private var expiry: Runnable? = null
    private var effectAttempted = false
    private val confirmedTicket = ThreadLocal<RequestTicket>()
    private data class Invocation(val request: RequestTicket, val stamp: String)
    private val invocation = ThreadLocal<Invocation>()
    private val effects = Executors.newSingleThreadExecutor { task -> Thread(task, "NativeToolWork") }
    @Volatile var permissionTrackingReady = false
    private val permissions = arrayOf(Manifest.permission.READ_CONTACTS,
        Manifest.permission.CALL_PHONE, Manifest.permission.READ_CALENDAR)

    @Synchronized fun initialize(value: Context) {
        if (::context.isInitialized) return
        context = value.applicationContext
    }

    @Synchronized fun begin(
        original: String,
        screenOrigin: Boolean,
        captureId: String,
        source: String,
        active: () -> Boolean,
    ) {
        invalidate()
        current = RequestTicket(UUID.randomUUID().toString(), captureId, source, original,
            RequestTrust(screenOrigin),
            if (source == "voice") "en" else RequestLanguage.system(context),
            Process.myUid(), permissionState(), SystemClock.elapsedRealtime() + 180_000L, active)
        val ticket = current
        expiry = Runnable { synchronized(this) { if (current?.id == ticket?.id) invalidate() } }
        expiryHandler.postDelayed(checkNotNull(expiry), 180_000L)
    }

    // The command runs outside the lock because contact queries must not stall the main thread.
    fun <T : Any> fastPath(language: String, block: () -> T?): T? {
        val (request, trusted) = synchronized(this) {
            val request = current ?: return null
            if (!valid(request, false)) return null
            val trusted = request.copy(trust = request.trust.fastPath(), language = language)
            current = trusted
            request to trusted
        }
        var accepted = false
        return try { block().also { accepted = it != null } } finally {
            synchronized(this) {
                if (!accepted && current === trusted) {
                    current = request
                    resetHandles()
                }
            }
        }
    }

    @Synchronized fun modelPath(transcriptHasScreenText: Boolean) {
        current = current?.let { it.copy(trust = it.trust.modelPath(transcriptHasScreenText)) }
    }

    @Synchronized fun invalidate() {
        current = null
        expiry?.let { expiryHandler.removeCallbacks(it) }
        expiry = null
        effectAttempted = false
        resetHandles()
    }

    @Synchronized fun cancel(effect: NativeEffect) {
        if (validEffect(effect)) resetHandles()
    }

    @Synchronized fun resetHandles() {
        generation++
        pending.clear()
        usedChoices.clear()
        usedEffects.clear()
    }

    private fun currentStamp(): String = "${current?.id}:$generation"
    @Synchronized fun stamp(): String = invocation.get()?.stamp ?: currentStamp()
    @Synchronized fun markEffectAttempted() { effectAttempted = true }
    @Synchronized fun hasPriorEffect(): Boolean = effectAttempted
    @Synchronized fun ticket(): RequestTicket? = (invocation.get()?.request ?: current)?.takeIf { valid(it, false) }

    @Synchronized fun valid(ticket: RequestTicket, trustedOnly: Boolean = true): Boolean =
        permissionTrackingReady && current === ticket &&
            (invocation.get()?.let { it.request === ticket && it.stamp == currentStamp() } != false) &&
            ticket.isActive() && ticket.profile == Process.myUid() &&
            SystemClock.elapsedRealtime() < ticket.expires &&
            ticket.permissions == permissionState() &&
            (!trustedOnly || ticket.trust.automatic || confirmedTicket.get() === ticket) &&
            context.getSystemService(UserManager::class.java)?.isUserUnlocked == true &&
            context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false

    fun invoke(trustedOnly: Boolean, block: () -> ToolResult): ToolResult {
        val scope = synchronized(this) {
            val request = current ?: return unavailable()
            if (!valid(request, trustedOnly)) return unavailable()
            Invocation(request, currentStamp())
        }
        val previous = invocation.get()
        invocation.set(scope)
        return try {
            val result = block()
            synchronized(this) {
                if (valid(scope.request, trustedOnly) && scope.stamp == currentStamp()) result else unavailable()
            }
        } finally { invocation.set(previous) }
    }

    @Synchronized fun <T> perform(ticket: RequestTicket, block: () -> T): T {
        check(valid(ticket))
        return block()
    }

    @Synchronized fun offer(effect: NativeEffect, state: ToolState = ToolState.PENDING_EFFECT): ToolResult {
        if (!validEffect(effect) || effect.choices.isEmpty()) return unavailable()
        val token = UUID.randomUUID().toString()
        pending[token] = effect
        return ToolResult(JSONObject().put("status", "native_ui_pending"),
            Intent(context, NativeToolActivity::class.java).putExtra(EXTRA_TOKEN, token)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), effect.title, state = state)
    }

    fun action(title: String, trustedOnly: Boolean = true,
        state: ToolState = ToolState.PENDING_EFFECT,
        prepare: ((Activity) -> NativeResult)? = null, block: (Activity) -> NativeResult = {
            error("Preparation required")
        }): ToolResult {
        val request = ticket() ?: return unavailable()
        return offer(NativeEffect(request, title, listOf(NativeChoice(title, prepare = prepare, run = block)),
            true, trustedOnly), state)
    }

    fun wrap(result: ToolResult, trustedOnly: Boolean): ToolResult {
        val intent = result.action ?: return result
        if (intent.hasExtra(EXTRA_TOKEN)) return result
        val title = result.actionLabel ?: context.getString(R.string.assistant_open)
        val request = ticket() ?: return unavailable()
        val choice = NativeChoice(title) { activity ->
            activity.startActivity(intent)
            NativeResult.Status(activity.getString(R.string.tools_handoff), dispatched = true)
        }
        val offered = offer(NativeEffect(request, title, listOf(choice), result.autoRun, trustedOnly), result.state)
        return if (offered.action == null || result.state != ToolState.PERMISSION_REQUIRED) offered
            else offered.copy(payload = result.payload, autoRun = false)
    }

    @Synchronized fun take(token: String): NativeEffect? = pending.remove(token)?.takeIf {
        validEffect(it)
    }

    @Synchronized fun validEffect(effect: NativeEffect): Boolean =
        effect.stamp == currentStamp() && valid(effect.request, false)

    fun automatic(effect: NativeEffect): Boolean =
        effect.request.trust.canRunAutomatically(effect.automatic)

    private fun reserve(effect: NativeEffect, handle: String, choiceTapped: Boolean): NativeChoice? {
        val choice = effect.choices.singleOrNull { it.handle == handle }
        if (choice == null || !validEffect(effect) || effect.id in usedEffects ||
            !effect.request.trust.canCommit(effect.automatic, choiceTapped) ||
            !usedChoices.add(handle)) return null
        usedEffects.add(effect.id)
        return choice
    }

    @Synchronized private fun finish(
        effect: NativeEffect, activity: Activity, block: () -> NativeResult,
    ): NativeResult {
        if (!validEffect(effect)) return NativeResult.Status(activity.getString(R.string.tools_expired))
        val previous = confirmedTicket.get()
        confirmedTicket.set(effect.request)
        return try { block() } catch (_: Exception) {
            NativeResult.Status(activity.getString(R.string.tools_unavailable))
        } finally { confirmedTicket.set(previous) }
    }

    @Synchronized fun commit(
        effect: NativeEffect, handle: String, activity: Activity, choiceTapped: Boolean = false,
    ): NativeResult {
        val choice = reserve(effect, handle, choiceTapped)
        if (choice == null || choice.prepare != null) {
            return NativeResult.Status(activity.getString(R.string.tools_expired))
        }
        return finish(effect, activity) { choice.run(activity) }
    }

    fun commitAsync(effect: NativeEffect, handle: String, activity: Activity, choiceTapped: Boolean = false,
        result: (NativeResult) -> Unit) {
        val choice = synchronized(this) { reserve(effect, handle, choiceTapped) }
        if (choice == null) { result(NativeResult.Status(activity.getString(R.string.tools_expired))); return }
        val prepare = choice.prepare
        if (prepare == null) { result(finish(effect, activity) { choice.run(activity) }); return }
        effects.execute {
            invocation.set(Invocation(effect.request, effect.stamp))
            confirmedTicket.set(effect.request)
            val prepared = try {
                if (!validEffect(effect)) NativeResult.Status(activity.getString(R.string.tools_expired))
                else prepare(activity)
            } catch (_: Exception) {
                NativeResult.Status(activity.getString(R.string.tools_unavailable))
            } finally { confirmedTicket.remove(); invocation.remove() }
            val work = (prepared as? NativeResult.Prepared)?.value
            if (work?.workerCommit == true) {
                val completed = try { finish(effect, activity, work.commit) } finally { runCatching(work.close) }
                expiryHandler.post { result(completed) }
            } else expiryHandler.post {
                val completed = try { finish(effect, activity) { work?.commit?.invoke() ?: prepared } }
                    finally { work?.let { runCatching(it.close) } }
                result(completed)
            }
        }
    }

    private fun permissionState(): List<Int> = permissions.map { context.checkSelfPermission(it) }
    fun unavailable(): ToolResult = ToolResult.failure(
        RequestLanguage.context(context, current?.language ?: RequestLanguage.system(context))
            .getString(R.string.tools_unavailable))
}
