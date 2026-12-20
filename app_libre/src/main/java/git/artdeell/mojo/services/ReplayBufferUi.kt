package git.artdeell.mojo.services

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.InputType
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.graphics.ColorUtils
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import git.artdeell.mojo.R
import git.artdeell.mojo.Tools
import git.artdeell.mojo.utils.ThemeColors

/**
 * Material 3 Recorder panel (Normal Recording, Replay Buffer, and custom Resolution/FPS/Bitrate)
 * opened from the GameActivity side drawer's "Recorder" item, plus the opt-in draggable floating
 * "Save Clip" pill shown while Replay Buffer is enabled outside the control editor.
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

    private var resButtons: Map<String, Pair<TextView, GradientDrawable>> = emptyMap()
    private var fpsButtons: Map<Int, Pair<TextView, GradientDrawable>> = emptyMap()
    private var bitrateButtons: Map<Int, Pair<TextView, GradientDrawable>> = emptyMap()
    private var audioButtons: Map<String, Pair<TextView, GradientDrawable>> = emptyMap()
    private var audioHintText: TextView? = null
    private var nextStartHint: TextView? = null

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

    private fun makeCard(activity: Activity, surfaceHigh: Int, outlineVariant: Int): LinearLayout {
        return LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val padH = Tools.dpToPx(14f).toInt()
            val padV = Tools.dpToPx(12f).toInt()
            setPadding(padH, padV, padH, padV)
            background = GradientDrawable().apply {
                cornerRadius = Tools.dpToPx(16f)
                setColor(surfaceHigh)
                setStroke(Tools.dpToPx(1f).toInt(), outlineVariant)
            }
        }
    }

    private fun makeTrack(activity: Activity, surfaceContainer: Int, outlineVariant: Int): LinearLayout {
        return LinearLayout(activity).apply {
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
    }

    private fun makeSpacer(activity: Activity, dp: Float): View {
        return View(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                Tools.dpToPx(dp).toInt()
            )
        }
    }

    private fun showCustomResolutionDialog(activity: Activity) {
        val pad = Tools.dpToPx(20f).toInt()
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, Tools.dpToPx(12f).toInt(), pad, 0)
        }
        val wInput = EditText(activity).apply {
            hint = activity.getString(R.string.live_res_width_hint, 320, 2560)
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(ScreenRecorderService.getCustomWidth().toString())
        }
        val hInput = EditText(activity).apply {
            hint = activity.getString(R.string.live_res_height_hint, 240, 1440)
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(ScreenRecorderService.getCustomHeight().toString())
        }
        container.addView(wInput)
        container.addView(hInput)

        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.recorder_setting_resolution)
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val rawW = wInput.text.toString().trim().toIntOrNull()
                val rawH = hInput.text.toString().trim().toIntOrNull()
                if (rawW == null || rawH == null || rawW !in 320..2560 || rawH !in 240..1440) {
                    Toast.makeText(activity, R.string.live_res_invalid, Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val alignedW = ((rawW / 16) * 16).coerceAtLeast(320)
                val alignedH = ((rawH / 16) * 16).coerceAtLeast(240)
                ScreenRecorderService.setResolutionPreset(
                    activity,
                    ScreenRecorderService.RES_PRESET_CUSTOM,
                    alignedW,
                    alignedH
                )
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showCustomBitrateDialog(activity: Activity) {
        val pad = Tools.dpToPx(20f).toInt()
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, Tools.dpToPx(12f).toInt(), pad, 0)
        }
        val input = EditText(activity).apply {
            hint = activity.getString(R.string.recorder_bitrate_hint)
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(ScreenRecorderService.getBitrateMbps().toString())
        }
        container.addView(input)

        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.recorder_setting_bitrate)
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val raw = input.text.toString().trim().toIntOrNull()
                if (raw == null || raw !in 1..50) {
                    Toast.makeText(activity, R.string.recorder_bitrate_invalid, Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                ScreenRecorderService.setBitrateMbps(activity, raw)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    fun showRecorderDialog(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        activeDialog?.dismiss()
        ScreenRecorderService.loadSettings(activity)

        val surfaceContainer = ThemeColors.surfaceContainer(activity)
        val surfaceContainerHigh = ThemeColors.surfaceContainerHigh(activity)
        val onSurface = ThemeColors.onSurface(activity)
        val onSurfaceVariant = ThemeColors.get(activity, com.google.android.material.R.attr.colorOnSurfaceVariant)
        val outlineVariant = ThemeColors.get(activity, com.google.android.material.R.attr.colorOutlineVariant)

        val scroll = ScrollView(activity)
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val padH = Tools.dpToPx(20f).toInt()
            val padTop = Tools.dpToPx(12f).toInt()
            val padBottom = Tools.dpToPx(8f).toInt()
            setPadding(padH, padTop, padH, padBottom)
        }
        scroll.addView(root)

        // Section 1: Normal Recording
        val normalCard = makeCard(activity, surfaceContainerHigh, outlineVariant)
        val normalTitle = TextView(activity).apply {
            text = activity.getString(R.string.recorder_section_normal)
            textSize = 14f
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextColor(onSurface)
            setPadding(0, 0, 0, Tools.dpToPx(10f).toInt())
        }
        val recBg = GradientDrawable().apply { cornerRadius = Tools.dpToPx(12f) }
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

        // Section 2: Replay Buffer
        val replayCard = makeCard(activity, surfaceContainerHigh, outlineVariant)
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
        val badgeBg = GradientDrawable().apply { cornerRadius = Tools.dpToPx(12f) }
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

        val durationTrack = makeTrack(activity, surfaceContainer, outlineVariant)
        val durMap = LinkedHashMap<Int, Pair<TextView, GradientDrawable>>()
        for (sec in DURATIONS) {
            val chipBg = GradientDrawable().apply { cornerRadius = Tools.dpToPx(11f) }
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
            durMap[sec] = Pair(chip, chipBg)
        }
        durationButtons = durMap

        val ramHint = TextView(activity).apply {
            textSize = 10.5f
            setTextColor(onSurfaceVariant)
            gravity = Gravity.CENTER
            setPadding(0, Tools.dpToPx(6f).toInt(), 0, Tools.dpToPx(8f).toInt())
        }
        ramHintText = ramHint

        val saveBg = GradientDrawable().apply { cornerRadius = Tools.dpToPx(12f) }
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

        // Section 3: Recording Quality (Resolution / FPS / Bitrate)
        val qualityCard = makeCard(activity, surfaceContainerHigh, outlineVariant)
        val qualityTitle = TextView(activity).apply {
            text = activity.getString(R.string.recorder_section_quality)
            textSize = 14f
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextColor(onSurface)
            setPadding(0, 0, 0, Tools.dpToPx(8f).toInt())
        }

        val resLabel = TextView(activity).apply {
            text = activity.getString(R.string.recorder_setting_resolution)
            textSize = 11.5f
            setTextColor(onSurfaceVariant)
            setPadding(0, 0, 0, Tools.dpToPx(4f).toInt())
        }
        val resTrack = makeTrack(activity, surfaceContainer, outlineVariant)
        val resMap = LinkedHashMap<String, Pair<TextView, GradientDrawable>>()
        val resOptions = listOf(
            ScreenRecorderService.RES_PRESET_AUTO to activity.getString(R.string.recorder_res_auto),
            ScreenRecorderService.RES_PRESET_1080P to "1080p",
            ScreenRecorderService.RES_PRESET_720P to "720p",
            ScreenRecorderService.RES_PRESET_480P to "480p",
            ScreenRecorderService.RES_PRESET_CUSTOM to activity.getString(R.string.recorder_res_custom)
        )
        for ((key, label) in resOptions) {
            val chipBg = GradientDrawable().apply { cornerRadius = Tools.dpToPx(11f) }
            val chip = TextView(activity).apply {
                text = label
                textSize = 11f
                setTypeface(Typeface.DEFAULT_BOLD)
                gravity = Gravity.CENTER
                val padV = Tools.dpToPx(6f).toInt()
                setPadding(0, padV, 0, padV)
                background = chipBg
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener { v ->
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    if (key == ScreenRecorderService.RES_PRESET_CUSTOM) {
                        showCustomResolutionDialog(activity)
                    } else {
                        ScreenRecorderService.setResolutionPreset(activity, key)
                    }
                }
            }
            resTrack.addView(chip)
            resMap[key] = Pair(chip, chipBg)
        }
        resButtons = resMap

        val fpsLabel = TextView(activity).apply {
            text = activity.getString(R.string.recorder_setting_fps)
            textSize = 11.5f
            setTextColor(onSurfaceVariant)
            setPadding(0, Tools.dpToPx(10f).toInt(), 0, Tools.dpToPx(4f).toInt())
        }
        val fpsTrack = makeTrack(activity, surfaceContainer, outlineVariant)
        val fpsMap = LinkedHashMap<Int, Pair<TextView, GradientDrawable>>()
        for (fpsVal in FPS_OPTIONS) {
            val chipBg = GradientDrawable().apply { cornerRadius = Tools.dpToPx(11f) }
            val chip = TextView(activity).apply {
                text = "$fpsVal"
                textSize = 11.5f
                setTypeface(Typeface.DEFAULT_BOLD)
                gravity = Gravity.CENTER
                val padV = Tools.dpToPx(6f).toInt()
                setPadding(0, padV, 0, padV)
                background = chipBg
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener { v ->
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    ScreenRecorderService.setFps(activity, fpsVal)
                }
            }
            fpsTrack.addView(chip)
            fpsMap[fpsVal] = Pair(chip, chipBg)
        }
        fpsButtons = fpsMap

        val bitrateLabel = TextView(activity).apply {
            text = activity.getString(R.string.recorder_setting_bitrate)
            textSize = 11.5f
            setTextColor(onSurfaceVariant)
            setPadding(0, Tools.dpToPx(10f).toInt(), 0, Tools.dpToPx(4f).toInt())
        }
        val bitrateTrack = makeTrack(activity, surfaceContainer, outlineVariant)
        val bitrateMap = LinkedHashMap<Int, Pair<TextView, GradientDrawable>>()
        for (mbps in BITRATE_OPTIONS) {
            val chipBg = GradientDrawable().apply { cornerRadius = Tools.dpToPx(11f) }
            val chip = TextView(activity).apply {
                text = if (mbps == CUSTOM_BITRATE_KEY) {
                    activity.getString(R.string.recorder_bitrate_custom)
                } else {
                    "${mbps}M"
                }
                textSize = 11f
                setTypeface(Typeface.DEFAULT_BOLD)
                gravity = Gravity.CENTER
                val padV = Tools.dpToPx(6f).toInt()
                setPadding(0, padV, 0, padV)
                background = chipBg
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener { v ->
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    if (mbps == CUSTOM_BITRATE_KEY) {
                        showCustomBitrateDialog(activity)
                    } else {
                        ScreenRecorderService.setBitrateMbps(activity, mbps)
                    }
                }
            }
            bitrateTrack.addView(chip)
            bitrateMap[mbps] = Pair(chip, chipBg)
        }
        bitrateButtons = bitrateMap

        val audioLabel = TextView(activity).apply {
            text = activity.getString(R.string.recorder_setting_audio)
            textSize = 11.5f
            setTextColor(onSurfaceVariant)
            setPadding(0, Tools.dpToPx(10f).toInt(), 0, Tools.dpToPx(4f).toInt())
        }
        val audioTrack = makeTrack(activity, surfaceContainer, outlineVariant)
        val audioMap = LinkedHashMap<String, Pair<TextView, GradientDrawable>>()
        val audioOptions = listOf(
            ScreenRecorderService.AUDIO_SOURCE_OPENSL to activity.getString(R.string.recorder_audio_opensl),
            ScreenRecorderService.AUDIO_SOURCE_ANDROID to activity.getString(R.string.recorder_audio_android)
        )
        for ((key, label) in audioOptions) {
            val chipBg = GradientDrawable().apply { cornerRadius = Tools.dpToPx(11f) }
            val chip = TextView(activity).apply {
                text = label
                textSize = 11f
                setTypeface(Typeface.DEFAULT_BOLD)
                gravity = Gravity.CENTER
                val padV = Tools.dpToPx(6f).toInt()
                setPadding(0, padV, 0, padV)
                background = chipBg
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener { v ->
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    if (key == ScreenRecorderService.AUDIO_SOURCE_ANDROID && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                        Toast.makeText(activity, R.string.recorder_audio_android_unsupported, Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    ScreenRecorderService.setAudioSource(activity, key)
                }
            }
            audioTrack.addView(chip)
            audioMap[key] = Pair(chip, chipBg)
        }
        audioButtons = audioMap

        val audioHint = TextView(activity).apply {
            textSize = 10.5f
            setTextColor(onSurfaceVariant)
            gravity = Gravity.CENTER
            setPadding(0, Tools.dpToPx(6f).toInt(), 0, 0)
        }
        audioHintText = audioHint

        val hintNext = TextView(activity).apply {
            text = activity.getString(R.string.recorder_settings_next_start)
            textSize = 10.5f
            setTextColor(onSurfaceVariant)
            gravity = Gravity.CENTER
            setPadding(0, Tools.dpToPx(6f).toInt(), 0, 0)
            visibility = View.GONE
        }
        nextStartHint = hintNext

        qualityCard.addView(qualityTitle)
        qualityCard.addView(resLabel)
        qualityCard.addView(resTrack)
        qualityCard.addView(fpsLabel)
        qualityCard.addView(fpsTrack)
        qualityCard.addView(bitrateLabel)
        qualityCard.addView(bitrateTrack)
        qualityCard.addView(audioLabel)
        qualityCard.addView(audioTrack)
        qualityCard.addView(audioHint)
        qualityCard.addView(hintNext)

        root.addView(normalCard)
        root.addView(makeSpacer(activity, 12f))
        root.addView(replayCard)
        root.addView(makeSpacer(activity, 12f))
        root.addView(qualityCard)

        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.menu_recorder)
            .setView(scroll)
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
                resButtons = emptyMap()
                fpsButtons = emptyMap()
                bitrateButtons = emptyMap()
                audioButtons = emptyMap()
                audioHintText = null
                nextStartHint = null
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
        val resPreset = ScreenRecorderService.getResolutionPreset()
        val fps = ScreenRecorderService.getFps()
        val bitrateMbps = ScreenRecorderService.getBitrateMbps()
        val audioSource = ScreenRecorderService.getAudioSource()

        val primary = ThemeColors.primary(context)
        val onPrimary = ThemeColors.get(context, com.google.android.material.R.attr.colorOnPrimary)
        val primaryContainer = ThemeColors.get(context, com.google.android.material.R.attr.colorPrimaryContainer)
        val onPrimaryContainer = ThemeColors.get(context, com.google.android.material.R.attr.colorOnPrimaryContainer)
        val onSurfaceVariant = ThemeColors.get(context, com.google.android.material.R.attr.colorOnSurfaceVariant)
        val surfaceContainer = ThemeColors.surfaceContainer(context)
        val outlineVariant = ThemeColors.get(context, com.google.android.material.R.attr.colorOutlineVariant)
        val errorColor = ThemeColors.error(context)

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

        val ramMb = ScreenRecorderService.estimateReplayRamMb(durationSec, bitrateMbps)
        ramHintText?.text = context.getString(R.string.replay_ram_hint_dynamic, ramMb, bitrateMbps)

        for ((key, pair) in resButtons) {
            val (chip, chipBg) = pair
            if (key == resPreset) {
                chip.setTextColor(onPrimary)
                chipBg.setColor(primary)
            } else {
                chip.setTextColor(onSurfaceVariant)
                chipBg.setColor(Color.TRANSPARENT)
            }
            if (key == ScreenRecorderService.RES_PRESET_CUSTOM) {
                chip.text = if (resPreset == ScreenRecorderService.RES_PRESET_CUSTOM) {
                    "${ScreenRecorderService.getCustomWidth()}×${ScreenRecorderService.getCustomHeight()}"
                } else {
                    context.getString(R.string.recorder_res_custom)
                }
            }
        }

        for ((fpsVal, pair) in fpsButtons) {
            val (chip, chipBg) = pair
            if (fpsVal == fps) {
                chip.setTextColor(onPrimary)
                chipBg.setColor(primary)
            } else {
                chip.setTextColor(onSurfaceVariant)
                chipBg.setColor(Color.TRANSPARENT)
            }
        }

        val matchedPresetBitrate = bitrateMbps in PRESET_BITRATES
        for ((mbps, pair) in bitrateButtons) {
            val (chip, chipBg) = pair
            val selected = if (mbps == CUSTOM_BITRATE_KEY) !matchedPresetBitrate else (mbps == bitrateMbps)
            if (selected) {
                chip.setTextColor(onPrimary)
                chipBg.setColor(primary)
            } else {
                chip.setTextColor(onSurfaceVariant)
                chipBg.setColor(Color.TRANSPARENT)
            }
            if (mbps == CUSTOM_BITRATE_KEY) {
                chip.text = if (!matchedPresetBitrate) "${bitrateMbps}M" else context.getString(R.string.recorder_bitrate_custom)
            }
        }

        for ((key, pair) in audioButtons) {
            val (chip, chipBg) = pair
            if (key == audioSource) {
                chip.setTextColor(onPrimary)
                chipBg.setColor(primary)
            } else {
                chip.setTextColor(onSurfaceVariant)
                chipBg.setColor(Color.TRANSPARENT)
            }
        }
        audioHintText?.text = if (audioSource == ScreenRecorderService.AUDIO_SOURCE_ANDROID) {
            context.getString(R.string.recorder_audio_hint_android)
        } else {
            context.getString(R.string.recorder_audio_hint_opensl)
        }

        nextStartHint?.visibility = if (recording || replayActive) View.VISIBLE else View.GONE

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
        private val FPS_OPTIONS = intArrayOf(30, 60, 90, 120)
        private val PRESET_BITRATES = setOf(4, 8, 12, 16, 24)
        private const val CUSTOM_BITRATE_KEY = -1
        private val BITRATE_OPTIONS = intArrayOf(4, 8, 12, 16, 24, CUSTOM_BITRATE_KEY)
    }
}
