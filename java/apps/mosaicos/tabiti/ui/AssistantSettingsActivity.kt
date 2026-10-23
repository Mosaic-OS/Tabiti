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

import android.Manifest
import android.app.Activity
import android.app.KeyguardManager
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import apps.mosaicos.tabiti.R
import apps.mosaicos.tabiti.engine.ModelAccess
import apps.mosaicos.tabiti.permission.CalendarAccessActivity
import apps.mosaicos.tabiti.permission.ContactAccessActivity
import apps.mosaicos.tabiti.tools.ToolSettings
import apps.mosaicos.tabiti.tools.granted

class AssistantSettingsActivity : Activity() {
    private var speech: OfflineSpeaker? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_assistant_settings)
        findViewById<View>(R.id.tool_screen_back).setOnClickListener { finish() }
        onClick(R.id.settings_models) { startActivity(ModelAccess.manageIntent()) }
        onClick(R.id.settings_tts_download) {
            startActivity(ModelAccess.manageIntent("voice-hu-anna", "hu"))
        }
    }

    override fun onResume() {
        super.onResume()
        if (!unlocked()) {
            finish()
            return
        }
        refresh()
        refreshSpeech()
    }

    override fun onPause() {
        speech?.stop()
        super.onPause()
    }

    // A hidden settings screen must not keep the engine processes bound.
    override fun onStop() {
        speech?.close()
        speech = null
        super.onStop()
    }

    override fun onDestroy() {
        speech?.close()
        speech = null
        super.onDestroy()
    }

    private fun refreshSpeech() {
        val output = speech ?: OfflineSpeaker(this, { !isFinishing && unlocked() }).also { speech = it }
        val english = findViewById<TextView>(R.id.settings_tts_english)
        val hungarian = findViewById<TextView>(R.id.settings_tts_hungarian)
        english.setText(R.string.voice_checking)
        hungarian.setText(R.string.voice_checking)
        val download = findViewById<View>(R.id.settings_tts_download)
        download.visibility = View.GONE
        output.prepare(refresh = true) {
            if (speech !== output || isFinishing) return@prepare
            english.text = output.engineLabel("en")?.let { getString(R.string.voice_engine_english, it) }
                ?: output.missingVoice("en")
            val label = output.engineLabel("hu")
            hungarian.text = when {
                output.hasOwnHungarianVoice() -> getString(R.string.voice_engine_hungarian, label)
                output.hungarianModelReady && label != null -> getString(R.string.tts_anna_fallback, label)
                output.hungarianModelReady -> getString(R.string.tts_anna_unavailable)
                label != null -> getString(R.string.voice_hungarian_fallback, label)
                else -> output.missingVoice("hu")
            }
            download.visibility = if (output.hungarianModelReady) View.GONE else View.VISIBLE
        }
    }

    private fun refresh() {
        findViewById<Switch>(R.id.settings_faster_answers).apply {
            setOnCheckedChangeListener(null)
            isChecked = ToolSettings.fasterAnswers(this@AssistantSettingsActivity)
            setOnCheckedChangeListener { _, checked -> save("faster_answers", checked) }
        }
        findViewById<Switch>(R.id.settings_read_answers).apply {
            setOnCheckedChangeListener(null)
            isChecked = ToolSettings.enabled(this@AssistantSettingsActivity, ToolSettings.READ_ANSWERS)
            setOnCheckedChangeListener { _, checked -> save(ToolSettings.READ_ANSWERS, checked) }
        }
        permissionRow(R.id.settings_contacts, false, Manifest.permission.READ_CONTACTS)
        permissionRow(R.id.settings_calls, true, Manifest.permission.CALL_PHONE)
        findViewById<View>(R.id.settings_calendar).apply {
            findViewById<TextView>(R.id.preference_title).setText(R.string.calendar_read_events)
            findViewById<TextView>(R.id.preference_status).setText(
                if (granted(Manifest.permission.READ_CALENDAR)) R.string.tools_granted else R.string.tools_not_granted
            )
        }
        onClick(R.id.settings_calendar) { startActivity(Intent(this, CalendarAccessActivity::class.java)) }
    }

    private fun permissionRow(id: Int, call: Boolean, permission: String) {
        val row = findViewById<View>(id)
        row.findViewById<TextView>(R.id.preference_title).setText(
            if (call) R.string.contacts_call_permission else R.string.contacts_read_permission
        )
        row.findViewById<TextView>(R.id.preference_status).setText(when {
            !granted(permission) -> R.string.tools_not_granted
            !ToolSettings.enabled(this, ToolSettings.consentKey(call)) -> R.string.tools_consent_needed
            else -> R.string.tools_granted
        })
        onClick(id) {
            startActivity(Intent(this, ContactAccessActivity::class.java)
                .putExtra(ContactAccessActivity.EXTRA_CALL, call))
        }
    }

    private fun save(key: String, value: Any) {
        if (!unlocked()) {
            finish()
            return
        }
        runCatching { ToolSettings.set(this, key, value) }.onFailure {
            Toast.makeText(this, R.string.tools_unavailable, Toast.LENGTH_SHORT).show()
            refresh()
        }
    }

    private fun onClick(id: Int, action: () -> Unit) {
        findViewById<View>(id).setOnClickListener {
            if (!unlocked()) finish() else runCatching(action).onFailure {
                Toast.makeText(this, R.string.tools_unavailable, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun unlocked(): Boolean =
        getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false
}
