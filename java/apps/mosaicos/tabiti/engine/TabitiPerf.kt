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

import android.content.Context
import android.system.Os
import android.system.OsConstants
import java.io.File
import android.os.SystemClock
import android.util.Log
import apps.mosaicos.tabiti.tools.ToolSettings
import java.util.concurrent.ThreadLocalRandom

internal object TabitiPerf {
    private val active = ThreadLocal<Request>()
    val current: Request? get() = active.get()

    fun start(request: Request) {
        request.queueMs = SystemClock.elapsedRealtime() - request.startedAt
        active.set(request)
    }

    fun finish(request: Request) {
        active.remove()
        request.log()
    }

    fun <T> acquire(block: () -> T): T {
        val started = SystemClock.elapsedRealtime()
        return try { block() } finally { current?.let { it.acquireMs += SystemClock.elapsedRealtime() - started } }
    }

    fun engineLoad(context: Context, ms: Long, cpu: String, repack: Boolean, fallback: Boolean) {
        val rss = runCatching {
            val resident = File("/proc/self/statm").readText().trim().split(' ')[1].toLong()
            resident * Os.sysconf(OsConstants._SC_PAGESIZE) / 1024L
        }.getOrDefault(-1L)
        val totalMem = ToolSettings.totalMemoryBytes(context) / (1024 * 1024)
        Log.i("TabitiPerf", "engine load_ms=$ms cpu=$cpu repack=${if (repack) "on" else "off"} " +
            "repack_fallback=${if (fallback) 1 else 0} rss_kb=$rss total_mem_mb=$totalMem")
    }

    data class WarmRestore(val hit: Boolean, val ms: Long)

    class Request(source: String, val startedAt: Long) {
        private val id = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE)
        private val source = if (source == "voice") "voice" else "typed"
        var path = "model"
        var queueMs = 0L
        var acquireMs = 0L
        var loadMs = 0L
        var toolCalls = 0
        var configuration = "cpu=none repack=off threads=0 batch_threads=0 batch=0 ubatch=0 flash=unavailable"
        var priorWarm: WarmRestore? = null
        private val restores = mutableListOf<WarmRestore>()
        private val generations = mutableListOf<String>()
        private var rounds = 0

        fun restore(value: WarmRestore) { restores.add(value) }

        fun generation(answer: Boolean, values: LongArray) {
            if (answer) rounds++
            val kind = if (answer) "answer" else "warm"
            generations.add("$kind:" + values.joinToString(":"))
        }

        fun log() {
            val warm = restores.ifEmpty { listOfNotNull(priorWarm) }
            val warmState = when {
                warm.isEmpty() -> "none"
                warm.all { it.hit } -> "hit"
                warm.none { it.hit } -> "miss"
                else -> "mixed"
            }
            val warmScope = if (restores.isNotEmpty()) "request" else if (priorWarm != null) "prior" else "none"
            Log.i("TabitiPerf", "request id=$id source=$source path=$path queue_ms=$queueMs acquire_ms=$acquireMs " +
                "load_ms=$loadMs warm=$warmState warm_scope=$warmScope warm_ms=${warm.sumOf { it.ms }} " +
                "warm_attempts=${restores.size} gen=[${generations.joinToString(";")}] rounds=$rounds " +
                "tool_calls=$toolCalls total_ms=${SystemClock.elapsedRealtime() - startedAt} $configuration")
        }
    }
}
