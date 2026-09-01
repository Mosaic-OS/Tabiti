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
package app.mosaicos.assistant.engine

import android.util.Log
import java.io.File

private const val TAG = "CoreTopology"

// Counts the cores worth giving to inference, read from the clock topology
internal object CoreTopology {

    private const val STRONG_RATIO = 0.70

    val strongCoreCount: Int? by lazy {
        val detected = detect()
        Log.i(TAG, "Strong cores: ${detected ?: "unknown"}")
        detected
    }

    private fun detect(): Int? = runCatching {
        val freqs = File("/sys/devices/system/cpu")
            .listFiles { file -> file.name.matches(Regex("cpu\\d+")) }
            ?.mapNotNull { cpu ->
                runCatching {
                    File(cpu, "cpufreq/cpuinfo_max_freq").readText().trim().toLong()
                }.getOrNull()
            }
            .orEmpty()

        if (freqs.size < Runtime.getRuntime().availableProcessors()) return@runCatching null
        val fastest = freqs.maxOrNull() ?: return@runCatching null
        if (fastest <= 0) return@runCatching null
        freqs.count { it >= fastest * STRONG_RATIO }
    }.getOrNull()?.takeIf { it > 0 }
}
