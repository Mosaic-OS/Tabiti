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

import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.content.res.Configuration
import android.os.Process
import android.util.Log
import apps.mosaicos.tabiti.R
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

private const val TAG = "AppCatalog"

internal class LaunchableApp(val label: String, val packageName: String, english: () -> String?) {
    private val locale = Locale.getDefault()
    val names: List<String> by lazy { listOfNotNull(label, english()).distinctBy { it.lowercase(locale) } }
}

/**
 * Resolves app names to launch intents.
 *
 * The model only ever chooses a name; the package it maps to and the intent that gets built
 * both come from the launcher activity list, so a hallucinated package cannot be launched.
 */
class AppCatalog(private val context: Context) {

    private var cache: List<LaunchableApp>? = null
    private var locale = ""
    private var sequence = 0
    private val changes = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { synchronized(this@AppCatalog) { cache = null } }
    }
    private val watching = runCatching {
        context.registerReceiver(changes, IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        })
        true
    }.getOrDefault(false)

    @Synchronized private fun apps(): List<LaunchableApp> {
        val language = Locale.getDefault().toLanguageTag()
        // Package broadcasts reach a cached process late, so the system's change sequence also guards reuse.
        val changes = runCatching { context.packageManager.getChangedPackages(sequence) }
        val current = changes.getOrNull()?.sequenceNumber ?: sequence
        cache?.takeIf { watching && changes.isSuccess && current == sequence && language == locale }?.let { return it }
        val resolved = fromLauncherApps().ifEmpty { fromPackageManager() }.distinctBy { it.packageName }
        if (resolved.isNotEmpty() && changes.isSuccess) {
            cache = resolved
            locale = language
            sequence = current
        } else cache = null
        return resolved
    }

    private fun fromLauncherApps(): List<LaunchableApp> = runCatching {
        context.getSystemService(LauncherApps::class.java)
            ?.getActivityList(null, Process.myUserHandle())
            ?.map { entry(it.label.toString(), it.applicationInfo) }
            .orEmpty()
    }.onFailure { Log.w(TAG, "LauncherApps unavailable", it) }.getOrDefault(emptyList())

    private fun fromPackageManager(): List<LaunchableApp> = runCatching {
        val launchable = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        context.packageManager.queryIntentActivities(launchable, 0).map {
            entry(it.loadLabel(context.packageManager).toString(), it.activityInfo.applicationInfo)
        }
    }.onFailure { Log.w(TAG, "Package manager query failed", it) }.getOrDefault(emptyList())

    private fun entry(localized: String, app: ApplicationInfo): LaunchableApp =
        LaunchableApp(localized, app.packageName) { englishLabel(app) }

    private fun englishLabel(app: ApplicationInfo): String? = runCatching {
        if (app.labelRes == 0) return@runCatching app.nonLocalizedLabel?.toString()
        val english = Configuration().apply { setLocale(Locale.ENGLISH) }
        context.createPackageContext(app.packageName, 0)
            .createConfigurationContext(english)
            .getString(app.labelRes)
    }.getOrNull()

    internal fun search(query: String, limit: Int): List<LaunchableApp> {
        val needle = query.trim().lowercase(Locale.getDefault())
        if (needle.isEmpty()) return emptyList()
        return apps()
            .mapNotNull { app ->
                val byName = app.names
                    .mapNotNull { scoreName(it.lowercase(Locale.getDefault()), needle) }
                    .minOrNull()
                val byPackage = if (needle.length >= MIN_PACKAGE_MATCH) {
                    scorePackage(app.packageName.lowercase(Locale.US), needle)
                } else {
                    null
                }
                val score = listOfNotNull(byName, byPackage).minOrNull()
                    ?: return@mapNotNull null
                score to app
            }
            .sortedWith(compareBy({ it.first }, { it.second.label.length }))
            .take(limit)
            .map { it.second }
    }

    internal fun exactLabels(query: String): List<LaunchableApp> =
        apps().filter { app -> app.names.any { it.equals(query, ignoreCase = true) } }

    private fun scoreName(name: String, needle: String): Int? = when {
        name == needle -> 0
        name.startsWith(needle) -> 1
        name.split(' ').any { it.startsWith(needle) } -> 2
        name.contains(needle) -> 3
        else -> null
    }

    private fun scorePackage(pkg: String, needle: String): Int? = when {
        pkg.substringAfterLast('.') == needle -> 4
        pkg.substringAfterLast('.').startsWith(needle) -> 5
        pkg.contains(needle) -> 6
        else -> null
    }

    fun launchIntentFor(packageName: String): Intent? =
        context.packageManager.getLaunchIntentForPackage(packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    companion object {
        @Volatile private var shared: AppCatalog? = null
        fun get(context: Context): AppCatalog = shared ?: synchronized(this) {
            shared ?: AppCatalog(context.applicationContext).also { shared = it }
        }

        // Shorter than this and a package-name substring matches most of the phone
        private const val MIN_PACKAGE_MATCH = 3
    }
}

class OpenAppTool(private val catalog: AppCatalog) : Tool {
    override val name = "open_app"
    override val description =
        "Open any installed app by its name."
    override val parameters = schema(
        Triple("name", "string", ""),
        required = listOf("name"),
    )

    override fun execute(arguments: JSONObject): ToolResult {
        val requested = arguments.optString("name").trim()
        if (requested.isEmpty()) {
            return ToolResult.failure("No app name was given.")
        }
        val match = catalog.search(requested, 1).firstOrNull()
            ?: return ToolResult.failure("No installed app matches \"$requested\".")
        return launch(match)
    }

    internal fun executeExact(requested: String, context: Context): ToolResult? {
        val matches = catalog.exactLabels(requested)
        if (matches.isEmpty()) return null
        if (matches.size == 1) return launch(matches.single())
        val ticket = ToolRequests.ticket() ?: return ToolRequests.unavailable()
        return ToolRequests.offer(NativeEffect(ticket, context.getString(R.string.fast_choose_app),
            matches.map { app ->
                NativeChoice(app.label) { activity ->
                    val intent = launch(app).action
                    if (intent == null || !ToolRequests.valid(ticket)) {
                        NativeResult.Status(context.getString(R.string.tools_unavailable))
                    } else {
                        activity.startActivity(intent)
                        NativeResult.Status(context.getString(R.string.tools_handoff), dispatched = true)
                    }
                }
            }, false, true))
    }

    private fun launch(match: LaunchableApp): ToolResult {
        val intent = catalog.launchIntentFor(match.packageName)
            ?: return ToolResult.failure("${match.label} cannot be launched.")
        return ToolResult(
            payload = JSONObject().put("opened", match.label),
            action = intent,
            actionLabel = match.label,
        )
    }
}

class FindAppsTool(private val catalog: AppCatalog) : Tool {
    override val name = "find_apps"
    override val description =
        "List installed apps matching a search term."
    override val parameters = schema(
        Triple("query", "string", ""),
        required = listOf("query"),
    )

    override fun execute(arguments: JSONObject): ToolResult {
        val query = arguments.optString("query").trim()
        val matches = catalog.search(query, MAX_RESULTS)
        if (matches.isEmpty()) {
            return ToolResult.failure("No installed app matches \"$query\".")
        }
        val names = JSONArray().apply { matches.forEach { put(it.label) } }
        return ToolResult(JSONObject().put("apps", names))
    }

    private companion object {
        const val MAX_RESULTS = 8
    }
}
