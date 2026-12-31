package com.kdt.mcgui

import android.content.Context
import android.util.AttributeSet
import android.util.TypedValue
import com.google.android.material.button.MaterialButton
import org.libre.launcher.R

/** Material 3 filled button, kept under its old name so existing layouts keep working. */
class MineButton @JvmOverloads constructor(
    ctx: Context,
    attrs: AttributeSet? = null
) : MaterialButton(ctx, attrs) {

    init {
        init()
    }

    fun init() {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimensionPixelSize(R.dimen._13ssp).toFloat())
    }
}
