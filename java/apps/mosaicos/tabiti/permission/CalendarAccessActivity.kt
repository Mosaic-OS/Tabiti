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
import android.widget.Toast
import apps.mosaicos.tabiti.R

/**
 * Asks for calendar access and closes again.
 *
 * The engine runs as a bound service with no window of its own, so it cannot raise a runtime
 * permission dialog; this exists purely to give that request a caller.
 * Not fully tested yet.
 */
class CalendarAccessActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (checkSelfPermission(Manifest.permission.READ_CALENDAR)
            == PackageManager.PERMISSION_GRANTED
        ) {
            finish()
            return
        }
        if (savedInstanceState != null) { finish(); return }
        runCatching { requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR), REQUEST_CODE) }.onFailure {
            Toast.makeText(this, R.string.tools_unavailable, Toast.LENGTH_LONG).show()
            finish()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        Toast.makeText(this, if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED)
            R.string.tools_permission_retry else R.string.tools_unavailable, Toast.LENGTH_LONG).show()
        finish()
    }

    private companion object {
        const val REQUEST_CODE = 1
    }
}
