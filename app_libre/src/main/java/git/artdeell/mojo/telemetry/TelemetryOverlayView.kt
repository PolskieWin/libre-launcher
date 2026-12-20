package git.artdeell.mojo.telemetry

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import git.artdeell.mojo.Tools
import git.artdeell.mojo.utils.ThemeColors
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
    private val totalRamMb: Int

    private var isRunning = false

    // Touch Dragging state
    private var dX = 0f
    private var dY = 0f
    private var startRawX = 0f
    private var startRawY = 0f
    private var isDragging = false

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

        val padHorizontal = Tools.dpToPx(12f).toInt()
        val padVertical = Tools.dpToPx(6f).toInt()
        setPadding(padHorizontal, padVertical, padHorizontal, padVertical)

        // Floating pill design with static styling driven by the active Material 3 theme
        pillBackground = GradientDrawable().apply {
            cornerRadius = Tools.dpToPx(18f)
        }
        background = pillBackground

        val monoTypeface = Typeface.MONOSPACE

        tvDragHandle = TextView(context).apply {
            text = "::: "
            textSize = 12f
            gravity = Gravity.CENTER
        }

        tvMetrics = TextView(context).apply {
            textSize = 11f
            setTypeface(monoTypeface, Typeface.BOLD)
            text = "-- FPS | 1% -- | ---MB | --%"
        }

        addView(tvDragHandle)
        addView(tvMetrics)

        applyThemeColors()
        setupDragTouch()
    }

    fun applyThemeColors() {
        val surfaceContainer = ThemeColors.surfaceContainer(context)
        val themePrimary = ThemeColors.primary(context)
        val themeOnSurface = ThemeColors.onSurface(context)

        pillBackground.setColor(ColorUtils.setAlphaComponent(surfaceContainer, 0xE6))
        pillBackground.setStroke(
            Tools.dpToPx(1.2f).toInt(),
            ColorUtils.setAlphaComponent(themePrimary, 0x4D)
        )
        tvDragHandle.setTextColor(ColorUtils.setAlphaComponent(themePrimary, 0x99))
        tvMetrics.setTextColor(themeOnSurface)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        applyThemeColors()
    }

    private fun setupDragTouch() {
        setOnTouchListener { view, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    dX = view.x - event.rawX
                    dY = view.y - event.rawY
                    startRawX = event.rawX
                    startRawY = event.rawY
                    isDragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val moveX = Math.abs(event.rawX - startRawX)
                    val moveY = Math.abs(event.rawY - startRawY)
                    if (moveX > 10 || moveY > 10) {
                        isDragging = true
                        view.animate()
                            .x(event.rawX + dX)
                            .y(event.rawY + dY)
                            .setDuration(0)
                            .start()
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!isDragging) {
                        view.performClick()
                    }
                    true
                }
                else -> false
            }
        }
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

        tvMetrics.text = String.format(
            Locale.ROOT,
            "%s | %s | %s",
            fpsText,
            ramText,
            ramPctText
        )
    }
}
