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

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs

internal class NoteSwipeListener(
    private val animation: NoteRowAnimator,
    private val swipe: (NoteSwipe) -> Unit,
) : View.OnTouchListener {
    private var startX = 0f
    private var startY = 0f
    private var tracking = false
    private var dragging = false
    private var intercepting = false

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouch(view: View, event: MotionEvent): Boolean {
        if (animation.busy) {
            tracking = false
            releaseParent(view)
            return true
        }
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            startX = event.rawX
            startY = event.rawY
            tracking = true
            dragging = false
            return true
        }
        if (!tracking) return true
        if (event.pointerCount > 1 || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            cancel(view)
            return true
        }
        val slop = ViewConfiguration.get(view.context).scaledTouchSlop
        val dx = event.rawX - startX
        val dy = event.rawY - startY
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                if (abs(dy) > slop && abs(dy) >= abs(dx)) {
                    cancel(view)
                    return true
                }
                if (!dragging && abs(dx) > slop && abs(dx) > abs(dy) * 1.5f) {
                    dragging = true
                    intercepting = true
                    view.parent.requestDisallowInterceptTouchEvent(true)
                }
                if (dragging) animation.drag(dx, dy, slop)
            }
            MotionEvent.ACTION_UP -> {
                val action = if (dragging) noteSwipe(dx, dy, view.width, slop) else NoteSwipe.NONE
                val click = !dragging && abs(dx) <= slop && abs(dy) <= slop
                tracking = false
                releaseParent(view)
                when {
                    action != NoteSwipe.NONE -> swipe(action)
                    click -> view.performClick()
                    else -> animation.settle()
                }
            }
        }
        return true
    }

    private fun cancel(view: View) {
        tracking = false
        releaseParent(view)
        animation.settle()
    }

    private fun releaseParent(view: View) {
        if (!intercepting) return
        intercepting = false
        view.parent?.requestDisallowInterceptTouchEvent(false)
    }
}
