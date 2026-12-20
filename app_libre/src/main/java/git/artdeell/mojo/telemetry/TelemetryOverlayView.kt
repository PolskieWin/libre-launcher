package git.artdeell.mojo.telemetry

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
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
    private val btnHibernate: TextView
    private val pillBackground: GradientDrawable
    private val btnBackground: GradientDrawable

    private var themePrimary: Int = Color.WHITE
    private var themeOnSurface: Int = Color.WHITE
    private var themeError: Int = Color.RED
    private var isDarkSurface: Boolean = true

    var onHibernateToggle: (() -> Unit)? = null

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
            postDelayed(this, 250) // Poll uncapped native swap-buffer F3 FPS every 250ms
        }
    }

    init {
        visibility = View.GONE
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isFocusable = false
        isFocusableInTouchMode = false
        descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS

        val padHorizontal = Tools.dpToPx(12f).toInt()
        val padVertical = Tools.dpToPx(6f).toInt()
        setPadding(padHorizontal, padVertical, padHorizontal, padVertical)

        // Floating pill design driven by the active Material 3 theme
        pillBackground = GradientDrawable().apply {
            cornerRadius = Tools.dpToPx(18f)
        }
        background = pillBackground

        val monoTypeface = Typeface.MONOSPACE

        // Drag handle indicator
        tvDragHandle = TextView(context).apply {
            text = "::: "
            textSize = 12f
            gravity = Gravity.CENTER
        }

        // Compact metrics: FPS | 1% LOW | RAM MB | TEMP / HEADROOM
        tvMetrics = TextView(context).apply {
            textSize = 11f
            setTypeface(monoTypeface, Typeface.BOLD)
            text = "-- FPS | 1% -- | --- MB | --"
        }

        btnBackground = GradientDrawable().apply {
            cornerRadius = Tools.dpToPx(12f)
        }

        // One-tap Hibernate toggle button
        btnHibernate = TextView(context).apply {
            text = " AFK "
            textSize = 10f
            setTypeface(monoTypeface, Typeface.BOLD)
            val btnPadH = Tools.dpToPx(8f).toInt()
            val btnPadV = Tools.dpToPx(3f).toInt()
            setPadding(btnPadH, btnPadV, btnPadH, btnPadV)
            background = btnBackground

            val lp = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = Tools.dpToPx(8f).toInt()
            }
            layoutParams = lp

            setOnClickListener {
                onHibernateToggle?.invoke()
            }
        }

        addView(tvDragHandle)
        addView(tvMetrics)
        addView(btnHibernate)

        applyThemeColors()
        setupDragTouch()
    }

    fun applyThemeColors() {
        val surfaceContainer = ThemeColors.surfaceContainer(context)
        themePrimary = ThemeColors.primary(context)
        themeOnSurface = ThemeColors.onSurface(context)
        themeError = ThemeColors.error(context)
        isDarkSurface = ColorUtils.calculateLuminance(surfaceContainer) < 0.5

        pillBackground.setColor(ColorUtils.setAlphaComponent(surfaceContainer, 0xE6))
        pillBackground.setStroke(
            Tools.dpToPx(1.2f).toInt(),
            ColorUtils.setAlphaComponent(themePrimary, 0x4D)
        )
        tvDragHandle.setTextColor(ColorUtils.setAlphaComponent(themePrimary, 0x99))
        tvMetrics.setTextColor(themeOnSurface)
        styleHibernateButton(active = false)
    }

    private fun styleHibernateButton(active: Boolean) {
        if (active) {
            btnHibernate.setTextColor(themeOnSurface)
            btnBackground.setColor(ColorUtils.setAlphaComponent(themePrimary, 0x4D))
            btnBackground.setStroke(Tools.dpToPx(1f).toInt(), themePrimary)
        } else {
            btnHibernate.setTextColor(themePrimary)
            btnBackground.setColor(ColorUtils.setAlphaComponent(themePrimary, 0x26))
            btnBackground.setStroke(
                Tools.dpToPx(1f).toInt(),
                ColorUtils.setAlphaComponent(themePrimary, 0x66)
            )
        }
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

        val highFpsColor = if (isDarkSurface) Color.parseColor("#A5D6A7") else Color.parseColor("#2E7D32")
        val fpsColor = when {
            snap.fps <= 0f -> themeOnSurface
            snap.fps >= 55f -> highFpsColor
            snap.fps >= 30f -> themePrimary
            else -> themeError
        }
        tvMetrics.setTextColor(fpsColor)

        // Thermal Headroom format
        val thermalStr = if (snap.thermalHeadroom > 0f) {
            val percent = (snap.thermalHeadroom * 100).toInt()
            if (snap.thermalHeadroom >= 0.95f) {
                "${percent}% HIGH"
            } else if (snap.thermalHeadroom >= 0.80f) {
                "${percent}% WARN"
            } else {
                "${percent}%"
            }
        } else {
            "NORM"
        }

        val fpsText = if (snap.fps > 0f) {
            String.format(Locale.ROOT, "%d FPS | 1%% %d", Math.round(snap.fps), Math.round(snap.onePercentLow))
        } else {
            "-- FPS | 1% --"
        }
        val ramText = "${snap.ramUsedMb}MB"

        if (snap.isHibernate) {
            tvMetrics.text = String.format(
                Locale.ROOT,
                "%s | %s | %s [AFK 5 FPS]",
                fpsText, ramText, thermalStr
            )
            btnHibernate.text = " WAKE "
            styleHibernateButton(active = true)
        } else {
            tvMetrics.text = String.format(
                Locale.ROOT,
                "%s | %s | %s",
                fpsText, ramText, thermalStr
            )
            btnHibernate.text = " AFK "
            styleHibernateButton(active = false)
        }
    }
}
