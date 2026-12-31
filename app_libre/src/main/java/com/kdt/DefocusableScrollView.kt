package com.kdt

import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.widget.ScrollView

/**
 * ScrollView that optionally ignores child focus requests (e.g. from EditText)
 * to prevent unwanted auto-scrolling jumps.
 */
class DefocusableScrollView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.scrollViewStyle,
    defStyleRes: Int = 0
) : ScrollView(context, attrs, defStyleAttr, defStyleRes) {

    var isKeepFocusing: Boolean = false

    override fun computeScrollDeltaToGetChildRectOnScreen(rect: Rect): Int {
        return if (!isKeepFocusing) 0 else super.computeScrollDeltaToGetChildRectOnScreen(rect)
    }
}
