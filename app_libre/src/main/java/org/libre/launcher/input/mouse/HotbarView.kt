package org.libre.launcher.input.mouse

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import org.libre.launcher.CallbackBridge
import org.libre.launcher.TouchScaleState
import org.libre.launcher.game.platform.Platform
import org.libre.launcher.game.platform.input.PlatformGrabListener
import org.libre.launcher.prefs.LauncherPreferences
import org.libre.launcher.utils.MCOptionUtils
import org.libre.launcher.utils.MathUtils

class HotbarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
    defStyleRes: Int = 0
) : View(context, attrs, defStyleAttr, defStyleRes),
    MCOptionUtils.MCOptionListener,
    View.OnLayoutChangeListener,
    Runnable {

    private val mDoubleTapDetector = TapDetector(2, TapDetector.DETECTION_METHOD_DOWN)
    private val mDropGesture = DropGesture(Handler(Looper.getMainLooper()))
    private val mGrabListener = PlatformGrabListener {
        mLastIndex = -1
        mDropGesture.cancel()
    }
    private var mParentView: View? = null
    private var mWidth: Int = 0
    private var mLastIndex: Int = -1
    private var mGuiScale: Int = 0

    init {
        MCOptionUtils.addMCOptionListener(this)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val p = parent as? View ?: return
        mParentView = p
        p.addOnLayoutChangeListener(this)
        mGuiScale = MCOptionUtils.getMcScale()
        repositionView()
        Platform.addGrabListener(mGrabListener)
    }

    override fun onDetachedFromWindow() {
        MCOptionUtils.removeMCOptionListener(this)
        Platform.removeGrabListener(mGrabListener)
        mParentView?.removeOnLayoutChangeListener(this)
        mParentView = null
        mDropGesture.cancel()
        super.onDetachedFromWindow()
    }

    private fun repositionView() {
        val marginLp = layoutParams as? ViewGroup.MarginLayoutParams
            ?: throw RuntimeException("Incorrect LayoutParams type, expected ViewGroup.MarginLayoutParams")
        val parentGroup = parent as? ViewGroup ?: return
        val newW = mcScaleX(180)
        val newH = mcScaleY(20)
        val newLeft = (parentGroup.width / 2) - (newW / 2)
        val newTop = parentGroup.height - newH
        mWidth = newW
        if (marginLp.width == newW &&
            marginLp.height == newH &&
            marginLp.leftMargin == newLeft &&
            marginLp.topMargin == newTop
        ) {
            return
        }
        marginLp.width = newW
        marginLp.height = newH
        marginLp.leftMargin = newLeft
        marginLp.topMargin = newTop
        layoutParams = marginLp
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!Platform.isGrabbing()) return false
        val hasDoubleTapped = mDoubleTapDetector.onTouchEvent(event)

        val actionMasked = event.actionMasked
        if (isLastEventInGesture(actionMasked)) mDropGesture.cancel() else mDropGesture.submit()

        val x = event.x
        if (x < 0 || x >= mWidth) {
            mDropGesture.cancel()
            return true
        }
        val hotbarIndex = MathUtils.map(x, 0f, mWidth.toFloat(), 0f, HOTBAR_KEYS.size.toFloat()).toInt()
            .coerceIn(0, HOTBAR_KEYS.lastIndex)
        if (hotbarIndex == mLastIndex) {
            if (hasDoubleTapped && !LauncherPreferences.PREF_DISABLE_SWAP_HAND) {
                CallbackBridge.sendKeyPress(KeyEvent.KEYCODE_F)
            }
            return true
        }
        mLastIndex = hotbarIndex
        CallbackBridge.sendKeyPress(HOTBAR_KEYS[hotbarIndex])
        mDropGesture.cancel()
        if (!isLastEventInGesture(actionMasked)) mDropGesture.submit()
        return true
    }

    private fun isLastEventInGesture(actionMasked: Int): Boolean =
        actionMasked == MotionEvent.ACTION_UP || actionMasked == MotionEvent.ACTION_CANCEL

    private fun mcScaleX(input: Int): Int {
        var sx = TouchScaleState.scaleX
        if (sx <= 0f || sx.isNaN()) sx = LauncherPreferences.PREF_SCALE_FACTOR
        return ((mGuiScale * input) / sx).toInt()
    }

    private fun mcScaleY(input: Int): Int {
        var sy = TouchScaleState.scaleY
        if (sy <= 0f || sy.isNaN()) sy = LauncherPreferences.PREF_SCALE_FACTOR
        return ((mGuiScale * input) / sy).toInt()
    }

    fun onResolutionChanged() {
        if (parent == null) return
        mGuiScale = MCOptionUtils.getMcScale()
        post { repositionView() }
    }

    override fun onOptionChanged() {
        post(this)
    }

    override fun run() {
        if (parent == null) return
        val scale = MCOptionUtils.getMcScale()
        if (scale == mGuiScale) return
        mGuiScale = scale
        repositionView()
    }

    override fun onLayoutChange(
        v: View,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        oldLeft: Int,
        oldTop: Int,
        oldRight: Int,
        oldBottom: Int
    ) {
        if (v === mParentView && (left != oldLeft || right != oldRight || top != oldTop || bottom != oldBottom)) {
            post { repositionView() }
        }
    }

    companion object {
        private val HOTBAR_KEYS = intArrayOf(
            KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_2, KeyEvent.KEYCODE_3,
            KeyEvent.KEYCODE_4, KeyEvent.KEYCODE_5, KeyEvent.KEYCODE_6,
            KeyEvent.KEYCODE_7, KeyEvent.KEYCODE_8, KeyEvent.KEYCODE_9
        )
    }
}
