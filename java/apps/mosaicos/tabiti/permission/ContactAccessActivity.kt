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
package apps.mosaicos.tabiti.permission

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import apps.mosaicos.tabiti.R
import apps.mosaicos.tabiti.tools.ToolSettings
import apps.mosaicos.tabiti.tools.contactAccessAllowed

class ContactAccessActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) { finish(); return }
        val call = intent.getBooleanExtra(EXTRA_CALL, false)
        val permission = if (call) Manifest.permission.CALL_PHONE else Manifest.permission.READ_CONTACTS
        if (contactAccessAllowed(call)) { finish(); return }
        setContentView(R.layout.activity_native_tool)
        findViewById<TextView>(R.id.native_title).setText(
            if (call) R.string.contacts_call_permission else R.string.contacts_read_permission
        )
        findViewById<TextView>(R.id.native_status).apply {
            setText(if (call) R.string.contacts_call_consent else R.string.contacts_read_consent)
            visibility = View.VISIBLE
        }
        val content = findViewById<LinearLayout>(R.id.native_content)
        val allow = layoutInflater.inflate(R.layout.item_native_action, content, false) as Button
        allow.setOnClickListener {
            allow.isEnabled = false
            if (checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) consent()
            else runCatching { requestPermissions(arrayOf(permission), 1) }.onFailure { denied() }
        }
        content.addView(allow)
        findViewById<View>(R.id.native_cancel).setOnClickListener { denied() }
        findViewById<View>(R.id.native_root).setOnClickListener { denied() }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.isEmpty() || grantResults.any { it != PackageManager.PERMISSION_GRANTED }) denied()
        else consent()
    }

    private fun consent() {
        runCatching {
            ToolSettings.set(this, ToolSettings.consentKey(intent.getBooleanExtra(EXTRA_CALL, false)), true)
            Toast.makeText(this, R.string.tools_permission_retry, Toast.LENGTH_LONG).show()
            finish()
        }.onFailure { denied() }
    }

    private fun denied() {
        runCatching {
            ToolSettings.set(this, ToolSettings.consentKey(intent.getBooleanExtra(EXTRA_CALL, false)), false)
        }
        Toast.makeText(this, R.string.contacts_denied, Toast.LENGTH_LONG).show()
        finish()
    }

    companion object { const val EXTRA_CALL = "call_permission" }
}
