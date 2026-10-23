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

import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout

class AssistantRootLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {

    private val availableBounds = Rect()
    private val childBounds = Rect()

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        // FrameLayout applies asymmetric margins after centering instead of centering between them.
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child.visibility == View.GONE) continue
            val params = child.layoutParams as FrameLayout.LayoutParams
            availableBounds.set(
                paddingLeft + params.leftMargin,
                paddingTop + params.topMargin,
                right - left - paddingRight - params.rightMargin,
                bottom - top - paddingBottom - params.bottomMargin,
            )
            Gravity.apply(
                params.gravity.takeIf { it != -1 } ?: (Gravity.TOP or Gravity.START),
                child.measuredWidth,
                child.measuredHeight,
                availableBounds,
                childBounds,
                layoutDirection,
            )
            child.layout(childBounds.left, childBounds.top, childBounds.right, childBounds.bottom)
        }
    }
}
