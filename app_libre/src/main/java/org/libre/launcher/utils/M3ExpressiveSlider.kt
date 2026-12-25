package org.libre.launcher.utils

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.ViewGroup
import android.widget.SeekBar
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Shared Material 3 Expressive slider styling helper and drawables.
 *
 * Renders:
 * - 16dp rounded active & inactive tracks with a 5dp gap on each side of the thumb
 * - 4dp x 34dp vertical pill handle (3dp x 36dp while pressed/dragged)
 * - Subtle 4dp stop indicator dot at the trailing edge of the inactive track
 * - Dynamic M3 theme color attributes (syncs with Copper, Amethyst, Basalt, Lapis, Custom, Dynamic)
 * - Zero clipping on the SeekBar and its immediate parent containers
 */
object M3ExpressiveSlider {

    private fun dp(context: Context, value: Float): Float =
        value * context.resources.displayMetrics.density

    @JvmStatic
    @JvmOverloads
    fun apply(seekBar: SeekBar, keepCustomTrack: Boolean = false) {
        val ctx = seekBar.context
        val minH = dp(ctx, 40f).roundToInt()
        val padH = dp(ctx, 10f).roundToInt()

        seekBar.splitTrack = false
        seekBar.minimumHeight = minH
        seekBar.thumbOffset = dp(ctx, 2f).roundToInt()
        seekBar.setPadding(max(seekBar.paddingLeft, padH), 0, max(seekBar.paddingRight, padH), 0)

        if (keepCustomTrack) {
            seekBar.thumb = M3ExpressiveThumbDrawable(ctx, hueVariant = true)
        } else {
            val track = M3ExpressiveTrackDrawable(ctx)
            seekBar.progressDrawable = track
            seekBar.thumb = M3ExpressiveThumbDrawable(ctx, hueVariant = false)
            syncTrackLevel(seekBar, track)
        }

        disableParentClipping(seekBar)
    }

    private fun syncTrackLevel(seekBar: SeekBar, track: Drawable) {
        val maxVal = seekBar.max
        val level = if (maxVal > 0) {
            ((seekBar.progress.toFloat() / maxVal.toFloat()) * 10000f).roundToInt().coerceIn(0, 10000)
        } else {
            0
        }
        track.level = level
    }

    private fun disableParentClipping(seekBar: SeekBar) {
        var current: ViewGroup? = seekBar.parent as? ViewGroup
        var depth = 0
        while (current != null && depth < 2) {
            current.clipChildren = false
            current.clipToPadding = false
            current = current.parent as? ViewGroup
            depth++
        }
    }

    class M3ExpressiveTrackDrawable(private val context: Context) : Drawable() {
        private val activePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = ThemeColors.primary(context)
        }
        private val inactivePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = ThemeColors.get(context, com.google.android.material.R.attr.colorSurfaceContainerHighest)
        }
        private val rect = RectF()

        override fun draw(canvas: Canvas) {
            val b = bounds
            if (b.width() <= 0 || b.height() <= 0) return

            val trackHeight = dp(context, 16f)
            val corner = trackHeight / 2f
            val centerY = b.centerY().toFloat()
            val top = centerY - trackHeight / 2f
            val bottom = centerY + trackHeight / 2f

            val fraction = (level / 10000f).coerceIn(0f, 1f)
            val thumbHalf = dp(context, 2f)
            val gap = dp(context, 5f)
            val thumbX = b.left + fraction * b.width()

            // Active (filled) track: rounded on both outer-left and inner-right ends
            val activeRight = (thumbX - thumbHalf - gap).coerceAtMost(b.right.toFloat())
            if (activeRight > b.left + dp(context, 1f)) {
                rect.set(b.left.toFloat(), top, activeRight, bottom)
                canvas.drawRoundRect(rect, corner, corner, activePaint)
            }

            // Inactive (unfilled) track: rounded on both inner-left and outer-right ends
            val inactiveLeft = (thumbX + thumbHalf + gap).coerceAtLeast(b.left.toFloat())
            if (b.right - inactiveLeft > dp(context, 1f)) {
                rect.set(inactiveLeft, top, b.right.toFloat(), bottom)
                canvas.drawRoundRect(rect, corner, corner, inactivePaint)
            }

            // Subtle trailing stop indicator dot
            if (fraction < 0.98f) {
                val dotRadius = dp(context, 2f)
                val dotCx = b.right - dp(context, 6f)
                if (dotCx - dotRadius > inactiveLeft) {
                    canvas.drawCircle(dotCx, centerY, dotRadius, activePaint)
                }
            }
        }

        override fun onLevelChange(level: Int): Boolean {
            invalidateSelf()
            return true
        }

        override fun setAlpha(alpha: Int) {
            activePaint.alpha = alpha
            inactivePaint.alpha = alpha
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            activePaint.colorFilter = colorFilter
            inactivePaint.colorFilter = colorFilter
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

        override fun getIntrinsicHeight(): Int = dp(context, 16f).roundToInt()
    }

    class M3ExpressiveThumbDrawable(
        private val context: Context,
        private val hueVariant: Boolean
    ) : Drawable() {
        private var pressed = false
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = if (hueVariant) 0xFFFFFFFF.toInt() else ThemeColors.primary(context)
        }
        private val strokePaint = if (hueVariant) {
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = dp(context, 1.5f)
                color = ThemeColors.onSurface(context)
            }
        } else {
            null
        }
        private val rect = RectF()

        override fun isStateful(): Boolean = true

        override fun onStateChange(state: IntArray): Boolean {
            var nowPressed = false
            for (s in state) {
                if (s == android.R.attr.state_pressed) {
                    nowPressed = true
                    break
                }
            }
            if (nowPressed != pressed) {
                pressed = nowPressed
                invalidateSelf()
                return true
            }
            return false
        }

        override fun draw(canvas: Canvas) {
            val b = bounds
            val w = dp(context, if (pressed) 3f else 4f)
            val h = dp(context, if (pressed) 36f else 34f)
            val cx = b.centerX().toFloat()
            val cy = b.centerY().toFloat()
            val radius = w / 2f
            rect.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
            canvas.drawRoundRect(rect, radius, radius, fillPaint)
            strokePaint?.let { canvas.drawRoundRect(rect, radius, radius, it) }
        }

        override fun getIntrinsicWidth(): Int = dp(context, 4f).roundToInt()

        override fun getIntrinsicHeight(): Int = dp(context, 36f).roundToInt()

        override fun setAlpha(alpha: Int) {
            fillPaint.alpha = alpha
            strokePaint?.alpha = alpha
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            fillPaint.colorFilter = colorFilter
            strokePaint?.colorFilter = colorFilter
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}
