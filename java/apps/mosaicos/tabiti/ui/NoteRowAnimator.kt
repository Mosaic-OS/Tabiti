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
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import apps.mosaicos.tabiti.R

internal class NoteRowAnimator(val row: View) {
    private val card = row.findViewById<View>(R.id.note_card)
    private val background = row.findViewById<View>(R.id.note_swipe_background)
    private val deleteIcon = row.findViewById<View>(R.id.note_delete_icon)
    private val pinIcon = row.findViewById<View>(R.id.note_pin_icon)
    private val threshold = NoteSwipeThreshold()
    private var direction = NoteSwipe.NONE
    private var heightAnimator: ValueAnimator? = null
    private var disposed = false
    var busy = false
        private set

    fun drag(dx: Float, dy: Float, slop: Int) {
        card.translationX = dx
        val next = if (dx > 0f) NoteSwipe.DELETE else NoteSwipe.PIN
        if (direction != next) {
            direction = next
            background.setBackgroundResource(
                if (next == NoteSwipe.DELETE) R.drawable.bg_note_delete else R.drawable.bg_note_pin,
            )
            deleteIcon.visibility = if (next == NoteSwipe.DELETE) View.VISIBLE else View.INVISIBLE
            pinIcon.visibility = if (next == NoteSwipe.PIN) View.VISIBLE else View.INVISIBLE
        }
        background.visibility = if (dx == 0f) View.INVISIBLE else View.VISIBLE
        val icon = if (next == NoteSwipe.DELETE) deleteIcon else pinIcon
        val feedback = noteSwipeFeedback(dx, row.width, slop)
        val action = noteSwipe(dx, dy, row.width, slop)
        val previous = threshold.action
        val crossed = threshold.update(action)
        icon.alpha = feedback.alpha
        if (previous != action) cancelIconAnimations()
        if (action == NoteSwipe.NONE || !ValueAnimator.areAnimatorsEnabled()) {
            icon.scaleX = feedback.scale
            icon.scaleY = feedback.scale
        }
        if (crossed) {
            row.performHapticFeedback(
                if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE
                else HapticFeedbackConstants.CLOCK_TICK,
            )
            icon.scaleX = if (ValueAnimator.areAnimatorsEnabled()) 1.2f else 1f
            icon.scaleY = icon.scaleX
            if (ValueAnimator.areAnimatorsEnabled()) {
                icon.animate().scaleX(1f).scaleY(1f).setDuration(140L).start()
            }
        }
    }

    fun settle() {
        if (disposed || busy) return
        busy = true
        moveCard(0f, 200L) {
            resetFeedback()
            busy = false
        }
    }

    fun dismiss(action: NoteSwipe, gesture: Boolean, finished: () -> Unit) {
        if (disposed || busy || action == NoteSwipe.NONE) return
        busy = true
        cancelIconAnimations()
        row.isPressed = false
        if (!ValueAnimator.areAnimatorsEnabled()) {
            finished()
        } else if (gesture) {
            val target = if (action == NoteSwipe.DELETE) row.width.toFloat() else 0f
            val duration = if (action == NoteSwipe.DELETE) 180L else 200L
            moveCard(target, duration) { collapse(200L, finished) }
        } else {
            collapse(120L, finished)
        }
    }

    fun expand(width: Int, finished: () -> Unit) {
        if (disposed) return
        if (!ValueAnimator.areAnimatorsEnabled() || width <= 0) {
            finished()
            return
        }
        busy = true
        row.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val target = row.measuredHeight
        setHeight(0)
        row.alpha = 0f
        resize(0, target, 200L, true) {
            setHeight(ViewGroup.LayoutParams.WRAP_CONTENT)
            row.alpha = 1f
            busy = false
            finished()
        }
    }

    fun restore() {
        card.animate().withEndAction(null).cancel()
        heightAnimator?.removeAllListeners()
        heightAnimator?.cancel()
        heightAnimator = null
        card.translationX = 0f
        row.alpha = 1f
        setHeight(ViewGroup.LayoutParams.WRAP_CONTENT)
        resetFeedback()
        busy = false
    }

    fun dispose() {
        disposed = true
        restore()
        busy = true
    }

    private fun moveCard(target: Float, duration: Long, finished: () -> Unit) {
        if (!ValueAnimator.areAnimatorsEnabled() || card.translationX == target) {
            card.translationX = target
            finished()
            return
        }
        card.animate().translationX(target).setDuration(duration).setInterpolator(DecelerateInterpolator())
            .withEndAction { if (!disposed) finished() }.start()
    }

    private fun collapse(duration: Long, finished: () -> Unit) {
        if (!ValueAnimator.areAnimatorsEnabled() || row.height == 0) {
            finished()
            return
        }
        resize(row.height, 0, duration, false, finished)
    }

    private fun resize(from: Int, to: Int, duration: Long, entering: Boolean, finished: () -> Unit) {
        heightAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            this.duration = duration
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                val progress = it.animatedValue as Float
                setHeight((from + (to - from) * progress).toInt())
                row.alpha = if (entering) progress else 1f - progress
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    heightAnimator = null
                    if (!disposed) finished()
                }
            })
            start()
        }
    }

    private fun setHeight(height: Int) {
        row.layoutParams = row.layoutParams.apply { this.height = height }
    }

    private fun resetFeedback() {
        cancelIconAnimations()
        background.visibility = View.INVISIBLE
        threshold.update(NoteSwipe.NONE)
    }

    private fun cancelIconAnimations() {
        deleteIcon.animate().cancel()
        pinIcon.animate().cancel()
    }
}
