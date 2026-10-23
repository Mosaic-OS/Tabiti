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
import android.util.AttributeSet
import android.view.View.MeasureSpec
import android.view.ViewOutlineProvider
import android.widget.ScrollView

class BoundedScrollView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : ScrollView(context, attrs, defStyleAttr) {

    init {
        // Parents disable clipChildren for animations, so scrolled content must be clipped here.
        outlineProvider = ViewOutlineProvider.BOUNDS
        clipToOutline = true
    }

    var maximumHeight: Int = Int.MAX_VALUE
        set(value) {
            val bounded = value.coerceAtLeast(0)
            if (field == bounded) return
            field = bounded
            requestLayout()
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (maximumHeight == Int.MAX_VALUE) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        val originalMode = MeasureSpec.getMode(heightMeasureSpec)
        val originalSize = MeasureSpec.getSize(heightMeasureSpec)
        val cappedSize = if (originalMode == MeasureSpec.UNSPECIFIED) {
            maximumHeight
        } else {
            minOf(originalSize, maximumHeight)
        }
        val cappedMode = if (
            originalMode == MeasureSpec.EXACTLY && originalSize <= maximumHeight
        ) {
            MeasureSpec.EXACTLY
        } else {
            MeasureSpec.AT_MOST
        }
        super.onMeasure(
            widthMeasureSpec,
            MeasureSpec.makeMeasureSpec(cappedSize, cappedMode),
        )
    }
}
