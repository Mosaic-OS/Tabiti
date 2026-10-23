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

import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.provider.Settings

internal object AssistantSetup {
    fun isDefault(context: Context): Boolean = runCatching {
        context.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true
    }.getOrDefault(false)

    fun openDefault(context: Context): Boolean {
        val manager = context.packageManager
        val role = runCatching {
            manager.permissionControllerPackageName?.let { controller ->
                Intent(Intent.ACTION_MANAGE_DEFAULT_APP).setPackage(controller)
                    .putExtra(Intent.EXTRA_ROLE_NAME, RoleManager.ROLE_ASSISTANT)
            }
        }.getOrNull()
        val destinations = listOfNotNull(role, Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
        return destinations.any { intent ->
            runCatching {
                if (intent.resolveActivity(manager) == null) false
                else { context.startActivity(intent); true }
            }.getOrDefault(false)
        }
    }
}
