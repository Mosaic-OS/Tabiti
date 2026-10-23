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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteStateTest {
    @Test fun newestUnpinnedNoteIsAtTheBottom() {
        val notes = listOf(note("new", 300), note("old", 100), note("middle", 200))
        assertEquals(listOf("old", "middle", "new"), NoteOrder.display(notes).map { it.id })
    }

    @Test fun latestPinIsFirstAndUnpinReturnsToItsDate() {
        val older = note("old", 100).copy(pinned = true, pinOrder = 2)
        val newer = note("new", 300).copy(pinned = true, pinOrder = 1)
        val middle = note("middle", 200)
        assertEquals(listOf("old", "new", "middle"), NoteOrder.display(listOf(middle, newer, older)).map { it.id })
        assertEquals(listOf("new", "old", "middle"),
            NoteOrder.display(listOf(middle, newer, older.copy(pinned = false, pinOrder = 0))).map { it.id })
    }

    @Test fun everyPageKeepsAllPinsAboveFiftyDatedNotes() {
        val notes = (0..120).map { note("note-$it", it.toLong()) }
        val pinned = listOf(note("pinned", 999).copy(pinned = true, pinOrder = 1))
        val newestFirst = notes.sortedByDescending { it.created }
        val pages = listOf(0, 50, 100).map { offset ->
            NoteOrder.display(pinned + newestFirst.drop(offset).take(NoteOrder.PAGE_SIZE))
        }
        assertTrue(pages.all { it.first().id == "pinned" })
        assertEquals(listOf(51, 51, 22), pages.map { it.size })
        assertEquals(listOf(120L, 70L, 20L), pages.map { it.last().created })
        assertEquals(notes.map { it.id }.toSet(), pages.flatMap { it.drop(1) }.map { it.id }.toSet())
    }

    @Test fun deletingLastPageEntryClampsOffsetWithoutEmptyPages() {
        assertEquals(0, NoteOrder.pageOffset(50, 50))
        assertEquals(50, NoteOrder.pageOffset(100, 100))
        assertEquals(100, NoteOrder.pageOffset(100, 101))
        assertEquals(0, NoteOrder.pageOffset(100, 0))
        assertEquals(0, NoteOrder.pageOffset(-50, 100))
    }

    @Test fun equalDatesHaveStableReverseDatabaseOrder() {
        assertEquals(listOf("b", "a"), NoteOrder.display(listOf(note("a", 10), note("b", 10))).map { it.id })
    }

    @Test fun oldAndInvalidPinValuesDefaultToUnpinned() {
        assertFalse(NoteOrder.pinned(null))
        assertFalse(NoteOrder.pinned(0))
        assertFalse(NoteOrder.pinned(-1))
        assertFalse(NoteOrder.pinned(2))
        assertTrue(NoteOrder.pinned(1))
        assertFalse(note("legacy", 1).pinned)
    }

    @Test fun undoRestoresExactTextTimestampIdentityAndPinOrder() {
        val original = note("same-id", 123456789L).copy(
            body = "  Árvíztűrő tükörfúrógép\nsecond line\t  ", pinned = true, pinOrder = 42,
        )
        val pending = original.copy(deletedUntil = 6_000)
        assertEquals(original, pending.restored(5_999))
        assertEquals(6_000L, pending.deletedUntil)
        assertNull(pending.restored(6_000))
        assertNull(pending.restored(6_001))
        assertNull(original.restored(1))
    }

    @Test fun successiveDeletesKeepIndependentUndoDeadlines() {
        val first = note("first", 1).copy(deletedUntil = 5_000)
        val second = note("second", 2).copy(deletedUntil = 6_000)
        assertEquals(listOf("second"), listOf(first, second).mapNotNull { it.restored(5_000) }.map { it.id })
    }

    @Test fun swipeRequiresMoreThanHalfWidthAndCorrectDirection() {
        assertEquals(NoteSwipe.NONE, noteSwipe(0f, 0f, 300, 8))
        assertEquals(NoteSwipe.NONE, noteSwipe(150f, 0f, 300, 8))
        assertEquals(NoteSwipe.NONE, noteSwipe(-150f, 0f, 300, 8))
        assertEquals(NoteSwipe.DELETE, noteSwipe(180f, 2f, 300, 8))
        assertEquals(NoteSwipe.PIN, noteSwipe(-180f, 2f, 300, 8))
        assertEquals(NoteSwipe.NONE, noteSwipe(200f, 250f, 300, 8))
        assertEquals(NoteSwipe.NONE, noteSwipe(100f, 0f, 0, 8))
    }

    @Test fun swipeFeedbackIsSymmetricAndSaturatesAtTheCommitThreshold() {
        assertEquals(NoteSwipeFeedback(0f, 0.6f), noteSwipeFeedback(0f, 300, 8))
        val halfway = noteSwipeFeedback(90f, 300, 8)
        assertEquals(0.5f, halfway.alpha, 0.001f)
        assertEquals(0.8f, halfway.scale, 0.001f)
        assertEquals(halfway, noteSwipeFeedback(-90f, 300, 8))
        assertEquals(NoteSwipeFeedback(1f, 1f), noteSwipeFeedback(180f, 300, 8))
        assertEquals(NoteSwipeFeedback(1f, 1f), noteSwipeFeedback(-900f, 300, 8))
    }

    @Test fun tinyRowsStillRequireThreeTimesTouchSlopForFeedbackAndCommit() {
        assertEquals(NoteSwipe.NONE, noteSwipe(23f, 0f, 10, 8))
        assertEquals(NoteSwipe.DELETE, noteSwipe(24f, 0f, 10, 8))
        assertEquals(NoteSwipe.PIN, noteSwipe(-24f, 0f, 10, 8))
        assertEquals(0.5f, noteSwipeFeedback(12f, 10, 8).alpha, 0.001f)
        assertEquals(NoteSwipeFeedback(1f, 1f), noteSwipeFeedback(24f, 10, 8))
    }

    @Test fun invalidGeometryCannotCommitOrRevealActions() {
        for (width in listOf(0, -1)) {
            assertEquals(NoteSwipe.NONE, noteSwipe(300f, 0f, width, 8))
            assertEquals(NoteSwipeFeedback(0f, 0.6f), noteSwipeFeedback(300f, width, 8))
        }
        for (distance in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertEquals(NoteSwipe.NONE, noteSwipe(distance, 0f, 300, 8))
            assertEquals(NoteSwipe.NONE, noteSwipe(300f, distance, 300, 8))
            assertEquals(NoteSwipeFeedback(0f, 0.6f), noteSwipeFeedback(distance, 300, 8))
        }
    }

    @Test fun feedbackTicksOncePerCrossingAndRearmsAfterRetreat() {
        val threshold = NoteSwipeThreshold()
        val distances = listOf(0f, 179f, 180f, 240f, 179f, 180f, 0f, -180f, -240f)
        val ticks = distances.map { threshold.update(noteSwipe(it, 0f, 300, 8)) }
        assertEquals(listOf(false, false, true, false, false, true, false, true, false), ticks)
        assertEquals(NoteSwipe.PIN, threshold.action)
    }

    @Test fun cancellingFeedbackAllowsAFreshGestureAndDirectionChange() {
        val threshold = NoteSwipeThreshold()
        assertTrue(threshold.update(NoteSwipe.DELETE))
        assertFalse(threshold.update(NoteSwipe.DELETE))
        assertTrue(threshold.update(NoteSwipe.PIN))
        assertFalse(threshold.update(NoteSwipe.NONE))
        assertTrue(threshold.update(NoteSwipe.PIN))
    }

    @Test fun pinnedHeaderAndScrollableNotesShareOneThirdOfAvailableHeight() {
        assertEquals(200, pinnedNotesHeightCap(720, 40))
        assertEquals(160, pinnedNotesHeightCap(600, 40))
        assertEquals(80, pinnedNotesHeightCap(720, 160))
        assertEquals(200, pinnedNotesHeightCap(722, 40))
        assertEquals(0, pinnedNotesHeightCap(90, 40))
        assertEquals(0, pinnedNotesHeightCap(0, 40))
        assertEquals(0, pinnedNotesHeightCap(-300, 40))
        assertEquals(240, pinnedNotesHeightCap(720, -1))
    }

    @Test fun pageContainingAnUnpinnedNoteUsesTheExistingFiftyNoteBoundaries() {
        assertEquals(0, NoteOrder.pageOffset(49, 121))
        assertEquals(50, NoteOrder.pageOffset(50, 121))
        assertEquals(50, NoteOrder.pageOffset(99, 121))
        assertEquals(100, NoteOrder.pageOffset(100, 121))
        assertEquals(100, NoteOrder.pageOffset(120, 121))
    }

    private fun note(id: String, created: Long): Note = Note(id, created, "body: $id")
}
