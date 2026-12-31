package org.libre.launcher.telemetry

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import org.libre.launcher.R
import org.libre.launcher.Tools
import org.libre.launcher.utils.PillDrag
import org.libre.launcher.utils.ThemeColors
import java.util.Locale

@SuppressLint("ClickableViewAccessibility")
class TelemetryOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    private val tvDragHandle: TextView
    private val tvMetrics: TextView
    private val pillBackground: GradientDrawable
    private val lockDrawable: LockIconDrawable
    private val totalRamMb: Int

    private var isRunning = false
    private var isPositionLocked = false
    private var lastMetricsText: String = ""


    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!isRunning) return
            updateMetrics()
            postDelayed(this, 250)
        }
    }

    init {
        visibility = View.GONE
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isFocusable = false
        isFocusableInTouchMode = false
        descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS

        totalRamMb = try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            if (am != null) {
                val info = ActivityManager.MemoryInfo()
                am.getMemoryInfo(info)
                (info.totalMem / (1024L * 1024L)).toInt()
            } else {
                0
            }
        } catch (_: Throwable) {
            0
        }

        minimumWidth = 0
        minimumHeight = 0

        val padHorizontal = Tools.dpToPx(7f).toInt()
        val padVertical = Tools.dpToPx(3f).toInt()
        setPadding(padHorizontal, padVertical, padHorizontal, padVertical)

        // Compact floating pill wrapping text tightly with no filler space
        pillBackground = GradientDrawable().apply {
            cornerRadius = Tools.dpToPx(12f)
        }
        background = pillBackground

        lockDrawable = LockIconDrawable(Tools.dpToPx(10f).toInt())

        val monoTypeface = Typeface.MONOSPACE

        tvDragHandle = TextView(context).apply {
            text = "::"
            textSize = 10.5f
            gravity = Gravity.CENTER
            minimumWidth = 0
            minWidth = 0
            setPadding(0, 0, Tools.dpToPx(4f).toInt(), 0)
        }

        tvMetrics = TextView(context).apply {
            textSize = 10.5f
            setTypeface(monoTypeface, Typeface.BOLD)
            minimumWidth = 0
            minWidth = 0
            setPadding(0, 0, 0, 0)
            text = "-- FPS | 1% -- | --MB | --%"
        }

        PillDrag.lockSingleLine(tvDragHandle)
        PillDrag.lockSingleLine(tvMetrics)
        addView(
            tvDragHandle,
            LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        addView(
            tvMetrics,
            LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )

        applyThemeColors()
        setupDragTouch()
    }

    private fun applyLockVisual(locked: Boolean) {
        isPositionLocked = locked
        if (locked) {
            tvDragHandle.text = ""
            tvDragHandle.setCompoundDrawablesRelativeWithIntrinsicBounds(lockDrawable, null, null, null)
        } else {
            tvDragHandle.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, null, null)
            tvDragHandle.text = "::"
        }
        applyThemeColors()
    }

    fun applyThemeColors() {
        val surfaceContainer = ThemeColors.surfaceContainer(context)
        val themePrimary = ThemeColors.primary(context)
        val themeOnSurface = ThemeColors.onSurface(context)

        pillBackground.setColor(ColorUtils.setAlphaComponent(surfaceContainer, 0xE6))
        val strokeDp = if (isPositionLocked) 1.4f else 1f
        val strokeAlpha = if (isPositionLocked) 0x99 else 0x4D
        pillBackground.setStroke(
            Tools.dpToPx(strokeDp).toInt().coerceAtLeast(1),
            ColorUtils.setAlphaComponent(themePrimary, strokeAlpha)
        )
        val handleColor = ColorUtils.setAlphaComponent(themePrimary, if (isPositionLocked) 0xCC else 0x99)
        lockDrawable.setTintColor(handleColor)
        tvDragHandle.setTextColor(handleColor)
        tvMetrics.setTextColor(themeOnSurface)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        applyThemeColors()
    }

    private fun setupDragTouch() {
        PillDrag.install(
            this,
            "telemetry_pill",
            true,
            R.string.telemetry_pill_locked,
            R.string.telemetry_pill_unlocked,
            { locked -> applyLockVisual(locked) },
            null
        )
    }

    fun start() {
        applyThemeColors()
        if (isRunning) return
        isRunning = true
        visibility = View.VISIBLE
        post(pollRunnable)
    }

    fun stop() {
        isRunning = false
        visibility = View.GONE
        removeCallbacks(pollRunnable)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        stop()
    }

    fun updateMetrics() {
        val snap = LibreTelemetry.getSnapshot()

        val fpsText = if (snap.fps > 0f) {
            String.format(Locale.ROOT, "%d FPS | 1%% %d", Math.round(snap.fps), Math.round(snap.onePercentLow))
        } else {
            "-- FPS | 1% --"
        }

        val ramUsed = snap.ramUsedMb.coerceAtLeast(0)
        val ramText = "${ramUsed}MB"
        val ramPctText = if (totalRamMb > 0 && ramUsed > 0) {
            val pct = ((ramUsed.toLong() * 100L) / totalRamMb.toLong()).toInt().coerceIn(0, 100)
            "${pct}%"
        } else {
            "--%"
        }

        val formatted = String.format(
            Locale.ROOT,
            "%s | %s | %s",
            fpsText,
            ramText,
            ramPctText
        )
        if (formatted != lastMetricsText) {
            lastMetricsText = formatted
            tvMetrics.text = formatted
        }
    }

    private class LockIconDrawable(private val sizePx: Int) : Drawable() {
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (sizePx * 0.13f).coerceAtLeast(1f)
            strokeCap = Paint.Cap.ROUND
        }
        private val rect = RectF()

        fun setTintColor(color: Int) {
            fillPaint.color = color
            strokePaint.color = color
            invalidateSelf()
        }

        override fun draw(canvas: Canvas) {
            val b = bounds
            val w = b.width().toFloat()
            val h = b.height().toFloat()
            if (w <= 0f || h <= 0f) return
            val cx = b.left + w * 0.5f

            val bw = w * 0.72f
            val bh = h * 0.48f
            val bodyTop = b.top + h * 0.44f
            rect.set(cx - bw * 0.5f, bodyTop, cx + bw * 0.5f, bodyTop + bh)
            canvas.drawRoundRect(rect, w * 0.12f, w * 0.12f, fillPaint)

            val sr = w * 0.21f
            val arcTop = b.top + h * 0.12f
            rect.set(cx - sr, arcTop, cx + sr, bodyTop + h * 0.08f)
            canvas.drawArc(rect, 180f, 180f, false, strokePaint)
        }

        override fun getIntrinsicWidth(): Int = sizePx
        override fun getIntrinsicHeight(): Int = sizePx
        override fun setAlpha(alpha: Int) {
            fillPaint.alpha = alpha
            strokePaint.alpha = alpha
        }
        override fun setColorFilter(colorFilter: ColorFilter?) {
            fillPaint.colorFilter = colorFilter
            strokePaint.colorFilter = colorFilter
        }
        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}
