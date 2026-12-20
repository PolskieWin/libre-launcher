package git.artdeell.mojo.services

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import git.artdeell.mojo.R
import git.artdeell.mojo.Tools
import git.artdeell.mojo.utils.ThemeColors

/**
 * Material 3 themed Replay Buffer controls for the GameActivity right-side context drawer
 * (toggle + compact 15s/30s/60s duration picker pill + Save Clip button) plus an opt-in
 * draggable floating Save Clip quick-action pill shown only while Replay Buffer is enabled.
 */
@SuppressLint("ClickableViewAccessibility")
class ReplayBufferUi(
    private val context: Context,
    private val onToggleReplay: (Boolean) -> Unit,
    private val onSelectDuration: (Int) -> Unit,
    private val onSaveClip: (closeDrawer: Boolean) -> Unit
) {
    val drawerFooter: View
    val quickActionPill: View

    private val toggleBadge: TextView
    private val toggleBadgeBg: GradientDrawable
    private val durationButtons: Map<Int, Pair<TextView, GradientDrawable>>
    private val ramHintText: TextView
    private val saveDrawerBtn: TextView
    private val saveDrawerBtnBg: GradientDrawable

    private val quickPillText: TextView
    private val quickPillHandle: TextView
    private val quickPillBg: GradientDrawable

    private var inEditor: Boolean = false
    private var dX = 0f
    private var dY = 0f
    private var startRawX = 0f
    private var startRawY = 0f
    private var isDragging = false

    init {
        val surfaceContainer = ThemeColors.surfaceContainer(context)
        val surfaceContainerHigh = ThemeColors.surfaceContainerHigh(context)
        val primary = ThemeColors.primary(context)
        val onSurface = ThemeColors.onSurface(context)
        val onSurfaceVariant = ThemeColors.get(context, com.google.android.material.R.attr.colorOnSurfaceVariant)
        val outlineVariant = ThemeColors.get(context, com.google.android.material.R.attr.colorOutlineVariant)

        // Outer wrapper adds spacing below the ListView items
        val footerWrapper = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, Tools.dpToPx(8f).toInt(), 0, Tools.dpToPx(4f).toInt())
        }

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val padH = Tools.dpToPx(14f).toInt()
            val padV = Tools.dpToPx(12f).toInt()
            setPadding(padH, padV, padH, padV)
            background = GradientDrawable().apply {
                cornerRadius = Tools.dpToPx(16f)
                setColor(surfaceContainerHigh)
                setStroke(Tools.dpToPx(1f).toInt(), outlineVariant)
            }
        }

        // Row 1: Replay Buffer toggle header
        val toggleRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setPadding(0, Tools.dpToPx(2f).toInt(), 0, Tools.dpToPx(8f).toInt())
        }

        val titleView = TextView(context).apply {
            text = context.getString(R.string.menu_replay_buffer)
            textSize = 14f
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextColor(onSurface)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        toggleBadgeBg = GradientDrawable().apply {
            cornerRadius = Tools.dpToPx(12f)
        }
        toggleBadge = TextView(context).apply {
            textSize = 11f
            setTypeface(Typeface.DEFAULT_BOLD)
            val padH = Tools.dpToPx(10f).toInt()
            val padV = Tools.dpToPx(4f).toInt()
            setPadding(padH, padV, padH, padV)
            gravity = Gravity.CENTER
            background = toggleBadgeBg
        }

        toggleRow.addView(titleView)
        toggleRow.addView(toggleBadge)
        toggleRow.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            onToggleReplay(!ScreenRecorderService.isReplayBufferActive())
        }

        // Row 2: Compact 15s / 30s / 60s duration picker pill
        val durationTrack = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val pad = Tools.dpToPx(3f).toInt()
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                cornerRadius = Tools.dpToPx(14f)
                setColor(surfaceContainer)
                setStroke(Tools.dpToPx(1f).toInt(), ColorUtils.setAlphaComponent(outlineVariant, 0x99))
            }
        }

        val map = LinkedHashMap<Int, Pair<TextView, GradientDrawable>>()
        for (sec in DURATIONS) {
            val chipBg = GradientDrawable().apply {
                cornerRadius = Tools.dpToPx(11f)
            }
            val chip = TextView(context).apply {
                text = "${sec}s"
                textSize = 12f
                setTypeface(Typeface.DEFAULT_BOLD)
                gravity = Gravity.CENTER
                val padV = Tools.dpToPx(6f).toInt()
                setPadding(0, padV, 0, padV)
                background = chipBg
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener { v ->
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    onSelectDuration(sec)
                }
            }
            durationTrack.addView(chip)
            map[sec] = Pair(chip, chipBg)
        }
        durationButtons = map

        ramHintText = TextView(context).apply {
            textSize = 10.5f
            setTextColor(onSurfaceVariant)
            gravity = Gravity.CENTER
            setPadding(0, Tools.dpToPx(5f).toInt(), 0, Tools.dpToPx(8f).toInt())
        }

        // Row 3: Save Clip button
        saveDrawerBtnBg = GradientDrawable().apply {
            cornerRadius = Tools.dpToPx(12f)
        }
        saveDrawerBtn = TextView(context).apply {
            textSize = 13f
            setTypeface(Typeface.DEFAULT_BOLD)
            gravity = Gravity.CENTER
            val padV = Tools.dpToPx(9f).toInt()
            setPadding(Tools.dpToPx(12f).toInt(), padV, Tools.dpToPx(12f).toInt(), padV)
            background = saveDrawerBtnBg
            setOnClickListener { v ->
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onSaveClip(true)
            }
        }

        card.addView(toggleRow)
        card.addView(durationTrack)
        card.addView(ramHintText)
        card.addView(saveDrawerBtn)
        footerWrapper.addView(card)
        drawerFooter = footerWrapper

        // Draggable floating Quick Action "Save Clip" pill (visible only when Replay Buffer is ON)
        quickPillBg = GradientDrawable().apply {
            cornerRadius = Tools.dpToPx(18f)
            setColor(ColorUtils.setAlphaComponent(surfaceContainer, 0xE6))
            setStroke(Tools.dpToPx(1.2f).toInt(), ColorUtils.setAlphaComponent(primary, 0x66))
        }
        quickPillHandle = TextView(context).apply {
            text = "::: "
            textSize = 11f
            setTextColor(ColorUtils.setAlphaComponent(primary, 0x99))
            gravity = Gravity.CENTER
        }
        quickPillText = TextView(context).apply {
            textSize = 11f
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(primary)
            gravity = Gravity.CENTER
        }

        val pill = LinearLayout(context).apply {
            visibility = View.GONE
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = false
            isFocusableInTouchMode = false
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            val padH = Tools.dpToPx(12f).toInt()
            val padV = Tools.dpToPx(7f).toInt()
            setPadding(padH, padV, padH, padV)
            background = quickPillBg
            addView(quickPillHandle)
            addView(quickPillText)
        }

        pill.setOnTouchListener { view, event ->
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
                        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        onSaveClip(false)
                    }
                    true
                }
                else -> false
            }
        }
        quickActionPill = pill

        refresh()
    }

    fun setInEditor(editing: Boolean) {
        inEditor = editing
        refresh()
    }

    fun refresh() {
        val replayActive = ScreenRecorderService.isReplayBufferActive()
        val durationSec = ScreenRecorderService.getReplayDurationSeconds()
        val saving = ScreenRecorderService.isSavingReplay()

        val primary = ThemeColors.primary(context)
        val onPrimary = ThemeColors.get(context, com.google.android.material.R.attr.colorOnPrimary)
        val primaryContainer = ThemeColors.get(context, com.google.android.material.R.attr.colorPrimaryContainer)
        val onPrimaryContainer = ThemeColors.get(context, com.google.android.material.R.attr.colorOnPrimaryContainer)
        val onSurfaceVariant = ThemeColors.get(context, com.google.android.material.R.attr.colorOnSurfaceVariant)
        val surfaceContainer = ThemeColors.surfaceContainer(context)
        val outlineVariant = ThemeColors.get(context, com.google.android.material.R.attr.colorOutlineVariant)

        // Toggle badge
        if (replayActive) {
            toggleBadge.text = context.getString(R.string.replay_state_on)
            toggleBadge.setTextColor(onPrimary)
            toggleBadgeBg.setColor(primary)
            toggleBadgeBg.setStroke(0, Color.TRANSPARENT)
        } else {
            toggleBadge.text = context.getString(R.string.replay_state_off)
            toggleBadge.setTextColor(onSurfaceVariant)
            toggleBadgeBg.setColor(surfaceContainer)
            toggleBadgeBg.setStroke(Tools.dpToPx(1f).toInt(), outlineVariant)
        }

        // Duration chips
        for ((sec, pair) in durationButtons) {
            val (chip, chipBg) = pair
            if (sec == durationSec) {
                chip.setTextColor(onPrimary)
                chipBg.setColor(primary)
            } else {
                chip.setTextColor(onSurfaceVariant)
                chipBg.setColor(Color.TRANSPARENT)
            }
        }

        // RAM estimate (~1 MB/s at 8 Mbps)
        ramHintText.text = context.getString(R.string.replay_ram_hint, durationSec)

        // Save Clip button in drawer
        saveDrawerBtn.text = if (saving) {
            context.getString(R.string.replay_saving)
        } else {
            context.getString(R.string.replay_save_clip_duration, durationSec)
        }
        val canSave = replayActive && !saving
        saveDrawerBtn.isEnabled = canSave
        saveDrawerBtn.alpha = if (canSave) 1.0f else 0.45f
        if (replayActive) {
            saveDrawerBtn.setTextColor(onPrimaryContainer)
            saveDrawerBtnBg.setColor(primaryContainer)
            saveDrawerBtnBg.setStroke(Tools.dpToPx(1f).toInt(), ColorUtils.setAlphaComponent(primary, 0x66))
        } else {
            saveDrawerBtn.setTextColor(onSurfaceVariant)
            saveDrawerBtnBg.setColor(surfaceContainer)
            saveDrawerBtnBg.setStroke(Tools.dpToPx(1f).toInt(), outlineVariant)
        }

        // Quick Action floating pill
        quickPillBg.setColor(ColorUtils.setAlphaComponent(surfaceContainer, 0xE6))
        quickPillBg.setStroke(Tools.dpToPx(1.2f).toInt(), ColorUtils.setAlphaComponent(primary, 0x66))
        quickPillHandle.setTextColor(ColorUtils.setAlphaComponent(primary, 0x99))
        quickPillText.setTextColor(primary)
        quickPillText.text = if (saving) {
            context.getString(R.string.replay_saving)
        } else {
            context.getString(R.string.replay_save_clip_duration, durationSec)
        }
        quickActionPill.visibility = if (replayActive && !inEditor) View.VISIBLE else View.GONE
    }

    companion object {
        private val DURATIONS = intArrayOf(15, 30, 60)
    }
}
