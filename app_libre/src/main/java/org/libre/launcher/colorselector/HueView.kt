package org.libre.launcher.colorselector

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import org.libre.launcher.Tools

class HueView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val blackPaint = Paint().apply {
        color = Color.BLACK
        strokeWidth = Tools.dpToPx(3f)
    }
    private var mGamma: Bitmap? = null
    private var mHueSelectionListener: HueSelectionListener? = null
    private var mSelectionHue: Float = 0f
    private var mHeightHueRatio: Float = 0f
    private var mHueHeightRatio: Float = 0f
    private var mWidth: Float = 0f
    private var mHeight: Float = 0f
    private var mWidthThird: Float = 0f

    fun setHueSelectionListener(listener: HueSelectionListener?) {
        mHueSelectionListener = listener
    }

    fun setHue(hue: Float) {
        mSelectionHue = hue.coerceIn(0f, 360f)
        invalidate()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        mSelectionHue = (event.y * mHeightHueRatio).coerceIn(0f, 360f)
        invalidate()
        mHueSelectionListener?.onHueSelected(mSelectionHue)
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val gamma = mGamma ?: return
        if (gamma.isRecycled) return
        canvas.drawBitmap(gamma, 0f, 0f, null)
        val linePos = mSelectionHue * mHueHeightRatio
        canvas.drawLine(0f, linePos, mWidthThird, linePos, blackPaint)
        canvas.drawLine(mWidthThird * 2f, linePos, mWidth, linePos, blackPaint)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        mWidth = w.toFloat()
        mHeight = h.toFloat()
        mWidthThird = mWidth / 3f
        if (w > 0 && h > 0) {
            regenerateGammaBitmap(w, h)
        }
    }

    override fun onDetachedFromWindow() {
        mGamma?.let { if (!it.isRecycled) it.recycle() }
        mGamma = null
        super.onDetachedFromWindow()
    }

    protected fun regenerateGammaBitmap() {
        if (width > 0 && height > 0) regenerateGammaBitmap(width, height)
    }

    private fun regenerateGammaBitmap(w: Int, h: Int) {
        mGamma?.let { if (!it.isRecycled) it.recycle() }
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        mGamma = bmp
        val paint = Paint()
        val canvas = Canvas(bmp)
        mHeightHueRatio = 360f / mHeight
        mHueHeightRatio = mHeight / 360f
        val hsvFiller = floatArrayOf(0f, 1f, 1f)
        for (i in 0 until h) {
            hsvFiller[0] = i * mHeightHueRatio
            paint.color = Color.HSVToColor(hsvFiller)
            canvas.drawLine(0f, i.toFloat(), mWidth, i.toFloat(), paint)
        }
    }
}
