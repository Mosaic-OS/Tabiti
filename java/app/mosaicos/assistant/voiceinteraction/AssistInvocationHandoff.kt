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
package app.mosaicos.assistant.voiceinteraction

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.util.UUID

private const val TAG = "AssistHandoff"

internal enum class ScreenContextOutcome {
    NOT_REQUESTED,
    AVAILABLE,
    NO_ASSIST_FLAG,
    TIMED_OUT,
    NULL_STRUCTURE,
    EMPTY_OR_BLOCKED,
    EXTRACTION_FAILED,
    HANDOFF_MISSED,
}

internal data class AssistInvocation(
    val invocationType: Int,
    val screenText: String?,
    val screenContextOutcome: ScreenContextOutcome,
)

internal object AssistInvocationHandoff {

    const val EXTRA_TOKEN = "app.mosaicos.assistant.extra.ASSIST_INVOCATION_TOKEN"

    private const val UNCLAIMED_LIFETIME_MILLIS = 10_000L
    private val mainHandler = Handler(Looper.getMainLooper())
    private val pending = LinkedHashMap<String, Pending>()

    @Synchronized
    fun offer(invocation: AssistInvocation): String {
        removeExpired(SystemClock.elapsedRealtime())
        val token = UUID.randomUUID().toString()
        pending[token] = Pending(
            invocation,
            SystemClock.elapsedRealtime() + UNCLAIMED_LIFETIME_MILLIS,
        )
        Log.i(
            TAG,
            "Handoff offered outcome=${invocation.screenContextOutcome} " +
                "contextPresent=${invocation.screenText != null} " +
                "contextChars=${invocation.screenText?.length ?: 0} pending=${pending.size}",
        )
        mainHandler.postDelayed({ expire(token) }, UNCLAIMED_LIFETIME_MILLIS)
        return token
    }

    @Synchronized
    fun take(token: String?): AssistInvocation? {
        if (token == null) {
            Log.i(TAG, "Handoff claim path=no_token contextPresent=false contextChars=0")
            return null
        }
        val current = pending.remove(token)
        if (current == null) {
            Log.w(TAG, "Handoff claim path=not_found contextPresent=false contextChars=0")
            return null
        }
        if (SystemClock.elapsedRealtime() > current.expiresAt) {
            logRemoval("expired_on_claim", current)
            return null
        }
        logRemoval("claimed", current)
        return current.invocation
    }

    @Synchronized
    fun discard(token: String, path: String = "discarded") {
        pending.remove(token)?.let { logRemoval(path, it) }
    }

    @Synchronized
    private fun expire(token: String) {
        val current = pending[token] ?: return
        if (SystemClock.elapsedRealtime() >= current.expiresAt) {
            pending.remove(token)
            logRemoval("expired", current)
        }
    }

    private fun removeExpired(now: Long) {
        val iterator = pending.entries.iterator()
        while (iterator.hasNext()) {
            val current = iterator.next().value
            if (now >= current.expiresAt) {
                iterator.remove()
                logRemoval("expired_during_offer", current)
            }
        }
    }

    private fun logRemoval(path: String, pending: Pending) {
        Log.i(
            TAG,
            "Handoff path=$path outcome=${pending.invocation.screenContextOutcome} " +
                "contextPresent=${pending.invocation.screenText != null} " +
                "contextChars=${pending.invocation.screenText?.length ?: 0}",
        )
    }

    private data class Pending(
        val invocation: AssistInvocation,
        val expiresAt: Long,
    )
}
