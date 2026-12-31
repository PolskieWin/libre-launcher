package org.libre.launcher.awt

import android.content.Context
import android.util.AttributeSet
import android.view.SurfaceHolder
import android.view.SurfaceView
import org.libre.launcher.game.platform.Platform

class AWTView @JvmOverloads constructor(
    ctx: Context,
    attrs: AttributeSet? = null
) : SurfaceView(ctx, attrs), SurfaceHolder.Callback {

    init {
        holder.addCallback(this)
        post { refreshSize() }
    }

    private fun refreshSize() {
        val lp = layoutParams ?: return
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return

        if (h < w) {
            lp.width = AWT_CANVAS_WIDTH * h / AWT_CANVAS_HEIGHT
        } else {
            lp.height = AWT_CANVAS_HEIGHT * w / AWT_CANVAS_WIDTH
        }
        layoutParams = lp
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        refreshSize()
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        holder.setFixedSize(AWT_CANVAS_WIDTH, AWT_CANVAS_HEIGHT)
        Platform.PLATFORM.surfaceCreated(holder.surface)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        Platform.PLATFORM.surfaceDestroyed()
    }

    companion object {
        const val AWT_CANVAS_WIDTH = 1024
        const val AWT_CANVAS_HEIGHT = 768
    }
}
