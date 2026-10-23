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

import android.app.Activity
import android.content.Intent
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import apps.mosaicos.tabiti.R
import apps.mosaicos.tabiti.tools.NativeEffect
import apps.mosaicos.tabiti.tools.NativeResult
import apps.mosaicos.tabiti.tools.ToolRequests
import apps.mosaicos.tabiti.tools.RequestLanguage

class NativeToolActivity : Activity() {
    private var effect: NativeEffect? = null
    private var committing = false
    private var statusSpeaker: OfflineSpeaker? = null
    private lateinit var content: LinearLayout
    private val handler = Handler(Looper.getMainLooper())
    private val checkActive = object : Runnable {
        override fun run() {
            val active = effect
            if (active == null || !ToolRequests.validEffect(active)) finish()
            else handler.postDelayed(this, 500L)
        }
    }

    override fun attachBaseContext(base: Context) {
        val language = ToolRequests.ticket()?.language
        super.attachBaseContext(if (language == null) base else RequestLanguage.context(base, language))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val pending = if (savedInstanceState == null) {
            ToolRequests.take(intent.getStringExtra(ToolRequests.EXTRA_TOKEN).orEmpty())
        } else null
        if (pending == null) {
            show(NativeResult.Status(getString(R.string.tools_expired)))
            return
        }
        effect = pending
        if (ToolRequests.automatic(pending) && pending.choices.size == 1) {
            commit(pending, pending.choices.single().handle)
        } else show(NativeResult.Pick(pending))
        if (!isFinishing) handler.post(checkActive)
    }

    private fun sheet(title: String, subtitle: String? = null) {
        if (!::content.isInitialized) {
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window.setDimAmount(0.32f)
            setContentView(R.layout.activity_native_tool)
            content = findViewById(R.id.native_content)
            findViewById<View>(R.id.native_root).setOnClickListener { finish() }
            findViewById<View>(R.id.native_cancel).setOnClickListener { finish() }
        }
        content.removeAllViews()
        findViewById<TextView>(R.id.native_title).text = title
        findViewById<TextView>(R.id.native_subtitle).apply {
            text = subtitle
            visibility = if (subtitle == null) View.GONE else View.VISIBLE
        }
        findViewById<View>(R.id.native_status).visibility = View.GONE
    }

    private fun commit(pending: NativeEffect, handle: String, tapped: Boolean = false) {
        committing = true
        sheet(pending.title, pending.subtitle)
        ToolRequests.commitAsync(pending, handle, this, tapped) { result ->
            committing = false
            if (!isFinishing && ToolRequests.validEffect(pending)) show(result) else finish()
        }
    }

    private fun show(result: NativeResult) {
        when (result) {
            is NativeResult.Prepared -> finish()
            is NativeResult.Status -> {
                if (result.dispatched) {
                    if (callingActivity != null) {
                        setResult(RESULT_OK, Intent()
                            .putExtra(ToolRequests.EXTRA_STATUS, result.text)
                            .putExtra(ToolRequests.EXTRA_TOKEN, intent.getStringExtra(ToolRequests.EXTRA_TOKEN)))
                    } else Toast.makeText(this, result.text, Toast.LENGTH_SHORT).show()
                    finish()
                    return
                }
                sheet(effect?.title ?: getString(R.string.app_name))
                findViewById<TextView>(R.id.native_status).apply {
                    text = result.text
                    visibility = View.VISIBLE
                }
                speakStatus(result.text)
            }
            is NativeResult.Pick -> {
                effect = result.effect
                sheet(result.effect.title, result.effect.subtitle)
                result.effect.choices.forEach { choice ->
                    val row = if (result.effect.choices.size == 1 && choice.detail == null) {
                        (layoutInflater.inflate(R.layout.item_native_action, content, false) as Button)
                            .apply { text = choice.label }
                    } else {
                        layoutInflater.inflate(R.layout.item_native_choice, content, false).apply {
                            findViewById<TextView>(R.id.native_choice_name).text = choice.label
                            findViewById<TextView>(R.id.native_choice_detail).apply {
                                text = choice.detail
                                visibility = if (choice.detail == null) View.GONE else View.VISIBLE
                            }
                            findViewById<TextView>(R.id.native_choice_digits).apply {
                                text = choice.digits
                                visibility = if (choice.digits == null) View.GONE else View.VISIBLE
                            }
                        }
                    }
                    // A tap is the only confirmation for screen-derived effects, so overlaid taps are refused.
                    row.filterTouchesWhenObscured = true
                    row.setOnClickListener {
                        it.isEnabled = false
                        commit(result.effect, choice.handle, true)
                    }
                    content.addView(row)
                }
            }
        }
    }

    private fun output(): OfflineSpeaker = statusSpeaker ?: OfflineSpeaker(this, {
        !isFinishing && effect?.let { ToolRequests.validEffect(it) } == true
    }).also { statusSpeaker = it }

    private fun speakStatus(text: String) {
        val request = effect?.request ?: return
        if (text.isBlank() || request.source != "voice" || !request.trust.automatic) return
        val output = output()
        output.prepare { ready ->
            if (ready && output.hasLanguage(request.language)) {
                output.readParts(listOf(SpeechPart(text, request.language)), request.language)
            }
        }
    }

    override fun onPause() {
        if (committing) effect?.let { ToolRequests.cancel(it) }
        statusSpeaker?.close()
        statusSpeaker = null
        if (::content.isInitialized) content.removeAllViews()
        finish()
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        statusSpeaker?.close()
        effect = null
        super.onDestroy()
    }
}
