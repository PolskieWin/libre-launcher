package org.libre.launcher.input.handleview;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.vectordrawable.graphics.drawable.VectorDrawableCompat;

import org.libre.launcher.R;
import org.libre.launcher.prefs.LauncherPreferences;
import org.libre.launcher.utils.ThemeColors;

/**
 * Draggable Material 3 Expressive floating menu button for the in-game drawer and control editor.
 * Tap opens the menu/drawer; drag repositions anywhere on screen with normalized bounds clamping.
 * Hold (~500ms) toggles drag Locked/Unlocked state with visual, haptic, and toast feedback.
 */
public class DrawerPullButton extends View {
    private static final String PREF_NORM_X = "drawer_pull_norm_x";
    private static final String PREF_NORM_Y = "drawer_pull_norm_y";
    private static final String PREF_LOCKED = "drawer_pull_locked";
    private static final long LONG_PRESS_DURATION_MS = 500L;

    private final Paint mBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mBadgeBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mBadgeFgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mBadgeStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF mRect = new RectF();
    private final RectF mBadgeRect = new RectF();
    private VectorDrawableCompat mIcon;
    private int mPrimaryColor;
    private int mOutlineColor;

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final Runnable mLongPressRunnable = this::toggleLock;

    private float mDensity;
    private int mTouchSlop;
    private float mDownRawX, mDownRawY;
    private float mStartX, mStartY;
    private boolean mIsDragging = false;
    private boolean mLongPressTriggered = false;
    private boolean mMovedPastSlop = false;
    private boolean mLocked = false;
    private boolean mPositionRestored = false;
    private Toast mActiveToast;

    public DrawerPullButton(Context context) {
        super(context);
        init();
    }

    public DrawerPullButton(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    private void init() {
        mDensity = getResources().getDisplayMetrics().density;
        mTouchSlop = ViewConfiguration.get(getContext()).getScaledTouchSlop();

        mPrimaryColor = ThemeColors.primary(getContext());
        mOutlineColor = ThemeColors.get(getContext(), com.google.android.material.R.attr.colorOutlineVariant);
        int onPrimary = ThemeColors.get(getContext(), com.google.android.material.R.attr.colorOnPrimary);

        mBgPaint.setStyle(Paint.Style.FILL);
        mBgPaint.setColor(ThemeColors.get(getContext(), com.google.android.material.R.attr.colorSurfaceContainerHighest));

        mStrokePaint.setStyle(Paint.Style.STROKE);
        mStrokePaint.setStrokeWidth(1.2f * mDensity);
        mStrokePaint.setColor(mOutlineColor);

        mBadgeBgPaint.setStyle(Paint.Style.FILL);
        mBadgeBgPaint.setColor(mPrimaryColor);

        mBadgeFgPaint.setStyle(Paint.Style.FILL);
        mBadgeFgPaint.setColor(onPrimary);

        mBadgeStrokePaint.setStyle(Paint.Style.STROKE);
        mBadgeStrokePaint.setStrokeWidth(1.1f * mDensity);
        mBadgeStrokePaint.setColor(onPrimary);

        mIcon = VectorDrawableCompat.create(getContext().getResources(), R.drawable.ic_px_control_menu, null);
        if (mIcon != null) {
            mIcon.setTint(mPrimaryColor);
        }

        if (LauncherPreferences.DEFAULT_PREF != null) {
            mLocked = LauncherPreferences.DEFAULT_PREF.getBoolean(PREF_LOCKED, false);
        }

        setAlpha(0.90f);
        setClickable(true);
        setFocusable(true);
    }

    private void toggleLock() {
        mLongPressTriggered = true;
        mLocked = !mLocked;
        if (LauncherPreferences.DEFAULT_PREF != null) {
            LauncherPreferences.DEFAULT_PREF.edit().putBoolean(PREF_LOCKED, mLocked).apply();
        }
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        invalidate();

        if (mActiveToast != null) {
            mActiveToast.cancel();
        }
        mActiveToast = Toast.makeText(
                getContext(),
                mLocked ? R.string.drawer_pull_locked : R.string.drawer_pull_unlocked,
                Toast.LENGTH_SHORT
        );
        mActiveToast.show();
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        float pad = 1.5f * mDensity;
        float radius = 14f * mDensity;
        mStrokePaint.setStrokeWidth((mLocked ? 1.8f : 1.2f) * mDensity);
        mStrokePaint.setColor(mLocked ? mPrimaryColor : mOutlineColor);

        mRect.set(pad, pad, getWidth() - pad, getHeight() - pad);
        canvas.drawRoundRect(mRect, radius, radius, mBgPaint);
        canvas.drawRoundRect(mRect, radius, radius, mStrokePaint);

        if (mIcon != null) {
            int inset = Math.round(11f * mDensity);
            mIcon.setBounds(inset, inset, getWidth() - inset, getHeight() - inset);
            mIcon.draw(canvas);
        }

        if (mLocked) {
            float br = 6.5f * mDensity;
            float cx = getWidth() - br - 2f * mDensity;
            float cy = getHeight() - br - 2f * mDensity;
            canvas.drawCircle(cx, cy, br, mBadgeBgPaint);

            // Mini padlock body
            float bw = 5.4f * mDensity;
            float bh = 4.0f * mDensity;
            mBadgeRect.set(cx - bw * 0.5f, cy - 0.3f * mDensity, cx + bw * 0.5f, cy - 0.3f * mDensity + bh);
            canvas.drawRoundRect(mBadgeRect, 0.9f * mDensity, 0.9f * mDensity, mBadgeFgPaint);

            // Mini padlock shackle
            float sr = 1.7f * mDensity;
            mBadgeRect.set(cx - sr, cy - 0.3f * mDensity - sr * 1.45f, cx + sr, cy - 0.3f * mDensity + sr * 0.55f);
            canvas.drawArc(mBadgeRect, 180f, 180f, false, mBadgeStrokePaint);
        }
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        View parent = (View) getParent();
        if (parent == null) return;
        int pw = parent.getWidth();
        int ph = parent.getHeight();
        int w = getWidth();
        int h = getHeight();
        if (pw <= 0 || ph <= 0 || w <= 0 || h <= 0) return;

        if (!mPositionRestored || changed) {
            mPositionRestored = true;
            restorePosition(pw, ph, w, h);
        }
    }

    private void restorePosition(int parentW, int parentH, int selfW, int selfH) {
        float margin = 12f * mDensity;
        float availW = Math.max(0f, parentW - selfW - 2f * margin);
        float availH = Math.max(0f, parentH - selfH - 2f * margin);

        float normX = 1f;
        float normY = 0f;
        if (LauncherPreferences.DEFAULT_PREF != null) {
            normX = LauncherPreferences.DEFAULT_PREF.getFloat(PREF_NORM_X, 1f);
            normY = LauncherPreferences.DEFAULT_PREF.getFloat(PREF_NORM_Y, 0f);
        }
        normX = Math.max(0f, Math.min(1f, normX));
        normY = Math.max(0f, Math.min(1f, normY));

        setX(margin + normX * availW);
        setY(margin + normY * availH);
    }

    private void persistPosition() {
        View parent = (View) getParent();
        if (parent == null || LauncherPreferences.DEFAULT_PREF == null) return;
        float margin = 12f * mDensity;
        float availW = Math.max(1f, parent.getWidth() - getWidth() - 2f * margin);
        float availH = Math.max(1f, parent.getHeight() - getHeight() - 2f * margin);
        float normX = Math.max(0f, Math.min(1f, (getX() - margin) / availW));
        float normY = Math.max(0f, Math.min(1f, (getY() - margin) / availH));
        LauncherPreferences.DEFAULT_PREF.edit()
                .putFloat(PREF_NORM_X, normX)
                .putFloat(PREF_NORM_Y, normY)
                .apply();
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent event) {
        View parent = (View) getParent();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                mDownRawX = event.getRawX();
                mDownRawY = event.getRawY();
                mStartX = getX();
                mStartY = getY();
                mIsDragging = false;
                mLongPressTriggered = false;
                mMovedPastSlop = false;
                mHandler.removeCallbacks(mLongPressRunnable);
                mHandler.postDelayed(mLongPressRunnable, LONG_PRESS_DURATION_MS);
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                return true;

            case MotionEvent.ACTION_MOVE: {
                float dx = event.getRawX() - mDownRawX;
                float dy = event.getRawY() - mDownRawY;
                if ((dx * dx + dy * dy) > (mTouchSlop * mTouchSlop)) {
                    mMovedPastSlop = true;
                    mHandler.removeCallbacks(mLongPressRunnable);
                    if (!mLocked && !mLongPressTriggered && !mIsDragging) {
                        mIsDragging = true;
                        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                    }
                }
                if (mIsDragging && !mLocked && !mLongPressTriggered && parent != null) {
                    float margin = 4f * mDensity;
                    float maxX = Math.max(margin, parent.getWidth() - getWidth() - margin);
                    float maxY = Math.max(margin, parent.getHeight() - getHeight() - margin);
                    setX(Math.max(margin, Math.min(maxX, mStartX + dx)));
                    setY(Math.max(margin, Math.min(maxY, mStartY + dy)));
                }
                return true;
            }

            case MotionEvent.ACTION_UP:
                mHandler.removeCallbacks(mLongPressRunnable);
                if (mLongPressTriggered) {
                    mLongPressTriggered = false;
                    mIsDragging = false;
                    return true;
                }
                if (mIsDragging) {
                    mIsDragging = false;
                    persistPosition();
                } else if (!mMovedPastSlop) {
                    performClick();
                }
                return true;

            case MotionEvent.ACTION_CANCEL:
                mHandler.removeCallbacks(mLongPressRunnable);
                mIsDragging = false;
                mLongPressTriggered = false;
                mMovedPastSlop = false;
                return true;
        }
        return super.onTouchEvent(event);
    }

    @Override
    protected void onDetachedFromWindow() {
        mHandler.removeCallbacks(mLongPressRunnable);
        super.onDetachedFromWindow();
    }

    @Override
    public boolean performClick() {
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        return super.performClick();
    }
}
