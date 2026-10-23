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
package apps.mosaicos.tabiti.tts

import android.app.Activity
import android.app.KeyguardManager
import android.os.Bundle
import android.widget.Toast
import app.mosaicos.models.ModelCatalog
import apps.mosaicos.tabiti.R
import apps.mosaicos.tabiti.engine.ModelAccess

class InstallTtsDataActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false) {
            runCatching { startActivity(ModelAccess.manageIntent(ModelCatalog.HUNGARIAN_VOICE, "hu")) }
                .onFailure { Toast.makeText(this, R.string.tts_unavailable, Toast.LENGTH_SHORT).show() }
        }
        finish()
    }
}
