package org.libre.launcher.colorselector

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import top.defaults.checkerboarddrawable.CheckerboardDrawable

class ColorSideBySideView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val mPaint = Paint()
    private val mCheckerboardDrawable: CheckerboardDrawable = CheckerboardDrawable.create()
    private var mColor: Int = 0
    private var mAlphaColor: Int = 0
    private var mWidth: Float = 0f
    private var mHeight: Float = 0f
    private var mHalfHeight: Float = 0f

    fun setColor(color: Int) {
        mColor = ColorSelector.setAlpha(color, 0xFF)
        mAlphaColor = color
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        mCheckerboardDrawable.draw(canvas)
        mPaint.color = mColor
        canvas.drawRect(0f, 0f, mWidth, mHalfHeight, mPaint)
        mPaint.color = mAlphaColor
        canvas.drawRect(0f, mHalfHeight, mWidth, mHeight, mPaint)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        mHalfHeight = h / 2f
        mWidth = w.toFloat()
        mHeight = h.toFloat()
    }
}
