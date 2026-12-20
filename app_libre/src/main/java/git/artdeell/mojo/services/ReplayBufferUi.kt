package git.artdeell.mojo.services

import android.annotation.SuppressLint
import android.app.Activity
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
import androidx.appcompat.app.AlertDialog
import androidx.core.graphics.ColorUtils
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import git.artdeell.mojo.R
import git.artdeell.mojo.Tools
import git.artdeell.mojo.utils.ThemeColors

/**
 * Material 3 Recorder panel (Normal Recording + Replay Buffer) opened from the GameActivity
 * side drawer's "Recorder" item, plus the opt-in draggable floating "Save Clip" pill shown
 * while Replay Buffer is enabled outside the control editor.
 */
@SuppressLint("ClickableViewAccessibility")
class ReplayBufferUi(
    private val context: Context,
    private val onToggleRecording: () -> Unit,
    private val onToggleReplay: (Boolean) -> Unit,
    private val onSelectDuration: (Int) -> Unit,
    private val onSaveClip: (closeDialog: Boolean) -> Unit
) {
    val quickActionPill: View

    private var activeDialog: AlertDialog? = null
    private var normalRecordBtn: TextView? = null
    private var normalRecordBtnBg: GradientDrawable? = null
    private var toggleBadge: TextView? = null
    private var toggleBadgeBg: GradientDrawable? = null
    private var durationButtons: Map<Int, Pair<TextView, GradientDrawable>> = emptyMap()
    private var ramHintText: TextView? = null
    private var saveDrawerBtn: TextView? = null
    private var saveDrawerBtnBg: GradientDrawable? = null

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
        val primary = ThemeColors.primary(context)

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

    fun showRecorderDialog(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        activeDialog?.dismiss()

        val surfaceContainer = ThemeColors.surfaceContainer(activity)
        val surfaceContainerHigh = ThemeColors.surfaceContainerHigh(activity)
        val onSurface = ThemeColors.onSurface(activity)
        val onSurfaceVariant = ThemeColors.get(activity, com.google.android.material.R.attr.colorOnSurfaceVariant)
        val outlineVariant = ThemeColors.get(activity, com.google.android.material.R.attr.colorOutlineVariant)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val padH = Tools.dpToPx(20f).toInt()
            val padTop = Tools.dpToPx(12f).toInt()
            val padBottom = Tools.dpToPx(8f).toInt()
            setPadding(padH, padTop, padH, padBottom)
        }

        // Section 1: Normal Recording
        val normalCard = LinearLayout(activity).apply {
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

        val normalTitle = TextView(activity).apply {
            text = activity.getString(R.string.recorder_section_normal)
            textSize = 14f
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextColor(onSurface)
            setPadding(0, 0, 0, Tools.dpToPx(10f).toInt())
        }

        val recBg = GradientDrawable().apply {
            cornerRadius = Tools.dpToPx(12f)
        }
        val recBtn = TextView(activity).apply {
            textSize = 13.5f
            setTypeface(Typeface.DEFAULT_BOLD)
            gravity = Gravity.CENTER
            val padV = Tools.dpToPx(10f).toInt()
            setPadding(Tools.dpToPx(12f).toInt(), padV, Tools.dpToPx(12f).toInt(), padV)
            background = recBg
            setOnClickListener { v ->
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onToggleRecording()
            }
        }
        normalRecordBtn = recBtn
        normalRecordBtnBg = recBg

        normalCard.addView(normalTitle)
        normalCard.addView(recBtn)

        // Spacer
        val spacer = View(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                Tools.dpToPx(12f).toInt()
            )
        }

        // Section 2: Replay Buffer
        val replayCard = LinearLayout(activity).apply {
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

        val toggleRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setPadding(0, Tools.dpToPx(2f).toInt(), 0, Tools.dpToPx(10f).toInt())
        }

        val replayTitle = TextView(activity).apply {
            text = activity.getString(R.string.menu_replay_buffer)
            textSize = 14f
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextColor(onSurface)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val badgeBg = GradientDrawable().apply {
            cornerRadius = Tools.dpToPx(12f)
        }
        val badge = TextView(activity).apply {
            textSize = 11f
            setTypeface(Typeface.DEFAULT_BOLD)
            val padH = Tools.dpToPx(10f).toInt()
            val padV = Tools.dpToPx(4f).toInt()
            setPadding(padH, padV, padH, padV)
            gravity = Gravity.CENTER
            background = badgeBg
        }
        toggleBadge = badge
        toggleBadgeBg = badgeBg

        toggleRow.addView(replayTitle)
        toggleRow.addView(badge)
        toggleRow.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            onToggleReplay(!ScreenRecorderService.isReplayBufferActive())
        }

        val durationTrack = LinearLayout(activity).apply {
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
            val chip = TextView(activity).apply {
                text = "${sec}s"
                textSize = 12f
                setTypeface(Typeface.DEFAULT_BOLD)
                gravity = Gravity.CENTER
                val padV = Tools.dpToPx(7f).toInt()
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

        val ramHint = TextView(activity).apply {
            textSize = 10.5f
            setTextColor(onSurfaceVariant)
            gravity = Gravity.CENTER
            setPadding(0, Tools.dpToPx(6f).toInt(), 0, Tools.dpToPx(8f).toInt())
        }
        ramHintText = ramHint

        val saveBg = GradientDrawable().apply {
            cornerRadius = Tools.dpToPx(12f)
        }
        val saveBtn = TextView(activity).apply {
            textSize = 13f
            setTypeface(Typeface.DEFAULT_BOLD)
            gravity = Gravity.CENTER
            val padV = Tools.dpToPx(9f).toInt()
            setPadding(Tools.dpToPx(12f).toInt(), padV, Tools.dpToPx(12f).toInt(), padV)
            background = saveBg
            setOnClickListener { v ->
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onSaveClip(true)
            }
        }
        saveDrawerBtn = saveBtn
        saveDrawerBtnBg = saveBg

        replayCard.addView(toggleRow)
        replayCard.addView(durationTrack)
        replayCard.addView(ramHint)
        replayCard.addView(saveBtn)

        root.addView(normalCard)
        root.addView(spacer)
        root.addView(replayCard)

        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.menu_recorder)
            .setView(root)
            .setNegativeButton(android.R.string.cancel, null)
            .create()

        dialog.setOnDismissListener {
            if (activeDialog === dialog) {
                activeDialog = null
                normalRecordBtn = null
                normalRecordBtnBg = null
                toggleBadge = null
                toggleBadgeBg = null
                durationButtons = emptyMap()
                ramHintText = null
                saveDrawerBtn = null
                saveDrawerBtnBg = null
            }
        }
        activeDialog = dialog
        refresh()
        dialog.show()
    }

    fun dismissDialog() {
        activeDialog?.dismiss()
    }

    fun setInEditor(editing: Boolean) {
        inEditor = editing
        refresh()
    }

    fun refresh() {
        val recording = ScreenRecorderService.isRecording()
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
        val errorColor = ThemeColors.error(context)

        // Normal recording button inside dialog
        normalRecordBtn?.let { btn ->
            val bg = normalRecordBtnBg
            if (recording) {
                btn.text = context.getString(R.string.menu_stop_recording)
                btn.setTextColor(Color.WHITE)
                bg?.setColor(errorColor)
                bg?.setStroke(0, Color.TRANSPARENT)
            } else {
                btn.text = context.getString(R.string.menu_start_recording)
                btn.setTextColor(onPrimary)
                bg?.setColor(primary)
                bg?.setStroke(0, Color.TRANSPARENT)
            }
        }

        // Toggle badge
        toggleBadge?.let { badge ->
            val bg = toggleBadgeBg
            if (replayActive) {
                badge.text = context.getString(R.string.replay_state_on)
                badge.setTextColor(onPrimary)
                bg?.setColor(primary)
                bg?.setStroke(0, Color.TRANSPARENT)
            } else {
                badge.text = context.getString(R.string.replay_state_off)
                badge.setTextColor(onSurfaceVariant)
                bg?.setColor(surfaceContainer)
                bg?.setStroke(Tools.dpToPx(1f).toInt(), outlineVariant)
            }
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
        ramHintText?.text = context.getString(R.string.replay_ram_hint, durationSec)

        // Save Clip button in dialog
        saveDrawerBtn?.let { btn ->
            val bg = saveDrawerBtnBg
            btn.text = if (saving) {
                context.getString(R.string.replay_saving)
            } else {
                context.getString(R.string.replay_save_clip_duration, durationSec)
            }
            val canSave = replayActive && !saving
            btn.isEnabled = canSave
            btn.alpha = if (canSave) 1.0f else 0.45f
            if (replayActive) {
                btn.setTextColor(onPrimaryContainer)
                bg?.setColor(primaryContainer)
                bg?.setStroke(Tools.dpToPx(1f).toInt(), ColorUtils.setAlphaComponent(primary, 0x66))
            } else {
                btn.setTextColor(onSurfaceVariant)
                bg?.setColor(surfaceContainer)
                bg?.setStroke(Tools.dpToPx(1f).toInt(), outlineVariant)
            }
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
