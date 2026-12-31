package com.kdt.mcgui

import android.content.Context
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import fr.spse.extended_view.ExtendedButton
import org.libre.launcher.R

class LauncherMenuButton @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : ExtendedButton(context, attrs) {

    init {
        setSettings()
    }

    private fun setSettings() {
        val res = context.resources
        val padding = res.getDimensionPixelSize(R.dimen._22sdp)
        compoundDrawablePadding = padding
        setPaddingRelative(padding, 0, 0, 0)
        gravity = Gravity.CENTER_VERTICAL
        setTextSize(TypedValue.COMPLEX_UNIT_PX, res.getDimensionPixelSize(R.dimen._12ssp).toFloat())

        val sizes = extendedViewData.sizeCompounds
        if (sizes.isNotEmpty()) {
            sizes[0] = res.getDimensionPixelSize(R.dimen._30sdp)
            extendedViewData.sizeCompounds = sizes
        }
        postProcessDrawables()
    }

    override fun performClick(): Boolean {
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        return super.performClick()
    }
}
