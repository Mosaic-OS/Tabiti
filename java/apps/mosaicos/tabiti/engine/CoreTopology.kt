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
package apps.mosaicos.tabiti.engine

import android.util.Log
import java.io.File

private const val TAG = "CoreTopology"

// Finds the cores worth giving to inference, read from the clock topology
internal object CoreTopology {

    private const val STRONG_RATIO = 0.70

    private val strongCores: List<Int>? by lazy { detect() }

    val strongCoreCount: Int? by lazy {
        val detected = strongCores?.size
        Log.i(TAG, "Strong cores: ${detected ?: "unknown"}")
        detected
    }

    // Bit n is set when cpu n is a strong core; 0 leaves thread placement to the scheduler.
    val strongCoreMask: Long by lazy {
        strongCores?.filter { it in 0..63 }?.fold(0L) { mask, cpu -> mask or (1L shl cpu) } ?: 0L
    }

    private fun detect(): List<Int>? = runCatching {
        val freqs = File("/sys/devices/system/cpu")
            .listFiles { file -> file.name.matches(Regex("cpu\\d+")) }
            ?.mapNotNull { cpu ->
                runCatching {
                    cpu.name.removePrefix("cpu").toInt() to
                        File(cpu, "cpufreq/cpuinfo_max_freq").readText().trim().toLong()
                }.getOrNull()
            }
            .orEmpty()

        if (freqs.size < Runtime.getRuntime().availableProcessors()) return@runCatching null
        val fastest = freqs.maxOfOrNull { it.second } ?: return@runCatching null
        if (fastest <= 0) return@runCatching null
        freqs.filter { it.second >= fastest * STRONG_RATIO }.map { it.first }
    }.getOrNull()?.takeIf { it.isNotEmpty() }
}
