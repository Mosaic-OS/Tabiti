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

internal object AnswerText {
    private const val THINK_OPEN = "<think>"

    fun visible(raw: String): String =
        ChatFormat.stripThinking(raw)
            .substringBefore(ChatFormat.TOOL_CALL_OPEN)
            .replace(ChatFormat.TURN_END, "")
            .trim()

    // Always a prefix of visible(); the last word waits because it may still be a partial tag.
    fun preview(raw: String): String {
        val text = ChatFormat.stripThinking(raw)
            .substringBefore(ChatFormat.TOOL_CALL_OPEN)
            .substringBefore(ChatFormat.TURN_END)
            .substringBefore(THINK_OPEN)
            .trim()
        val boundary = text.indexOfLast { it.isWhitespace() }
        return if (boundary < 0) "" else text.substring(0, boundary).trimEnd()
    }
}
