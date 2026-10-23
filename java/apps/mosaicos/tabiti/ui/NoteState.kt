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

import kotlin.math.abs

internal data class Note(
    val id: String,
    val created: Long,
    val body: String,
    val pinned: Boolean = false,
    val pinOrder: Long = 0,
    val deletedUntil: Long = 0,
) {
    fun canUndo(now: Long): Boolean = deletedUntil > now
    fun restored(now: Long): Note? = if (canUndo(now)) copy(deletedUntil = 0) else null
}

internal object NoteOrder {
    const val PAGE_SIZE = 50
    const val UNDO_MILLIS = 5_000

    fun pinned(value: Int?): Boolean = value == 1

    fun pageOffset(requested: Int, count: Int): Int =
        (requested.coerceAtLeast(0) / PAGE_SIZE * PAGE_SIZE)
            .coerceAtMost((count - 1).coerceAtLeast(0) / PAGE_SIZE * PAGE_SIZE)

    fun display(notes: List<Note>): List<Note> = notes.sortedWith(
        compareByDescending<Note> { it.pinned }
            .thenByDescending { if (it.pinned) it.pinOrder else 0 }
            .thenBy { it.created }
            .thenByDescending { it.id }
    )
}

internal enum class NoteSwipe { NONE, DELETE, PIN }

internal fun noteSwipe(dx: Float, dy: Float, width: Int, slop: Int): NoteSwipe {
    if (!dx.isFinite() || !dy.isFinite() || width <= 0 ||
        abs(dx) < noteSwipeThreshold(width, slop) || abs(dx) <= abs(dy) * 1.5f) {
        return NoteSwipe.NONE
    }
    return if (dx > 0) NoteSwipe.DELETE else NoteSwipe.PIN
}

private fun noteSwipeThreshold(width: Int, slop: Int): Float = maxOf(width * 0.6f, slop * 3f)

internal data class NoteSwipeFeedback(val alpha: Float, val scale: Float)

internal fun noteSwipeFeedback(dx: Float, width: Int, slop: Int): NoteSwipeFeedback {
    val progress = if (width > 0 && dx.isFinite()) {
        (abs(dx) / noteSwipeThreshold(width, slop)).coerceIn(0f, 1f)
    } else 0f
    return NoteSwipeFeedback(progress, 0.6f + 0.4f * progress)
}

internal class NoteSwipeThreshold {
    var action: NoteSwipe = NoteSwipe.NONE
        private set

    fun update(next: NoteSwipe): Boolean {
        val crossed = next != NoteSwipe.NONE && next != action
        action = next
        return crossed
    }
}

internal fun pinnedNotesHeightCap(availableHeight: Int, headerHeight: Int): Int =
    (availableHeight.coerceAtLeast(0) / 3 - headerHeight.coerceAtLeast(0)).coerceAtLeast(0)
