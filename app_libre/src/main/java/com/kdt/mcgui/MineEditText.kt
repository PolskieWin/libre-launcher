package com.kdt.mcgui

import android.content.Context
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatEditText
import org.libre.launcher.R

class MineEditText @JvmOverloads constructor(
    ctx: Context,
    attrs: AttributeSet? = null
) : AppCompatEditText(ctx, attrs) {

    init {
        init()
    }

    fun init() {
        setBackgroundResource(R.drawable.bg_input_field)
    }
}
