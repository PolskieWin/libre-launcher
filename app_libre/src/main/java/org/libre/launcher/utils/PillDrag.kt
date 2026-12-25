package org.libre.launcher.utils

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView

/**
 * Shared behaviour for the floating HUD pills (telemetry readout, replay "Save Clip").
 *
 * - Text never wraps: a pill that gets squeezed by its parent used to collapse into a thin vertical strip.
 * - Dragging is clamped to the parent bounds, so a pill can no longer be thrown off-screen.
 * - The position is re-clamped whenever the parent or the pill is laid out again (rotation, resolution change).
 */
object PillDrag {
    private const val DRAG_SLOP_PX = 10f

    @JvmStatic
    fun lockSingleLine(tv: TextView) {
        tv.setSingleLine(true)
        tv.maxLines = 1
        tv.ellipsize = null
        tv.includeFontPadding = false
        tv.setHorizontallyScrolling(true)
    }

    @JvmStatic
    @SuppressLint("ClickableViewAccessibility")
    fun install(pill: View, onTap: (() -> Unit)?) {
        var dX = 0f
        var dY = 0f
        var startRawX = 0f
        var startRawY = 0f
        var dragging = false

        pill.setOnTouchListener { view, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    dX = view.x - event.rawX
                    dY = view.y - event.rawY
                    startRawX = event.rawX
                    startRawY = event.rawY
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (Math.abs(event.rawX - startRawX) > DRAG_SLOP_PX ||
                        Math.abs(event.rawY - startRawY) > DRAG_SLOP_PX
                    ) {
                        dragging = true
                    }
                    if (dragging) moveClamped(view, event.rawX + dX, event.rawY + dY)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragging) onTap?.invoke()
                    true
                }
                MotionEvent.ACTION_CANCEL -> true
                else -> false
            }
        }

        pill.addOnLayoutChangeListener { v, l, t, r, b, oldL, oldT, oldR, oldB ->
            if (r - l != oldR - oldL || b - t != oldB - oldT) v.post { moveClamped(v, v.x, v.y) }
        }
    }

    private fun moveClamped(view: View, x: Float, y: Float) {
        val parent = view.parent as? ViewGroup ?: return
        val maxX = (parent.width - view.width).toFloat().coerceAtLeast(0f)
        val maxY = (parent.height - view.height).toFloat().coerceAtLeast(0f)
        view.x = x.coerceIn(0f, maxX)
        view.y = y.coerceIn(0f, maxY)
    }
}
