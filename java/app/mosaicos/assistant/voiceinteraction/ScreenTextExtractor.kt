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
package app.mosaicos.assistant.voiceinteraction

import android.app.assist.AssistStructure
import android.graphics.Matrix
import android.graphics.RectF
import android.util.Log
import android.view.View
import app.mosaicos.assistant.engine.MAX_SCREEN_CONTEXT_CHARS
import java.util.ArrayDeque

internal object ScreenTextExtractor {

    private const val TAG = "ScreenTextExtractor"
    private const val MAX_NODES = 4_096
    private const val MAX_CANDIDATES = 512

    fun extract(structure: AssistStructure): String {
        val candidates = ArrayList<Candidate>()
        var visited = 0
        var order = 0
        var blocked = 0
        var transformed = 0
        var outsideBounds = 0

        for (windowIndex in 0 until structure.windowNodeCount) {
            if (visited >= MAX_NODES || candidates.size >= MAX_CANDIDATES) break
            val window = structure.getWindowNodeAt(windowIndex)
            val windowLeft = window.left.toFloat()
            val windowTop = window.top.toFloat()
            val windowRight = windowLeft + window.width
            val windowBottom = windowTop + window.height
            val pending = ArrayDeque<PendingNode>()
            pending.addLast(
                PendingNode(
                    window.rootViewNode,
                    Matrix().apply { setTranslate(windowLeft, windowTop) },
                    RectF(windowLeft, windowTop, windowRight, windowBottom),
                )
            )

            while (pending.isNotEmpty() && visited < MAX_NODES &&
                candidates.size < MAX_CANDIDATES
            ) {
                val current = pending.removeLast()
                val node = current.node
                visited++
                if (node.isAssistBlocked) {
                    blocked++
                    continue
                }
                if (node.visibility != View.VISIBLE || node.alpha <= 0f) {
                    continue
                }

                val nodeToWindow = Matrix(current.parentToWindow).apply {
                    preTranslate(node.left.toFloat(), node.top.toFloat())
                    node.transformation?.let {
                        transformed++
                        preConcat(it)
                    }
                }
                val visibleBounds = RectF(0f, 0f, node.width.toFloat(), node.height.toFloat())
                nodeToWindow.mapRect(visibleBounds)
                val onScreen = visibleBounds.intersect(current.clipBounds)

                if (onScreen) {
                    val text = normalize(node.text).ifEmpty {
                        normalize(node.contentDescription)
                    }
                    if (text.isNotEmpty()) {
                        candidates.add(
                            Candidate(
                                visibleBounds.top,
                                visibleBounds.left,
                                windowIndex,
                                order++,
                                text,
                            )
                        )
                    }
                }
                if (!onScreen) {
                    outsideBounds++
                    continue
                }

                val childParentToWindow = Matrix(nodeToWindow).apply {
                    preTranslate(-node.scrollX.toFloat(), -node.scrollY.toFloat())
                }
                for (index in node.childCount - 1 downTo 0) {
                    val child = node.getChildAt(index) ?: continue
                    pending.addLast(
                        PendingNode(
                            child,
                            childParentToWindow,
                            RectF(visibleBounds),
                        )
                    )
                }
            }
        }

        candidates.sortWith(
            compareBy<Candidate> { it.top }
                .thenBy { it.left }
                .thenBy { it.windowIndex }
                .thenBy { it.order }
        )
        val seen = LinkedHashSet<String>()
        val result = buildString {
            for (candidate in candidates) {
                if (!seen.add(candidate.text)) continue
                if (isNotEmpty()) {
                    if (length == MAX_SCREEN_CONTEXT_CHARS) break
                    append('\n')
                }
                val remaining = MAX_SCREEN_CONTEXT_CHARS - length
                if (candidate.text.length <= remaining) {
                    append(candidate.text)
                } else {
                    var end = remaining
                    if (end > 0 && candidate.text[end - 1].isHighSurrogate()) end--
                    append(candidate.text, 0, end)
                    break
                }
            }
        }
        Log.i(
            TAG,
            "Screen extraction windows=${structure.windowNodeCount} visitedNodes=$visited " +
                "blockedNodes=$blocked transformedNodes=$transformed " +
                "outsideBoundsNodes=$outsideBounds candidates=${candidates.size} " +
                "contextChars=${result.length}",
        )
        return result
    }

    private fun normalize(value: CharSequence?): String {
        if (value == null) return ""
        val result = StringBuilder(minOf(value.length, MAX_SCREEN_CONTEXT_CHARS))
        var pendingSpace = false
        val limit = minOf(value.length, MAX_SCREEN_CONTEXT_CHARS + 1)
        for (index in 0 until limit) {
            val char = value[index]
            if (char.isWhitespace() || char.isISOControl()) {
                pendingSpace = result.isNotEmpty()
            } else {
                if (pendingSpace) result.append(' ')
                result.append(char)
                pendingSpace = false
            }
        }
        if (result.isNotEmpty() && result.last().isHighSurrogate()) {
            result.setLength(result.length - 1)
        }
        return result.toString()
    }

    private data class PendingNode(
        val node: AssistStructure.ViewNode,
        val parentToWindow: Matrix,
        val clipBounds: RectF,
    )

    private data class Candidate(
        val top: Float,
        val left: Float,
        val windowIndex: Int,
        val order: Int,
        val text: String,
    )
}
