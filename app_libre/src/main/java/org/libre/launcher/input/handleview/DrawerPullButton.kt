package org.libre.launcher.input.handleview

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.Toast
import androidx.vectordrawable.graphics.drawable.VectorDrawableCompat
import org.libre.launcher.R
import org.libre.launcher.prefs.LauncherPreferences
import org.libre.launcher.utils.ThemeColors
import kotlin.math.roundToInt

/**
 * Draggable Material 3 Expressive floating menu button for the in-game drawer and control editor.
 * Tap opens the menu/drawer; drag repositions anywhere on screen with normalized bounds clamping.
 * Hold (~500ms) toggles drag Locked/Unlocked state with visual, haptic, and toast feedback.
 */
class DrawerPullButton @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val mDensity: Float = resources.displayMetrics.density
    private val mTouchSlop: Int = ViewConfiguration.get(context).scaledTouchSlop
    private val mPrimaryColor: Int = ThemeColors.primary(context)
    private val mOutlineColor: Int = ThemeColors.get(context, com.google.android.material.R.attr.colorOutlineVariant)
    private val mOnPrimary: Int = ThemeColors.get(context, com.google.android.material.R.attr.colorOnPrimary)

    private val mBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ThemeColors.get(context, com.google.android.material.R.attr.colorSurfaceContainerHighest)
    }
    private val mStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * mDensity
        color = mOutlineColor
    }
    private val mBadgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = mPrimaryColor
    }
    private val mBadgeFgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = mOnPrimary
    }
    private val mBadgeStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.1f * mDensity
        color = mOnPrimary
    }
    private val mRect = RectF()
    private val mBadgeRect = RectF()
    private val mIcon: VectorDrawableCompat? =
        VectorDrawableCompat.create(resources, R.drawable.ic_px_control_menu, null)?.apply {
            setTint(mPrimaryColor)
        }

    private val mHandler = Handler(Looper.getMainLooper())
    private val mLongPressRunnable = Runnable { toggleLock() }

    private var mDownRawX: Float = 0f
    private var mDownRawY: Float = 0f
    private var mStartX: Float = 0f
    private var mStartY: Float = 0f
    private var mIsDragging: Boolean = false
    private var mLongPressTriggered: Boolean = false
    private var mMovedPastSlop: Boolean = false
    private var mLocked: Boolean = LauncherPreferences.DEFAULT_PREF?.getBoolean(PREF_LOCKED, false) ?: false
    private var mPositionRestored: Boolean = false
    private var mActiveToast: Toast? = null

    init {
        alpha = 0.90f
        isClickable = true
        isFocusable = true
    }

    private fun toggleLock() {
        mLongPressTriggered = true
        mLocked = !mLocked
        LauncherPreferences.DEFAULT_PREF?.edit()?.putBoolean(PREF_LOCKED, mLocked)?.apply()
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        invalidate()

        mActiveToast?.cancel()
        mActiveToast = Toast.makeText(
            context,
            if (mLocked) R.string.drawer_pull_locked else R.string.drawer_pull_unlocked,
            Toast.LENGTH_SHORT
        ).also { it.show() }
    }

    override fun onDraw(canvas: Canvas) {
        val pad = 1.5f * mDensity
        val radius = 14f * mDensity
        mStrokePaint.strokeWidth = (if (mLocked) 1.8f else 1.2f) * mDensity
        mStrokePaint.color = if (mLocked) mPrimaryColor else mOutlineColor

        mRect.set(pad, pad, width - pad, height - pad)
        canvas.drawRoundRect(mRect, radius, radius, mBgPaint)
        canvas.drawRoundRect(mRect, radius, radius, mStrokePaint)

        mIcon?.let { icon ->
            val inset = (11f * mDensity).roundToInt()
            icon.setBounds(inset, inset, width - inset, height - inset)
            icon.draw(canvas)
        }

        if (mLocked) {
            val br = 6.5f * mDensity
            val cx = width - br - 2f * mDensity
            val cy = height - br - 2f * mDensity
            canvas.drawCircle(cx, cy, br, mBadgeBgPaint)

            val bw = 5.4f * mDensity
            val bh = 4.0f * mDensity
            mBadgeRect.set(cx - bw * 0.5f, cy - 0.3f * mDensity, cx + bw * 0.5f, cy - 0.3f * mDensity + bh)
            canvas.drawRoundRect(mBadgeRect, 0.9f * mDensity, 0.9f * mDensity, mBadgeFgPaint)

            val sr = 1.7f * mDensity
            mBadgeRect.set(cx - sr, cy - 0.3f * mDensity - sr * 1.45f, cx + sr, cy - 0.3f * mDensity + sr * 0.55f)
            canvas.drawArc(mBadgeRect, 180f, 180f, false, mBadgeStrokePaint)
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val p = parent as? View ?: return
        val pw = p.width
        val ph = p.height
        val w = width
        val h = height
        if (pw <= 0 || ph <= 0 || w <= 0 || h <= 0) return

        if (!mPositionRestored || changed) {
            mPositionRestored = true
            restorePosition(pw, ph, w, h)
        }
    }

    private fun restorePosition(parentW: Int, parentH: Int, selfW: Int, selfH: Int) {
        val margin = 12f * mDensity
        val availW = maxOf(0f, parentW - selfW - 2f * margin)
        val availH = maxOf(0f, parentH - selfH - 2f * margin)
        val normX = (LauncherPreferences.DEFAULT_PREF?.getFloat(PREF_NORM_X, 1f) ?: 1f).coerceIn(0f, 1f)
        val normY = (LauncherPreferences.DEFAULT_PREF?.getFloat(PREF_NORM_Y, 0f) ?: 0f).coerceIn(0f, 1f)
        x = margin + normX * availW
        y = margin + normY * availH
    }

    private fun persistPosition() {
        val p = parent as? View ?: return
        val prefs = LauncherPreferences.DEFAULT_PREF ?: return
        val margin = 12f * mDensity
        val availW = maxOf(1f, p.width - width - 2f * margin)
        val availH = maxOf(1f, p.height - height - 2f * margin)
        val normX = ((x - margin) / availW).coerceIn(0f, 1f)
        val normY = ((y - margin) / availH).coerceIn(0f, 1f)
        prefs.edit()
            .putFloat(PREF_NORM_X, normX)
            .putFloat(PREF_NORM_Y, normY)
            .apply()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val p = parent as? View
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                mDownRawX = event.rawX
                mDownRawY = event.rawY
                mStartX = x
                mStartY = y
                mIsDragging = false
                mLongPressTriggered = false
                mMovedPastSlop = false
                mHandler.removeCallbacks(mLongPressRunnable)
                mHandler.postDelayed(mLongPressRunnable, LONG_PRESS_DURATION_MS)
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - mDownRawX
                val dy = event.rawY - mDownRawY
                if ((dx * dx + dy * dy) > (mTouchSlop * mTouchSlop)) {
                    mMovedPastSlop = true
                    mHandler.removeCallbacks(mLongPressRunnable)
                    if (!mLocked && !mLongPressTriggered && !mIsDragging) {
                        mIsDragging = true
                        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    }
                }
                if (mIsDragging && !mLocked && !mLongPressTriggered && p != null) {
                    val margin = 4f * mDensity
                    val maxX = maxOf(margin, p.width - width - margin)
                    val maxY = maxOf(margin, p.height - height - margin)
                    x = (mStartX + dx).coerceIn(margin, maxX)
                    y = (mStartY + dy).coerceIn(margin, maxY)
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                mHandler.removeCallbacks(mLongPressRunnable)
                if (mLongPressTriggered) {
                    mLongPressTriggered = false
                    mIsDragging = false
                    return true
                }
                if (mIsDragging) {
                    mIsDragging = false
                    persistPosition()
                } else if (!mMovedPastSlop) {
                    performClick()
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                mHandler.removeCallbacks(mLongPressRunnable)
                mIsDragging = false
                mLongPressTriggered = false
                mMovedPastSlop = false
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDetachedFromWindow() {
        mHandler.removeCallbacks(mLongPressRunnable)
        super.onDetachedFromWindow()
    }

    override fun performClick(): Boolean {
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        return super.performClick()
    }

    companion object {
        private const val PREF_NORM_X = "drawer_pull_norm_x"
        private const val PREF_NORM_Y = "drawer_pull_norm_y"
        private const val PREF_LOCKED = "drawer_pull_locked"
        private const val LONG_PRESS_DURATION_MS = 500L
    }
}
