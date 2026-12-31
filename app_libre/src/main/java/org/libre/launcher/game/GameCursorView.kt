package org.libre.launcher.game

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.View
import org.libre.launcher.game.platform.Platform
import org.libre.launcher.game.platform.cursor.PlatformCursorImplementor
import org.libre.launcher.utils.cursor.CursorStyle

/**
 * Draws the platform cursor on screen, skipping redundant redraws when pixel coordinates
 * have not changed.
 */
class GameCursorView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
    defStyleRes: Int = 0
) : View(context, attrs, defStyleAttr, defStyleRes), PlatformCursorImplementor {

    private val customCursorPaint = Paint()
    private val cursorDrawable: Drawable = CursorStyle.load(context).apply {
        callback = this@GameCursorView
    }
    private var noDraw: Boolean = false
    private var mouseScale: Float = 1f
    private var mLastDrawX: Int = Int.MIN_VALUE
    private var mLastDrawY: Int = Int.MIN_VALUE

    override fun verifyDrawable(who: Drawable): Boolean = who === cursorDrawable || super.verifyDrawable(who)

    override fun invalidateDrawable(who: Drawable) {
        if (who === cursorDrawable) invalidate() else super.invalidateDrawable(who)
    }

    override fun onDraw(canvas: Canvas) {
        if (noDraw) return
        val gv = parent as? GameView ?: return
        val dx = gv.mapWindowToViewX(Platform.cursorX).toInt()
        val dy = gv.mapWindowToViewY(Platform.cursorY).toInt()
        mLastDrawX = dx
        mLastDrawY = dy
        canvas.translate(dx.toFloat(), dy.toFloat())
        canvas.scale(mouseScale, mouseScale)
        val cursor = Platform.getCursor()
        if (cursor == null) {
            cursorDrawable.draw(canvas)
        } else {
            canvas.drawBitmap(cursor.bitmap, -cursor.hotX.toFloat(), -cursor.hotY.toFloat(), customCursorPaint)
        }
    }

    override fun onCursorPosition() {
        if (noDraw || visibility != VISIBLE) return
        val gv = parent as? GameView
        if (gv != null) {
            val dx = gv.mapWindowToViewX(Platform.cursorX).toInt()
            val dy = gv.mapWindowToViewY(Platform.cursorY).toInt()
            if (dx == mLastDrawX && dy == mLastDrawY) return
            mLastDrawX = dx
            mLastDrawY = dy
        }
        postInvalidateOnAnimation()
    }

    override fun onCursorChanged() {
        postInvalidateOnAnimation()
    }

    override fun onGrabState(isGrabbing: Boolean) {
        if (noDraw == isGrabbing) return
        noDraw = isGrabbing
        mLastDrawX = Int.MIN_VALUE
        mLastDrawY = Int.MIN_VALUE
        invalidate()
    }

    fun setCursorScale(scale: Float) {
        mouseScale = scale
    }
}
