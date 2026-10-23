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

internal const val MAX_SCREEN_CONTEXT_CHARS = 1_200

internal object AssistantRequestCodec {

    private const val PREFIX = "MOSAIC_SCREEN_CONTEXT_V1\n"
    private const val INPUT_PREFIX = "MOSAIC_INPUT_V1\n"

    fun wrap(payload: String, voice: Boolean): String = INPUT_PREFIX + org.json.JSONObject()
        .put("id", java.util.UUID.randomUUID().toString()).put("voice", voice).put("payload", payload).toString()

    fun encode(query: String, screenContext: String): String {
        val context = screenContext.safeTake(MAX_SCREEN_CONTEXT_CHARS).trim()
        if (context.isEmpty()) return encodeUnavailable(query)
        return "$PREFIX${context.length}\n$context\n$query"
    }

    fun encodeUnavailable(query: String): String = "${PREFIX}0\n\n$query"

    fun decode(payload: String): AssistantRequest {
        if (payload.startsWith(INPUT_PREFIX)) return runCatching {
            val data = org.json.JSONObject(payload.substring(INPUT_PREFIX.length))
            val id = java.util.UUID.fromString(data.getString("id")).toString()
            decodeInner(data.getString("payload")).copy(captureId = id,
                source = if (data.getBoolean("voice")) "voice" else "typed")
        }.getOrDefault(INVALID_REQUEST)
        return decodeInner(payload)
    }

    private fun decodeInner(payload: String): AssistantRequest {
        if (!payload.startsWith(PREFIX)) return AssistantRequest(payload, null)
        val lengthEnd = payload.indexOf('\n', PREFIX.length)
        if (lengthEnd < 0) return INVALID_REQUEST
        val length = payload.substring(PREFIX.length, lengthEnd).toIntOrNull()
            ?: return INVALID_REQUEST
        if (length !in 0..MAX_SCREEN_CONTEXT_CHARS) return INVALID_REQUEST
        val contextStart = lengthEnd + 1
        val contextEnd = contextStart + length
        if (contextEnd >= payload.length || payload[contextEnd] != '\n') {
            return INVALID_REQUEST
        }
        val query = payload.substring(contextEnd + 1)
        if (query.isBlank()) return INVALID_REQUEST
        return AssistantRequest(
            query = query,
            screenContext = payload.substring(contextStart, contextEnd).takeIf { it.isNotEmpty() },
            screenContextUnavailable = length == 0,
        )
    }

    private fun String.safeTake(limit: Int): String {
        if (length <= limit) return this
        var end = limit
        if (end > 0 && this[end - 1].isHighSurrogate()) end--
        return substring(0, end)
    }

    private val INVALID_REQUEST = AssistantRequest("", null)
}
