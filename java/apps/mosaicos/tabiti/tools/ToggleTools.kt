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

import android.bluetooth.BluetoothManager
import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import android.nfc.NfcAdapter
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import org.json.JSONObject
import java.util.Locale


// Flips device features directly, with no settings screen in between
class SetFeatureTool(private val context: Context) : Tool {

    override val name = "set_feature"
    override val description =
        "Immediately turn phone features on or off. " +
            "Features: wifi bluetooth nfc airplane location flashlight rotation battery_saver. " +
            "Pass several separated by spaces to change them together."
    override val parameters = schema(
        Triple("feature", "string", "one or more, space separated"),
        Triple("on", "boolean", ""),
        required = listOf("feature", "on"),
    )

    override fun execute(arguments: JSONObject): ToolResult {
        val ticket = ToolRequests.ticket() ?: return ToolRequests.unavailable()
        val features = arguments.optString("feature").trim().lowercase(Locale.US)
            .split(SEPARATORS)
            .filter { it.isNotEmpty() }
            .distinct()
        if (features.isEmpty()) {
            return ToolResult.failure("Say which feature to change.")
        }
        if (!arguments.has("on")) {
            return ToolResult.failure("Say whether to turn it on or off.")
        }
        val on = arguments.optBoolean("on")

        val applied = mutableListOf<String>()
        val failures = mutableListOf<String>()
        for (feature in features) {
            val error = runCatching { ToolRequests.perform(ticket) { apply(feature, on) } }.getOrElse { failure ->
                if (failure is SecurityException) "Not allowed to change $feature."
                else "Could not change $feature."
            }
            if (error == null) applied += feature else failures += error
        }

        val state = if (on) "on" else "off"
        if (failures.isEmpty()) {
            return ToolResult(
                payload = JSONObject().put(
                    "result", "${applied.joinToString(" and ")} turned $state"
                ),
                quiet = true,
            )
        }
        // Partial success is reported as a failure so the model relays what did not happen.
        val done = if (applied.isEmpty()) "" else "${applied.joinToString(" and ")} turned $state, but "
        return ToolResult.failure(done + failures.joinToString(" "))
    }

    private companion object {
        val SEPARATORS = Regex("[,\\s]+|\\band\\b")
    }

    private fun apply(feature: String, on: Boolean): String? = when (feature) {
        "wifi", "wi-fi" -> {
            val wifi = context.getSystemService(WifiManager::class.java)
            if (wifi == null) {
                "This device has no Wi-Fi."
            } else {
                @Suppress("DEPRECATION")
                when {
                    wifi.isWifiEnabled == on -> null
                    wifi.setWifiEnabled(on) -> null
                    else -> "The system refused the Wi-Fi change."
                }
            }
        }
        "bluetooth" -> {
            val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
            if (adapter == null) {
                "This device has no Bluetooth."
            } else {
                @Suppress("DEPRECATION")
                when {
                    adapter.isEnabled == on -> null
                    if (on) adapter.enable() else adapter.disable() -> null
                    else -> "The system refused the Bluetooth change."
                }
            }
        }
        "nfc" -> {
            val adapter = NfcAdapter.getDefaultAdapter(context)
            if (adapter == null) {
                "This device has no NFC."
            } else {
                when {
                    adapter.isEnabled == on -> null
                    if (on) adapter.enable() else adapter.disable() -> null
                    else -> "The system refused the NFC change."
                }
            }
        }
        "airplane", "airplane_mode", "flight" -> {
            val connectivity = context.getSystemService(ConnectivityManager::class.java)
            if (connectivity == null) {
                "Airplane mode is unavailable."
            } else {
                connectivity.setAirplaneMode(on)
                null
            }
        }
        "location", "gps" -> {
            val location = context.getSystemService(LocationManager::class.java)
            if (location == null) {
                "Location is unavailable."
            } else {
                location.setLocationEnabledForUser(on, Process.myUserHandle())
                null
            }
        }
        "rotation", "rotate", "auto", "autorotate", "auto_rotation", "auto-rotation" -> {
            val written = Settings.System.putInt(
                context.contentResolver,
                Settings.System.ACCELEROMETER_ROTATION,
                if (on) 1 else 0,
            )
            if (written) null else "The system refused the rotation change."
        }
        "battery_saver", "saver", "battery", "powersave", "power_saver", "power" -> {
            val power = context.getSystemService(PowerManager::class.java)
            if (power == null) {
                "Battery saver is unavailable."
            } else {
                when {
                    power.isPowerSaveMode == on -> null
                    power.setPowerSaveModeEnabled(on) -> null
                    // The system refuses while charging, which deserves saying plainly.
                    else -> "The system refused the battery saver change."
                }
            }
        }
        "flashlight", "torch" -> {
            val cameras = context.getSystemService(CameraManager::class.java)
            if (cameras == null) {
                "The flashlight is unavailable."
            } else {
                val torchCamera = cameras.cameraIdList.firstOrNull { id ->
                    cameras.getCameraCharacteristics(id)
                        .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                }
                if (torchCamera == null) {
                    "This device has no flashlight."
                } else {
                    cameras.setTorchMode(torchCamera, on)
                    null
                }
            }
        }
        else ->
            "Unknown feature \"$feature\". Known: wifi bluetooth nfc airplane location flashlight rotation battery_saver."
    }
}
