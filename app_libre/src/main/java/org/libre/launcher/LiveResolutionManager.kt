package org.libre.launcher

import android.app.Activity
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.libre.launcher.CallbackBridge
import org.libre.launcher.R
import org.libre.launcher.Tools
import org.libre.launcher.game.GameView
import org.libre.launcher.input.mouse.HotbarView
import org.libre.launcher.instances.Instance

object TouchScaleState {
    @JvmField
    @Volatile
    var scaleX: Float = 1f

    @JvmField
    @Volatile
    var scaleY: Float = 1f

    @JvmStatic
    fun update(renderW: Int, renderH: Int, dispW: Int, dispH: Int) {
        if (renderW > 0 && renderH > 0 && dispW > 0 && dispH > 0) {
            scaleX = renderW.toFloat() / dispW.toFloat()
            scaleY = renderH.toFloat() / dispH.toFloat()
        } else {
            scaleX = 1f
            scaleY = 1f
        }
    }

    @JvmStatic
    fun reset() {
        scaleX = 1f
        scaleY = 1f
    }
}

object LiveResolutionManager {
    data class Preset(val label: String, val width: Int, val height: Int)

    private val PRESETS = listOf(
        Preset("Native", 0, 0),
        Preset("1280×960 (Stretch 4:3)", 1280, 960),
        Preset("1440×900 (16:10)", 1440, 900),
        Preset("1280×720 (720p)", 1280, 720),
        Preset("960×540 (16:9)", 960, 540),
        Preset("854×480 (16:9)", 854, 480)
    )

    @JvmStatic
    fun applyLiveResolution(gameView: GameView, hotbarView: HotbarView?, renderW: Int, renderH: Int) {
        if (renderW <= 0 || renderH <= 0) {
            gameView.clearCustomResolution()
        } else {
            gameView.setCustomResolution(renderW, renderH)
        }
        hotbarView?.onResolutionChanged()
    }

    @JvmStatic
    fun showResolutionDialog(
        activity: Activity,
        gameView: GameView,
        hotbarView: HotbarView?,
        instance: Instance?
    ) {
        val dispW = gameView.width.takeIf { it > 0 } ?: Tools.currentDisplayMetrics.widthPixels
        val dispH = gameView.height.takeIf { it > 0 } ?: Tools.currentDisplayMetrics.heightPixels

        val items = Array(PRESETS.size + 1) { i ->
            if (i == 0) {
                activity.getString(R.string.live_res_native_format, dispW, dispH)
            } else if (i < PRESETS.size) {
                PRESETS[i].label
            } else {
                activity.getString(R.string.live_res_custom)
            }
        }

        val currentLabel = "${CallbackBridge.windowWidth}×${CallbackBridge.windowHeight}"
        MaterialAlertDialogBuilder(activity)
            .setTitle(activity.getString(R.string.live_res_dialog_title, currentLabel))
            .setItems(items) { _, which ->
                if (which < PRESETS.size) {
                    val preset = PRESETS[which]
                    applyAndPersist(activity, gameView, hotbarView, instance, preset.width, preset.height)
                } else {
                    showCustomInputDialog(activity, gameView, hotbarView, instance, dispW, dispH)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showCustomInputDialog(
        activity: Activity,
        gameView: GameView,
        hotbarView: HotbarView?,
        instance: Instance?,
        dispW: Int,
        dispH: Int
    ) {
        val pad = Tools.dpToPx(20f).toInt()
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, Tools.dpToPx(12f).toInt(), pad, 0)
        }
        val widthInput = EditText(activity).apply {
            hint = activity.getString(R.string.live_res_width_hint, 320, dispW * 2)
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(CallbackBridge.windowWidth.toString())
        }
        val heightInput = EditText(activity).apply {
            hint = activity.getString(R.string.live_res_height_hint, 240, dispH * 2)
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(CallbackBridge.windowHeight.toString())
        }
        container.addView(widthInput)
        container.addView(heightInput)

        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.live_res_custom)
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val rawW = widthInput.text.toString().trim().toIntOrNull()
                val rawH = heightInput.text.toString().trim().toIntOrNull()
                if (rawW == null || rawH == null) {
                    Toast.makeText(activity, R.string.live_res_invalid, Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val clampedW = rawW.coerceIn(320, (dispW * 2).coerceAtLeast(320))
                val clampedH = rawH.coerceIn(240, (dispH * 2).coerceAtLeast(240))
                applyAndPersist(activity, gameView, hotbarView, instance, clampedW, clampedH)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun applyAndPersist(
        activity: Activity,
        gameView: GameView,
        hotbarView: HotbarView?,
        instance: Instance?,
        width: Int,
        height: Int
    ) {
        applyLiveResolution(gameView, hotbarView, width, height)
        if (instance != null) {
            instance.customResolutionWidth = width
            instance.customResolutionHeight = height
            instance.maybeWrite()
        }
        val msg = if (width <= 0 || height <= 0) {
            activity.getString(R.string.live_res_applied_native, CallbackBridge.windowWidth, CallbackBridge.windowHeight)
        } else {
            activity.getString(R.string.live_res_applied, CallbackBridge.windowWidth, CallbackBridge.windowHeight)
        }
        Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
    }
}
