package org.libre.launcher.input.handleview

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.LinearLayout
import androidx.core.math.MathUtils
import org.libre.launcher.R
import org.libre.launcher.input.buttons.ControlInterface
import kotlin.math.abs

/**
 * Floating contextual action bar anchored around a selected control in the editor.
 */
class ActionRow @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    @JvmField
    val mFollowedViewListener = ViewTreeObserver.OnPreDrawListener {
        val followed = mFollowedView
        if (followed == null || !followed.isShown) {
            hide()
            return@OnPreDrawListener true
        }
        setNewPosition()
        true
    }

    private val actionButtons = arrayOfNulls<ActionButtonInterface>(3)
    private var mFollowedView: View? = null
    private val mSide: Int = SIDE_AUTO

    init {
        translationZ = 11f
        visibility = GONE
        orientation = HORIZONTAL
        layoutParams = LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            resources.getDimensionPixelOffset(R.dimen._40sdp)
        )
        setBackgroundResource(R.drawable.background_control_editor)
        val pad = (4f * resources.displayMetrics.density).toInt()
        setPadding(pad, pad, pad, pad)

        actionButtons[0] = DeleteButton(context)
        actionButtons[1] = CloneButton(context)
        actionButtons[2] = AddSubButton(context)

        for (buttonInterface in actionButtons) {
            val button = buttonInterface as? View ?: continue
            val lp = LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                setMargins(pad, 0, pad, 0)
            }
            addView(button, lp)
        }
        elevation = 5f
    }

    fun setFollowedButton(controlInterface: ControlInterface?) {
        mFollowedView?.viewTreeObserver?.removeOnPreDrawListener(mFollowedViewListener)
        if (controlInterface == null) {
            hide()
            return
        }
        for (buttonInterface in actionButtons) {
            val btn = buttonInterface ?: continue
            btn.setFollowedView(controlInterface)
            (btn as? View)?.visibility = if (btn.shouldBeVisible()) VISIBLE else GONE
        }
        visibility = VISIBLE
        val followed = controlInterface as? View ?: return
        mFollowedView = followed
        followed.viewTreeObserver.addOnPreDrawListener(mFollowedViewListener)
    }

    private fun getXPosition(side: Int): Float {
        val followed = mFollowedView ?: return 0f
        return when (side) {
            SIDE_LEFT -> followed.x - width
            SIDE_RIGHT -> followed.x + followed.width
            else -> followed.x + followed.width / 2f - width / 2f
        }
    }

    private fun getYPosition(side: Int): Float {
        val followed = mFollowedView ?: return 0f
        return when (side) {
            SIDE_TOP -> followed.y - height
            SIDE_BOTTOM -> followed.y + followed.height
            else -> followed.y + followed.height / 2f - height / 2f
        }
    }

    private fun setNewPosition() {
        val p = parent as? ViewGroup ?: return
        if (mFollowedView == null) return
        val side = pickSide()
        val nextX = MathUtils.clamp(getXPosition(side), 0f, maxOf(0f, (p.width - width).toFloat()))
        val nextY = getYPosition(side)
        if (abs(x - nextX) >= 0.5f) x = nextX
        if (abs(y - nextY) >= 0.5f) y = nextY
    }

    private fun pickSide(): Int {
        val followed = mFollowedView ?: return mSide
        if (mSide != SIDE_AUTO) return mSide
        val p = followed.parent as? ViewGroup ?: return mSide

        var side = SIDE_TOP
        val futurePos = getYPosition(side)
        if (futurePos + height > p.height + height / 2f) {
            side = SIDE_TOP
        } else if (futurePos < -height / 2f) {
            side = SIDE_BOTTOM
        }
        return side
    }

    fun hide() {
        mFollowedView?.viewTreeObserver?.removeOnPreDrawListener(mFollowedViewListener)
        mFollowedView = null
        visibility = GONE
    }

    companion object {
        const val SIDE_LEFT = 0x0
        const val SIDE_TOP = 0x1
        const val SIDE_RIGHT = 0x2
        const val SIDE_BOTTOM = 0x3
        const val SIDE_AUTO = 0x4
    }
}
