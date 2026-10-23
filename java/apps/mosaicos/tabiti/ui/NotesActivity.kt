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

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.app.KeyguardManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import apps.mosaicos.tabiti.R
import java.text.DateFormat
import java.util.Date

class NotesActivity : Activity() {
    private lateinit var content: LinearLayout
    private lateinit var list: LinearLayout
    private lateinit var viewport: LinearLayout
    private lateinit var pinnedArea: LinearLayout
    private lateinit var pinnedList: LinearLayout
    private lateinit var pinnedHeader: TextView
    private lateinit var pinnedScroll: BoundedScrollView
    private val rows = mutableMapOf<String, Row>()
    private var headerAnimator: ValueAnimator? = null
    private var pinsShown = false
    private var renderVersion = 0
    private var undoVersion = 0
    private var store: NotesStore? = null
    private var offset = 0
    private var selected: Note? = null
    private var hasResumed = false
    private val handler = Handler(Looper.getMainLooper())
    private val expireUndo = Runnable {
        guarded {
            store?.expireDeletes(System.currentTimeMillis())
            if (selected == null) showList(false) else updateUndoBar()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContentView(R.layout.activity_notes)
        content = findViewById(R.id.notes_content)
        list = findViewById(R.id.notes_list)
        viewport = findViewById(R.id.notes_viewport)
        pinnedArea = findViewById(R.id.notes_pinned_area)
        pinnedList = findViewById(R.id.notes_pinned_list)
        pinnedHeader = findViewById(R.id.notes_pinned_header)
        pinnedScroll = findViewById(R.id.notes_pinned_scroll)
        pinnedScroll.maximumHeight = 0
        viewport.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updatePinnedLimit() }
        pinnedHeader.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updatePinnedLimit() }
        onClick(R.id.tool_screen_back) { if (selected == null) finish() else showList() }
        onClick(R.id.notes_history) {
            startActivity(Intent(this, AssistantActivity::class.java).putExtra("OPEN_HISTORY", true))
            finish()
        }
        onClick(R.id.notes_previous) { offset -= NoteOrder.PAGE_SIZE; showList() }
        onClick(R.id.notes_next) { offset += NoteOrder.PAGE_SIZE; showList() }
        onClick(R.id.notes_undo) {
            val now = System.currentTimeMillis()
            val restored = store?.pendingDeletes().orEmpty().filter { it.canUndo(now) }.map { it.id }.toSet()
            store?.undoDeletes(now)
            if (selected == null) showList(false, restored, true) else updateUndoBar()
        }
        if (!unlocked()) {
            finish()
            return
        }
        runCatching {
            store = NotesStore(this)
            store?.expireDeletes(System.currentTimeMillis())
            offset = savedInstanceState?.getInt("offset", 0)?.coerceAtLeast(0) ?: 0
            val id = if (savedInstanceState == null) intent.getStringExtra(EXTRA_NOTE)
                else savedInstanceState.getString(EXTRA_NOTE)
            val note = id?.let { store?.get(it) }
            if (note == null) showList() else detail(note)
        }.onFailure { failure() }
    }

    private fun showList(
        bottom: Boolean = true,
        entering: Set<String> = emptySet(),
        animateChanges: Boolean = false,
        reveal: String? = null,
    ) {
        val version = ++renderVersion
        val scroll = findViewById<ScrollView>(R.id.tool_screen_scroll)
        val previousY = scroll.scrollY
        selected = null
        content.gravity = Gravity.BOTTOM
        findViewById<View>(R.id.notes_error).visibility = View.GONE
        findViewById<View>(R.id.notes_detail).visibility = View.GONE
        findViewById<View>(R.id.notes_list_pane).visibility = View.VISIBLE
        runCatching {
            val count = store?.countUnpinned() ?: 0
            offset = NoteOrder.pageOffset(offset, count)
            val notes = store?.list(offset).orEmpty()
            findViewById<View>(R.id.notes_empty).visibility = if (notes.isEmpty()) View.VISIBLE else View.GONE
            updateRows(notes, entering, reveal)
            updatePinnedArea(animateChanges)
            findViewById<View>(R.id.notes_previous).visibility = if (offset > 0) View.VISIBLE else View.GONE
            findViewById<View>(R.id.notes_next).visibility =
                if (offset + NoteOrder.PAGE_SIZE < count) View.VISIBLE else View.GONE
            updateUndoBar()
            scroll.post {
                if (!isFinishing && selected == null && version == renderVersion) {
                    if (bottom) scroll.fullScroll(View.FOCUS_DOWN)
                    else if (reveal == null) scroll.scrollTo(0, previousY)
                }
            }
        }.onFailure { failure() }
    }

    private fun updateRows(notes: List<Note>, entering: Set<String>, reveal: String?) {
        val version = renderVersion
        val current = notes.associateBy { it.id }
        val iterator = rows.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (current[entry.key] == entry.value.note) continue
            val animation = entry.value.animation
            animation.dispose()
            (animation.row.parent as? ViewGroup)?.removeView(animation.row)
            iterator.remove()
        }
        for ((parent, items) in listOf(pinnedList to notes.filter { it.pinned }, list to notes.filter { !it.pinned })) {
            items.forEachIndexed { index, note ->
                val existing = rows[note.id]
                val entry = existing ?: createRow(note, parent).also { rows[note.id] = it }
                val row = entry.animation.row
                if (parent.indexOfChild(row) != index) {
                    (row.parent as? ViewGroup)?.removeView(row)
                    parent.addView(row, index)
                }
                if (existing == null && note.id in entering) entry.animation.expand(list.width) {
                    if (note.id == reveal) row.post {
                        if (version == renderVersion && row.isAttachedToWindow) {
                            row.requestRectangleOnScreen(Rect(0, 0, row.width, row.height), true)
                        }
                    }
                }
            }
        }
    }

    private fun createRow(note: Note, parent: LinearLayout): Row {
        val row = layoutInflater.inflate(R.layout.item_assistant_note, parent, false)
        val animation = NoteRowAnimator(row)
        row.findViewById<TextView>(R.id.note_preview).text = note.body.take(200)
        row.findViewById<TextView>(R.id.note_date).text = date(note)
        row.findViewById<ImageView>(R.id.note_pin_icon).setImageResource(
            if (note.pinned) R.drawable.ic_note_unpin else R.drawable.ic_note_pin,
        )
        row.contentDescription = listOfNotNull(
            note.body.take(200), date(note),
            if (note.pinned) getString(R.string.notes_pinned) else null,
        ).joinToString(", ")
        row.setOnClickListener { if (!animation.busy) guarded { detail(note) } }
        row.setOnTouchListener(NoteSwipeListener(animation) { changeNote(note, animation, it, true) })
        row.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.addAction(AccessibilityNodeInfo.AccessibilityAction(
                    R.id.notes_action_delete, getString(R.string.notes_delete),
                ))
                info.addAction(AccessibilityNodeInfo.AccessibilityAction(
                    R.id.notes_action_pin,
                    getString(if (note.pinned) R.string.notes_unpin else R.string.notes_pin),
                ))
            }

            override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean =
                when (action) {
                    R.id.notes_action_delete -> { changeNote(note, animation, NoteSwipe.DELETE); true }
                    R.id.notes_action_pin -> { changeNote(note, animation, NoteSwipe.PIN); true }
                    else -> super.performAccessibilityAction(host, action, args)
                }
        }
        return Row(note, animation)
    }

    private fun changeNote(
        note: Note,
        animation: NoteRowAnimator,
        action: NoteSwipe,
        gesture: Boolean = false,
    ) = guarded {
        animation.dismiss(action, gesture) {
            guarded {
                try {
                    when (action) {
                        NoteSwipe.DELETE -> {
                            val flags = AccessibilityManager.FLAG_CONTENT_TEXT or
                                AccessibilityManager.FLAG_CONTENT_CONTROLS
                            val timeout = getSystemService(AccessibilityManager::class.java)
                                ?.getRecommendedTimeoutMillis(NoteOrder.UNDO_MILLIS, flags) ?: NoteOrder.UNDO_MILLIS
                            check(store?.stageDelete(note.id, System.currentTimeMillis() + timeout) == true)
                            showList(false, animateChanges = true)
                        }
                        NoteSwipe.PIN -> {
                            check(store?.setPinned(note.id, !note.pinned) == true)
                            if (note.pinned) offset = store?.pageContaining(note) ?: offset
                            showList(false, setOf(note.id), true, if (note.pinned) note.id else null)
                            if (!note.pinned) pinnedScroll.scrollTo(0, 0)
                        }
                        NoteSwipe.NONE -> Unit
                    }
                } finally {
                    if (rows[note.id]?.animation === animation) animation.restore()
                }
            }
        }
    }

    private fun updatePinnedLimit() {
        pinnedScroll.maximumHeight = pinnedNotesHeightCap(viewport.height, pinnedHeader.height)
    }

    private fun updatePinnedArea(animate: Boolean) {
        val show = pinnedList.childCount > 0
        if (show == pinsShown && (animate || headerAnimator == null)) return
        pinsShown = show
        headerAnimator?.removeAllListeners()
        headerAnimator?.cancel()
        headerAnimator = null
        if (!animate || !ValueAnimator.areAnimatorsEnabled()) {
            pinnedArea.visibility = if (show) View.VISIBLE else View.GONE
            pinnedHeader.layoutParams = pinnedHeader.layoutParams.apply { height = ViewGroup.LayoutParams.WRAP_CONTENT }
            pinnedHeader.alpha = 1f
            updatePinnedLimit()
            return
        }
        val from = if (pinnedArea.visibility == View.VISIBLE) pinnedHeader.height else 0
        pinnedArea.visibility = View.VISIBLE
        pinnedHeader.measure(
            View.MeasureSpec.makeMeasureSpec(list.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val target = if (show) pinnedHeader.measuredHeight else 0
        pinnedHeader.layoutParams = pinnedHeader.layoutParams.apply { height = from }
        headerAnimator = ValueAnimator.ofInt(from, target).apply {
            duration = 200L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                pinnedHeader.layoutParams = pinnedHeader.layoutParams.apply { height = it.animatedValue as Int }
                pinnedHeader.alpha = if (show) it.animatedFraction else 1f - it.animatedFraction
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    headerAnimator = null
                    pinnedArea.visibility = if (pinsShown) View.VISIBLE else View.GONE
                    pinnedHeader.layoutParams = pinnedHeader.layoutParams.apply {
                        height = ViewGroup.LayoutParams.WRAP_CONTENT
                    }
                    pinnedHeader.alpha = 1f
                    updatePinnedLimit()
                }
            })
            start()
        }
    }

    private fun updateUndoBar() {
        handler.removeCallbacks(expireUndo)
        val now = System.currentTimeMillis()
        val pending = store?.pendingDeletes().orEmpty()
        val undoable = pending.count { it.canUndo(now) }
        val bar = findViewById<View>(R.id.notes_undo_bar)
        if (undoable == 0) {
            undoVersion++
            bar.animate().cancel()
            bar.visibility = View.GONE
            bar.alpha = 1f
            bar.translationY = 0f
        } else if (bar.visibility != View.VISIBLE) {
            val version = ++undoVersion
            bar.visibility = View.VISIBLE
            if (ValueAnimator.areAnimatorsEnabled()) {
                bar.alpha = 0f
                bar.post {
                    if (!isFinishing && version == undoVersion) {
                        bar.translationY = bar.height.toFloat()
                        bar.animate().translationY(0f).alpha(1f).setDuration(180L)
                            .setInterpolator(DecelerateInterpolator()).start()
                    }
                }
            }
        }
        findViewById<TextView>(R.id.notes_deleted).text =
            resources.getQuantityString(R.plurals.notes_deleted, undoable, undoable)
        pending.minOfOrNull { it.deletedUntil }?.let {
            handler.postDelayed(expireUndo, (it - now).coerceAtLeast(1L))
        }
    }

    private fun discardRows() {
        renderVersion++
        rows.values.forEach { it.animation.dispose() }
        rows.clear()
        list.removeAllViews()
        pinnedList.removeAllViews()
        headerAnimator?.removeAllListeners()
        headerAnimator?.cancel()
        headerAnimator = null
        pinnedArea.visibility = View.GONE
        pinsShown = false
        pinnedHeader.layoutParams = pinnedHeader.layoutParams.apply { height = ViewGroup.LayoutParams.WRAP_CONTENT }
        pinnedHeader.alpha = 1f
    }

    private fun detail(note: Note) {
        discardRows()
        selected = note
        content.gravity = Gravity.TOP
        updateUndoBar()
        findViewById<View>(R.id.notes_error).visibility = View.GONE
        findViewById<View>(R.id.notes_list_pane).visibility = View.GONE
        findViewById<View>(R.id.notes_detail).visibility = View.VISIBLE
        findViewById<TextView>(R.id.notes_date).text = date(note)
        findViewById<TextView>(R.id.notes_body).text = note.body
        onClick(R.id.notes_copy) {
            getSystemService(ClipboardManager::class.java)?.setPrimaryClip(
                ClipData.newPlainText(getString(R.string.notes_title), note.body)
            )
        }
        onClick(R.id.notes_share) {
            val share = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, note.body)
            startActivity(Intent.createChooser(share, getString(R.string.notes_share)))
        }
        onClick(R.id.notes_delete) {
            AlertDialog.Builder(this).setTitle(R.string.notes_delete).setMessage(R.string.notes_delete_confirm)
                .setPositiveButton(R.string.notes_delete) { _, _ ->
                    if (!unlocked()) {
                        finish()
                        return@setPositiveButton
                    }
                    runCatching {
                        check(store?.delete(note.id) == true)
                        showList()
                    }.onFailure { failure() }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
        scrollToTop()
    }

    private fun scrollToTop() {
        findViewById<ScrollView>(R.id.tool_screen_scroll).post {
            if (!isFinishing) findViewById<ScrollView>(R.id.tool_screen_scroll).scrollTo(0, 0)
        }
    }

    private fun onClick(id: Int, action: () -> Unit) {
        findViewById<View>(id).setOnClickListener {
            guarded(action)
        }
    }

    private fun guarded(action: () -> Unit) {
        if (!unlocked()) finish() else runCatching(action).onFailure { failure() }
    }

    override fun onResume() {
        super.onResume()
        if (hasResumed && store != null) guarded {
            store?.expireDeletes(System.currentTimeMillis())
            if (selected == null) showList(false) else updateUndoBar()
        }
        hasResumed = true
    }

    private fun date(note: Note): String = DateFormat.getDateTimeInstance().format(Date(note.created))
    private fun unlocked(): Boolean =
        getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false

    private fun failure() { findViewById<View>(R.id.notes_error).visibility = View.VISIBLE }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("offset", offset)
        outState.putString(EXTRA_NOTE, selected?.id)
    }

    override fun onStop() {
        handler.removeCallbacks(expireUndo)
        discardRows()
        undoVersion++
        findViewById<View>(R.id.notes_undo_bar).apply {
            animate().cancel()
            alpha = 1f
            translationY = 0f
        }
        if (!unlocked()) {
            viewport.visibility = View.GONE
            finish()
        }
        super.onStop()
    }

    override fun onDestroy() {
        handler.removeCallbacks(expireUndo)
        discardRows()
        store?.close()
        super.onDestroy()
    }

    private class Row(val note: Note, val animation: NoteRowAnimator)

    companion object { const val EXTRA_NOTE = "note_id" }
}
