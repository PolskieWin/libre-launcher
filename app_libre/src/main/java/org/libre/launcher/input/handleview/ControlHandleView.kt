package org.libre.launcher.input.handleview

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.core.content.res.ResourcesCompat
import org.libre.launcher.R
import org.libre.launcher.input.buttons.ControlInterface
import kotlin.math.abs

class ControlHandleView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val mDrawable: Drawable? =
        ResourcesCompat.getDrawable(resources, R.drawable.ic_view_handle, context.theme)
    private var mView: ControlInterface? = null
    private var mXOffset: Float = 0f
    private var mYOffset: Float = 0f

    private val mPositionListener = ViewTreeObserver.OnPreDrawListener {
        val current = mView
        if (current == null || !current.controlView.isShown) {
            hide()
            return@OnPreDrawListener true
        }
        positionHandle(current.controlView)
        true
    }

    init {
        val size = resources.getDimensionPixelOffset(R.dimen._22sdp)
        mDrawable?.setBounds(0, 0, size, size)
        layoutParams = ViewGroup.LayoutParams(size, size)
        background = mDrawable
        translationZ = 10.5f
        visibility = GONE
    }

    private fun positionHandle(target: View) {
        var nextX = target.x + target.width
        var nextY = target.y + target.height
        val p = parent as? ViewGroup
        if (p != null) {
            val maxX = maxOf(0f, (p.width - width).toFloat())
            val maxY = maxOf(0f, (p.height - height).toFloat())
            nextX = nextX.coerceIn(0f, maxX)
            nextY = nextY.coerceIn(0f, maxY)
        }
        if (abs(x - nextX) >= 0.5f) x = nextX
        if (abs(y - nextY) >= 0.5f) y = nextY
    }

    fun setControlButton(controlInterface: ControlInterface?) {
        mView?.controlView?.viewTreeObserver?.removeOnPreDrawListener(mPositionListener)
        if (controlInterface == null) {
            hide()
            return
        }
        visibility = VISIBLE
        mView = controlInterface
        controlInterface.controlView.viewTreeObserver.addOnPreDrawListener(mPositionListener)
        positionHandle(controlInterface.controlView)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val current = mView ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                mXOffset = event.x
                mYOffset = event.y
            }
            MotionEvent.ACTION_MOVE -> {
                val minSize = 24f * resources.displayMetrics.density
                val target = current.controlView
                val rawNewX = x + event.x - mXOffset
                val rawNewY = y + event.y - mYOffset
                val newW = maxOf(minSize, rawNewX - target.x)
                val newH = maxOf(minSize, rawNewY - target.y)
                var newX = target.x + newW
                var newY = target.y + newH
                val p = parent as? ViewGroup
                if (p != null) {
                    newX = newX.coerceIn(0f, maxOf(0f, (p.width - width).toFloat()))
                    newY = newY.coerceIn(0f, maxOf(0f, (p.height - height).toFloat()))
                }
                x = newX
                y = newY
                current.properties.setWidth(newW)
                current.properties.setHeight(newH)
                current.regenerateDynamicCoordinates()
            }
        }
        return true
    }

    fun hide() {
        mView?.controlView?.viewTreeObserver?.removeOnPreDrawListener(mPositionListener)
        mView = null
        visibility = GONE
    }
}
