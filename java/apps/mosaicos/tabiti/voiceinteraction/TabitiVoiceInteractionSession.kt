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
package apps.mosaicos.tabiti.voiceinteraction

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.voice.VoiceInteractionSession
import android.util.Log
import apps.mosaicos.tabiti.ui.AssistantActivity
import apps.mosaicos.tabiti.client.AssistantClient

private const val TAG = "TabitiVoiceSession"

internal class TabitiVoiceInteractionSession(context: Context) :
    VoiceInteractionSession(context) {

    private val warmup = AssistantClient(context)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val launchWithoutContext = Runnable {
        if (launched || assistReceived) return@Runnable
        assistReceived = true
        screenContextOutcome = ScreenContextOutcome.TIMED_OUT
        logScreenContext("timeout")
        launchActivityIfReady()
    }

    private var invocationType = INVOCATION_TYPE_UNKNOWN
    private var showReceived = false
    private var assistReceived = false
    private var launched = false
    private var screenText: String? = null
    private var screenContextOutcome = ScreenContextOutcome.NOT_REQUESTED
    private var assistStartedAt = 0L

    override fun onPrepareShow(args: Bundle?, showFlags: Int) {
        setUiEnabled(false)
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        warmup.prewarm()
        invocationType = args?.getInt(INVOCATION_TYPE_KEY, INVOCATION_TYPE_UNKNOWN)
            ?: INVOCATION_TYPE_UNKNOWN
        showReceived = true
        if (showFlags and SHOW_WITH_ASSIST == 0) {
            assistReceived = true
            screenContextOutcome = ScreenContextOutcome.NO_ASSIST_FLAG
            logScreenContext("no_assist_flag")
        } else {
            assistStartedAt = SystemClock.elapsedRealtime()
            mainHandler.postDelayed(launchWithoutContext, ASSIST_TIMEOUT_MILLIS)
        }
        launchActivityIfReady()
    }

    override fun onHandleAssist(state: AssistState) {
        if (launched) {
            Log.w(
                TAG,
                "Screen context path=late_after_launch focused=${state.isFocused} " +
                    "contextPresent=false contextChars=0",
            )
            return
        }
        if (!state.isFocused) {
            Log.i(TAG, "Screen context path=ignored_unfocused contextPresent=false contextChars=0")
            return
        }
        mainHandler.removeCallbacks(launchWithoutContext)
        assistReceived = true
        screenText = null
        val structure = state.assistStructure
        screenContextOutcome = when {
            structure == null ->
                ScreenContextOutcome.NULL_STRUCTURE
            else -> {
                val extracted = try {
                    ScreenTextExtractor.extract(structure)
                } catch (_: Exception) {
                    Log.w(TAG, "Screen context extraction failed")
                    null
                }
                when {
                    extracted == null -> ScreenContextOutcome.EXTRACTION_FAILED
                    extracted.isBlank() -> ScreenContextOutcome.EMPTY_OR_BLOCKED
                    else -> {
                        screenText = extracted
                        ScreenContextOutcome.AVAILABLE
                    }
                }
            }
        }
        logScreenContext("assist_received")
        launchActivityIfReady()
    }

    override fun onHide() {
        mainHandler.removeCallbacks(launchWithoutContext)
        screenText = null
        if (!launched) {
            launched = true
            finish()
        }
    }

    override fun onDestroy() {
        warmup.releasePrewarm()
        mainHandler.removeCallbacks(launchWithoutContext)
        screenText = null
        super.onDestroy()
    }

    private fun launchActivityIfReady() {
        if (launched || !showReceived || !assistReceived) return
        launched = true
        mainHandler.removeCallbacks(launchWithoutContext)
        val token = AssistInvocationHandoff.offer(
            AssistInvocation(invocationType, screenText, screenContextOutcome)
        )
        logScreenContext("launching_activity")
        screenText = null
        val intent = Intent(context, AssistantActivity::class.java)
            .setAction(Intent.ACTION_ASSIST)
            .putExtra(AssistInvocationHandoff.EXTRA_TOKEN, token)
            .putExtra(INVOCATION_TYPE_KEY, invocationType)
        runCatching { startAssistantActivity(intent) }.onFailure {
            Log.e(TAG, "Assistant surface launch failed")
            AssistInvocationHandoff.discard(token, "launch_failed")
        }
        finish()
    }

    private fun logScreenContext(path: String) {
        val elapsed = if (assistStartedAt == 0L) {
            0L
        } else {
            SystemClock.elapsedRealtime() - assistStartedAt
        }
        Log.i(
            TAG,
            "Screen context path=$path outcome=$screenContextOutcome elapsedMs=$elapsed " +
                "contextPresent=${screenText != null} contextChars=${screenText?.length ?: 0}",
        )
    }

    private companion object {
        const val ASSIST_TIMEOUT_MILLIS = 8_000L
        const val INVOCATION_TYPE_KEY = "invocation_type"
        const val INVOCATION_TYPE_UNKNOWN = 0
    }
}
