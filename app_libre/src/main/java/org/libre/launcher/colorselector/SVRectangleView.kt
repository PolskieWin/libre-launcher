package org.libre.launcher.colorselector

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import org.libre.launcher.Tools

class SVRectangleView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val mColorPaint = Paint().apply {
        color = Color.BLACK
        style = Paint.Style.FILL
    }
    private val mPointerPaint = Paint().apply {
        color = Color.BLACK
        strokeWidth = Tools.dpToPx(3f)
    }
    private val mPointerSize: Float = Tools.dpToPx(6f)
    private var mSvRectangle: Bitmap? = null
    private var mViewSize: RectF? = null
    private var mHeightInverted: Float = 0f
    private var mWidthInverted: Float = 0f
    private var mFingerPosX: Float = 0f
    private var mFingerPosY: Float = 0f
    internal var mRectSelectionListener: RectangleSelectionListener? = null

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        mFingerPosX = (event.x * mWidthInverted).coerceIn(0f, 1f)
        mFingerPosY = (event.y * mHeightInverted).coerceIn(0f, 1f)
        mRectSelectionListener?.onLuminosityIntensityChanged(mFingerPosY, mFingerPosX)
        invalidate()
        return true
    }

    fun setLuminosityIntensity(luminosity: Float, intensity: Float) {
        mFingerPosX = intensity.coerceIn(0f, 1f)
        mFingerPosY = luminosity.coerceIn(0f, 1f)
        invalidate()
    }

    fun setColor(color: Int, invalidate: Boolean) {
        mColorPaint.color = color
        if (invalidate) invalidate()
    }

    fun setRectSelectionListener(listener: RectangleSelectionListener?) {
        mRectSelectionListener = listener
    }

    protected fun drawPointer(canvas: Canvas, x: Float, y: Float) {
        canvas.drawLine(mPointerSize * 2f + x, y, mPointerSize + x, y, mPointerPaint)
        canvas.drawLine(x - mPointerSize * 2f, y, x - mPointerSize, y, mPointerPaint)
        canvas.drawLine(x, mPointerSize * 2f + y, x, mPointerSize + y, mPointerPaint)
        canvas.drawLine(x, y - mPointerSize * 2f, x, y - mPointerSize, mPointerPaint)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val viewSize = mViewSize ?: return
        val rectBmp = mSvRectangle ?: return
        if (rectBmp.isRecycled) return
        canvas.drawRect(viewSize, mColorPaint)
        canvas.drawBitmap(rectBmp, 0f, 0f, null)
        drawPointer(canvas, viewSize.right * mFingerPosX, viewSize.bottom * mFingerPosY)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (w <= 0 || h <= 0) return
        mViewSize = RectF(0f, 0f, w.toFloat(), h.toFloat())
        mWidthInverted = 1f / w.toFloat()
        mHeightInverted = 1f / h.toFloat()
        regenerateRectangle(w, h)
    }

    override fun onDetachedFromWindow() {
        mSvRectangle?.let { if (!it.isRecycled) it.recycle() }
        mSvRectangle = null
        super.onDetachedFromWindow()
    }

    protected fun regenerateRectangle() {
        if (width > 0 && height > 0) regenerateRectangle(width, height)
    }

    private fun regenerateRectangle(w: Int, h: Int) {
        val viewSize = mViewSize ?: return
        mSvRectangle?.let { if (!it.isRecycled) it.recycle() }
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        mSvRectangle = bmp
        val rectPaint = Paint()
        val canvas = Canvas(bmp)
        val h2f = h / 2f
        val w2f = w / 2f
        rectPaint.shader = LinearGradient(0f, h2f, w.toFloat(), h2f, Color.WHITE, 0, Shader.TileMode.CLAMP)
        canvas.drawRect(viewSize, rectPaint)
        rectPaint.shader = LinearGradient(w2f, 0f, w2f, h.toFloat(), Color.BLACK, 0, Shader.TileMode.CLAMP)
        canvas.drawRect(viewSize, rectPaint)
    }
}
