package org.libre.launcher.colorselector

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.core.math.MathUtils
import org.libre.launcher.Tools
import top.defaults.checkerboarddrawable.CheckerboardDrawable

class AlphaView @JvmOverloads constructor(
    ctx: Context,
    attrs: AttributeSet? = null
) : View(ctx, attrs) {

    private val mCheckerboardDrawable: Drawable = CheckerboardDrawable.create()
    private val mShaderPaint = Paint()
    private val mBlackPaint = Paint().apply {
        strokeWidth = Tools.dpToPx(3f)
        color = Color.BLACK
    }
    private val mViewSize = RectF(0f, 0f, 0f, 0f)
    private var mAlphaSelectionListener: AlphaSelectionListener? = null
    private var mSelectedAlpha: Int = 0
    private var mAlphaDiv: Float = 0f
    private var mScreenDiv: Float = 0f
    private var mWidthThird: Float = 0f

    fun setAlphaSelectionListener(alphaSelectionListener: AlphaSelectionListener?) {
        mAlphaSelectionListener = alphaSelectionListener
    }

    fun setAlpha(alpha: Int) {
        mSelectedAlpha = alpha.coerceIn(0, 0xFF)
        invalidate()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        mSelectedAlpha = MathUtils.clamp(mAlphaDiv * event.y, 0f, 255f).toInt()
        mAlphaSelectionListener?.onAlphaSelected(mSelectedAlpha)
        invalidate()
        return true
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        mViewSize.right = w.toFloat()
        mViewSize.bottom = h.toFloat()
        if (h <= 0 || w <= 0) return
        mShaderPaint.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), 0, Color.WHITE, Shader.TileMode.CLAMP)
        mAlphaDiv = 255f / mViewSize.bottom
        mScreenDiv = mViewSize.bottom / 255f
        mWidthThird = mViewSize.right / 3f
    }

    override fun onDraw(canvas: Canvas) {
        mCheckerboardDrawable.draw(canvas)
        canvas.drawRect(mViewSize, mShaderPaint)
        val linePos = mSelectedAlpha * mScreenDiv
        canvas.drawLine(0f, linePos, mWidthThird, linePos, mBlackPaint)
        canvas.drawLine(mWidthThird * 2f, linePos, width.toFloat(), linePos, mBlackPaint)
    }
}
