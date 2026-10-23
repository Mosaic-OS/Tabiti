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

import android.app.Activity
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.provider.MediaStore
import android.view.KeyEvent
import apps.mosaicos.tabiti.R
import org.json.JSONObject

internal class MediaTool(private val context: Context) : Tool {
    override val name = "media"
    override val description = "Control playback or search music/playlists."
    override val requiresTrustedInput = true
    override val parameters = schema(Triple("action", "string", ""), Triple("app", "string", ""),
        Triple("query", "string", "search or playlist only"), required = listOf("action", "app"))
        .enumValues("action", "search", "playlist", "resume", "pause", "next", "previous")
        .enumValues("app", "current", "spotify", "youtube_music")

    override fun execute(arguments: JSONObject): ToolResult {
        val action = arguments.getString("action")
        val app = arguments.getString("app")
        val search = action == "search" || action == "playlist"
        val query = arguments.optString("query")
        if (search && (app == "current" || query.isBlank() || query.length > 200) ||
            !search && arguments.has("query")) return ToolRequests.unavailable()
        val ticket = ToolRequests.ticket() ?: return ToolRequests.unavailable()
        val pkg = when (app) {
            "spotify" -> "com.spotify.music"
            "youtube_music" -> "com.google.android.apps.youtube.music"
            else -> null
        }
        return ToolRequests.action(context.getString(R.string.media_title)) { activity ->
            if (search) {
                val intent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).setPackage(pkg)
                    .putExtra(SearchManager.QUERY, query)
                    .putExtra(MediaStore.EXTRA_MEDIA_FOCUS, if (action == "playlist")
                        MediaStore.Audio.Playlists.ENTRY_CONTENT_TYPE else "vnd.android.cursor.item/audio")
                if (action == "playlist") intent.putExtra(MediaStore.EXTRA_MEDIA_PLAYLIST, query)
                if (!ToolRequests.valid(ticket)) return@action unavailable()
                if (context.canHandle(intent)) {
                    if (!ToolRequests.valid(ticket)) return@action unavailable()
                    activity.startActivity(intent)
                } else if (!openApp(activity, pkg, ticket)) return@action unavailable()
                NativeResult.Status(context.getString(R.string.media_unconfirmed), dispatched = true)
            } else if (pkg == null) {
                val key = when (action) {
                    "resume" -> KeyEvent.KEYCODE_MEDIA_PLAY
                    "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
                    "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
                    "previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
                    else -> return@action unavailable()
                }
                val audio = context.getSystemService(AudioManager::class.java) ?: return@action unavailable()
                if (!ToolRequests.valid(ticket)) return@action unavailable()
                audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
                audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
                NativeResult.Status(context.getString(R.string.media_unconfirmed), dispatched = true)
            } else {
                val sessions = sessions(pkg)
                if (sessions.isEmpty()) {
                    if (openApp(activity, pkg, ticket)) {
                        NativeResult.Status(context.getString(R.string.media_no_session), dispatched = true)
                    } else unavailable()
                } else if (sessions.size == 1) control(ticket, sessions.single(), pkg, action)
                else NativeResult.Pick(NativeEffect(ticket, context.getString(R.string.media_choose_session),
                    sessions.take(8).mapIndexed { index, controller ->
                        NativeChoice(context.getString(R.string.media_session_number, index + 1)) {
                            control(ticket, controller, pkg, action)
                        }
                    }, false, true))
            }
        }
    }

    private fun sessions(pkg: String): List<MediaController> = context.getSystemService(MediaSessionManager::class.java)
        ?.getActiveSessions(null)?.filter { it.packageName == pkg }.orEmpty()

    private fun control(ticket: RequestTicket, controller: MediaController, pkg: String, action: String): NativeResult {
        val current = sessions(pkg).singleOrNull { it.sessionToken == controller.sessionToken } ?: return unavailable()
        val bit = when (action) {
            "resume" -> PlaybackState.ACTION_PLAY
            "pause" -> PlaybackState.ACTION_PAUSE
            "next" -> PlaybackState.ACTION_SKIP_TO_NEXT
            "previous" -> PlaybackState.ACTION_SKIP_TO_PREVIOUS
            else -> return unavailable()
        }
        if ((current.playbackState?.actions ?: 0L) and bit == 0L || !ToolRequests.valid(ticket)) return unavailable()
        when (action) {
            "resume" -> current.transportControls.play()
            "pause" -> current.transportControls.pause()
            "next" -> current.transportControls.skipToNext()
            "previous" -> current.transportControls.skipToPrevious()
        }
        return NativeResult.Status(context.getString(R.string.media_unconfirmed), dispatched = true)
    }

    private fun openApp(activity: Activity, pkg: String?, ticket: RequestTicket): Boolean {
        val intent = pkg?.let { context.packageManager.getLaunchIntentForPackage(it) } ?: return false
        if (!ToolRequests.valid(ticket)) return false
        activity.startActivity(intent)
        return true
    }
    private fun unavailable() = NativeResult.Status(context.getString(R.string.tools_unavailable))
}
