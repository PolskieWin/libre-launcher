package org.libre.launcher.utils

import android.annotation.SuppressLint
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.preference.PreferenceManager
import org.libre.launcher.prefs.LauncherPreferences

/**
 * Shared behaviour for the floating HUD pills (telemetry readout, replay "Save Clip").
 *
 * - Text never wraps: a pill that gets squeezed by its parent used to collapse into a thin vertical strip.
 * - Dragging is clamped to the parent bounds, so a pill can no longer be thrown off-screen.
 * - Optional normalized position persistence keeps the dragged spot across edit mode, resume, and restarts.
 * - Optional ~500ms hold-to-lock toggles drag lock with haptic, toast, visual callback, and persisted state.
 */
object PillDrag {
    private const val DRAG_SLOP_PX = 10f
    private const val LONG_PRESS_DURATION_MS = 500L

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
        install(pill, null, false, 0, 0, null, onTap)
    }

    @JvmStatic
    @SuppressLint("ClickableViewAccessibility")
    fun install(pill: View, prefKeyPrefix: String?, onTap: (() -> Unit)?) {
        install(pill, prefKeyPrefix, false, 0, 0, null, onTap)
    }

    @JvmStatic
    @SuppressLint("ClickableViewAccessibility")
    fun install(
        pill: View,
        prefKeyPrefix: String?,
        lockable: Boolean,
        lockedToastRes: Int,
        unlockedToastRes: Int,
        onLockChanged: ((Boolean) -> Unit)?,
        onTap: (() -> Unit)?
    ) {
        var dX = 0f
        var dY = 0f
        var startRawX = 0f
        var startRawY = 0f
        var dragging = false
        var movedPastSlop = false
        var longPressTriggered = false
        var restoredOnce = false
        var activeToast: Toast? = null

        val prefs: SharedPreferences? = if (prefKeyPrefix != null) {
            LauncherPreferences.DEFAULT_PREF
                ?: try { PreferenceManager.getDefaultSharedPreferences(pill.context) } catch (_: Throwable) { null }
        } else {
            null
        }
        val keyHasPos = if (prefKeyPrefix != null) "${prefKeyPrefix}_has_pos" else null
        val keyNormX = if (prefKeyPrefix != null) "${prefKeyPrefix}_norm_x" else null
        val keyNormY = if (prefKeyPrefix != null) "${prefKeyPrefix}_norm_y" else null
        val keyLocked = if (prefKeyPrefix != null) "${prefKeyPrefix}_locked" else null

        var hasSavedPos = prefs != null && keyHasPos != null && prefs.getBoolean(keyHasPos, false)
        var savedNormX = if (hasSavedPos && prefs != null && keyNormX != null) prefs.getFloat(keyNormX, 0f).coerceIn(0f, 1f) else 0f
        var savedNormY = if (hasSavedPos && prefs != null && keyNormY != null) prefs.getFloat(keyNormY, 0f).coerceIn(0f, 1f) else 0f
        var isLocked = lockable && prefs != null && keyLocked != null && prefs.getBoolean(keyLocked, false)

        if (lockable) {
            onLockChanged?.invoke(isLocked)
        }

        val handler = Handler(Looper.getMainLooper())
        val longPressRunnable = Runnable {
            if (!lockable) return@Runnable
            longPressTriggered = true
            isLocked = !isLocked
            if (prefs != null && keyLocked != null) {
                prefs.edit().putBoolean(keyLocked, isLocked).apply()
            }
            pill.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            onLockChanged?.invoke(isLocked)
            val toastRes = if (isLocked) lockedToastRes else unlockedToastRes
            if (toastRes != 0) {
                activeToast?.cancel()
                activeToast = Toast.makeText(pill.context, toastRes, Toast.LENGTH_SHORT).also { it.show() }
            }
        }

        var lastParentW = 0
        var lastParentH = 0

        fun restoreSavedIfPossible(view: View): Boolean {
            if (!hasSavedPos) return false
            val parent = view.parent as? ViewGroup ?: return false
            if (parent.width <= 0 || parent.height <= 0 || view.width <= 0 || view.height <= 0) return false
            val maxX = (parent.width - view.width).toFloat().coerceAtLeast(0f)
            val maxY = (parent.height - view.height).toFloat().coerceAtLeast(0f)
            view.x = (savedNormX * maxX).coerceIn(0f, maxX)
            view.y = (savedNormY * maxY).coerceIn(0f, maxY)
            restoredOnce = true
            return true
        }

        fun persistCurrentPos(view: View) {
            if (prefs == null || keyHasPos == null || keyNormX == null || keyNormY == null) return
            val parent = view.parent as? ViewGroup ?: return
            if (parent.width <= 0 || parent.height <= 0 || view.width <= 0 || view.height <= 0) return
            val maxX = (parent.width - view.width).toFloat().coerceAtLeast(0f)
            val maxY = (parent.height - view.height).toFloat().coerceAtLeast(0f)
            val normX = if (maxX > 0f) (view.x / maxX).coerceIn(0f, 1f) else 0f
            val normY = if (maxY > 0f) (view.y / maxY).coerceIn(0f, 1f) else 0f
            hasSavedPos = true
            savedNormX = normX
            savedNormY = normY
            prefs.edit()
                .putBoolean(keyHasPos, true)
                .putFloat(keyNormX, normX)
                .putFloat(keyNormY, normY)
                .apply()
        }

        pill.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) {
                handler.removeCallbacks(longPressRunnable)
            }
        })

        pill.setOnTouchListener { view, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    dX = view.x - event.rawX
                    dY = view.y - event.rawY
                    startRawX = event.rawX
                    startRawY = event.rawY
                    dragging = false
                    movedPastSlop = false
                    longPressTriggered = false
                    handler.removeCallbacks(longPressRunnable)
                    if (lockable) {
                        handler.postDelayed(longPressRunnable, LONG_PRESS_DURATION_MS)
                    }
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (Math.abs(event.rawX - startRawX) > DRAG_SLOP_PX ||
                        Math.abs(event.rawY - startRawY) > DRAG_SLOP_PX
                    ) {
                        movedPastSlop = true
                        handler.removeCallbacks(longPressRunnable)
                        if (!isLocked && !longPressTriggered) {
                            dragging = true
                        }
                    }
                    if (dragging && !isLocked && !longPressTriggered) {
                        moveClamped(view, event.rawX + dX, event.rawY + dY)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    handler.removeCallbacks(longPressRunnable)
                    if (longPressTriggered) {
                        longPressTriggered = false
                        dragging = false
                        movedPastSlop = false
                        return@setOnTouchListener true
                    }
                    if (dragging) {
                        restoredOnce = true
                        persistCurrentPos(view)
                    } else if (!movedPastSlop) {
                        onTap?.invoke()
                    }
                    dragging = false
                    movedPastSlop = false
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(longPressRunnable)
                    dragging = false
                    movedPastSlop = false
                    longPressTriggered = false
                    true
                }
                else -> false
            }
        }

        pill.addOnLayoutChangeListener { v, l, t, r, b, oldL, oldT, oldR, oldB ->
            val parent = v.parent as? ViewGroup ?: return@addOnLayoutChangeListener
            val pw = parent.width
            val ph = parent.height
            val vw = r - l
            val vh = b - t
            if (pw <= 0 || ph <= 0 || vw <= 0 || vh <= 0) return@addOnLayoutChangeListener

            val parentResized = (pw != lastParentW || ph != lastParentH)
            lastParentW = pw
            lastParentH = ph

            if (hasSavedPos && (!restoredOnce || parentResized)) {
                v.post { restoreSavedIfPossible(v) }
            } else if (vw != oldR - oldL || vh != oldB - oldT) {
                v.post { moveClamped(v, v.x, v.y) }
            }
        }
    }

    private fun moveClamped(view: View, x: Float, y: Float) {
        val parent = view.parent as? ViewGroup ?: return
        if (parent.width <= 0 || parent.height <= 0 || view.width <= 0 || view.height <= 0) return
        val maxX = (parent.width - view.width).toFloat().coerceAtLeast(0f)
        val maxY = (parent.height - view.height).toFloat().coerceAtLeast(0f)
        view.x = x.coerceIn(0f, maxX)
        view.y = y.coerceIn(0f, maxY)
    }
}
