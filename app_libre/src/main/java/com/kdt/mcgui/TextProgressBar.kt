package com.kdt.mcgui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.widget.ProgressBar
import androidx.annotation.StringRes
import androidx.core.content.res.ResourcesCompat
import org.libre.launcher.R
import org.libre.launcher.utils.ThemeColors

class TextProgressBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.progressBarStyleHorizontal,
    defStyleRes: Int = 0
) : ProgressBar(context, attrs, defStyleAttr, defStyleRes) {

    private var mTextPadding: Int = 0
    private val mTextPaint: Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ThemeColors.get(context, com.google.android.material.R.attr.colorOnPrimaryContainer)
        flags = flags or Paint.FAKE_BOLD_TEXT_FLAG
    }
    private var mText: String = ""

    init {
        progressDrawable = ResourcesCompat.getDrawable(resources, R.drawable.view_text_progressbar, context.theme)
        progress = 35
    }

    @Synchronized
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val innerHeight = (height - paddingBottom - paddingTop).coerceAtLeast(1)
        mTextPaint.textSize = innerHeight * 0.55f
        val safeMax = max.coerceAtLeast(1)
        val rawX = (progress.toLong() * width.toLong() / safeMax.toLong()).toFloat() + mTextPadding
        val maxTextX = (width - mTextPaint.measureText(mText) - mTextPadding).coerceAtLeast(mTextPadding.toFloat())
        val xPos = rawX.coerceIn(mTextPadding.toFloat(), maxTextX)
        val yPos = (height / 2f) - ((mTextPaint.descent() + mTextPaint.ascent()) / 2f)
        canvas.drawText(mText, xPos, yPos, mTextPaint)
    }

    fun setText(@StringRes resid: Int) {
        setText(context.resources.getText(resid).toString())
    }

    fun setText(text: String?) {
        val next = text ?: ""
        if (mText != next) {
            mText = next
            invalidate()
        }
    }

    fun setTextPadding(padding: Int) {
        mTextPadding = padding
    }
}
