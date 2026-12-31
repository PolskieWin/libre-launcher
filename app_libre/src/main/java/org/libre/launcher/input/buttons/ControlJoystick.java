package org.libre.launcher.input.buttons;

import static org.libre.launcher.game.platform.Platform.PLATFORM;
import static org.libre.launcher.input.gamepad.GamepadJoystick.DIRECTION_EAST;
import static org.libre.launcher.input.gamepad.GamepadJoystick.DIRECTION_NONE;
import static org.libre.launcher.input.gamepad.GamepadJoystick.DIRECTION_NORTH;
import static org.libre.launcher.input.gamepad.GamepadJoystick.DIRECTION_NORTH_EAST;
import static org.libre.launcher.input.gamepad.GamepadJoystick.DIRECTION_NORTH_WEST;
import static org.libre.launcher.input.gamepad.GamepadJoystick.DIRECTION_SOUTH;
import static org.libre.launcher.input.gamepad.GamepadJoystick.DIRECTION_SOUTH_EAST;
import static org.libre.launcher.input.gamepad.GamepadJoystick.DIRECTION_SOUTH_WEST;
import static org.libre.launcher.input.gamepad.GamepadJoystick.DIRECTION_WEST;

import android.annotation.SuppressLint;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

import androidx.annotation.NonNull;

import org.libre.launcher.CallbackBridge;
import org.libre.launcher.Tools;
import org.libre.launcher.input.ControlData;
import org.libre.launcher.input.ControlJoystickData;
import org.libre.launcher.input.ControlLayout;
import org.libre.launcher.input.LibreControls;
import org.libre.launcher.input.handleview.EditControlSideDialog;

/**
 * Lightweight, zero-thread virtual joystick View used for the control editor
 * and fallback rendering. Play mode runs inside RustControlsOverlayView.
 */
@SuppressLint("ViewConstructor")
public class ControlJoystick extends View implements ControlInterface {
    private static final int DEADZONE_PCT = 35;
    private static final float KNOB_RADIUS_RATIO = 0.22f;

    private final int[] mDirectionForwardLock = new int[]{KeyEvent.KEYCODE_CTRL_LEFT};
    private final int[] mDirectionForward = new int[]{KeyEvent.KEYCODE_W};
    private final int[] mDirectionRight = new int[]{KeyEvent.KEYCODE_D};
    private final int[] mDirectionBackward = new int[]{KeyEvent.KEYCODE_S};
    private final int[] mDirectionLeft = new int[]{KeyEvent.KEYCODE_A};

    private final Paint mBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mKnobPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private ControlJoystickData mControlData;
    private int mCurrentDirection = DIRECTION_NONE;
    private boolean mForwardLocked = false;
    private int mBgColor = 0x4D000000;
    private int mBorderColor = Color.WHITE;
    private float mBorderWidthPx = 0f;
    private float mBaseCx, mBaseCy, mKnobX, mKnobY, mRadius;
    private boolean mActiveTouch = false;

    public ControlJoystick(ControlLayout parent, ControlJoystickData data) {
        super(parent.getContext());
        mBgPaint.setStyle(Paint.Style.FILL);
        mBorderPaint.setStyle(Paint.Style.STROKE);
        mKnobPaint.setStyle(Paint.Style.FILL);
        mKnobPaint.setColor(Color.argb(180, 255, 255, 255));
        mControlData = data;
        setProperties(preProcessProperties(data, parent));
        injectBehaviors();
    }

    private static void sendInput(int[] keys, boolean isDown) {
        for (int key : keys) {
            int modifiers = CallbackBridge.getCurrentMods();
            PLATFORM.sendKeyEvent(key, isDown, modifiers);
        }
    }

    @Override
    public View getControlView() {
        return this;
    }

    @Override
    public ControlData getProperties() {
        return mControlData;
    }

    @Override
    public void setProperties(ControlData properties, boolean changePos) {
        mControlData = (ControlJoystickData) properties;
        mControlData.isHideable = true;
        ControlInterface.super.setProperties(properties, changePos);
        invalidate();
    }

    @Override
    public void removeButton() {
        getControlLayoutParent().getLayout().mJoystickDataList.remove(getProperties());
        getControlLayoutParent().removeView(this);
    }

    @Override
    public void cloneButton() {
        ControlJoystickData data = new ControlJoystickData(mControlData);
        getControlLayoutParent().addJoystickButton(data);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        resetCenter();
    }

    private void resetCenter() {
        mBaseCx = getWidth() * 0.5f;
        mBaseCy = getHeight() * 0.5f;
        mRadius = Math.max(1f, Math.min(getWidth(), getHeight()) * 0.5f);
        mKnobX = mBaseCx;
        mKnobY = mBaseCy;
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        if (mRadius <= 0f) resetCenter();
        if (Color.alpha(mBgColor) > 0) {
            mBgPaint.setColor(mBgColor);
            canvas.drawCircle(mBaseCx, mBaseCy, mRadius, mBgPaint);
        }
        if (mBorderWidthPx > 0f) {
            mBorderPaint.setStrokeWidth(mBorderWidthPx);
            mBorderPaint.setColor(mBorderColor);
            canvas.drawCircle(mBaseCx, mBaseCy, Math.max(1f, mRadius - mBorderWidthPx * 0.5f), mBorderPaint);
        }
        canvas.drawCircle(mKnobX, mKnobY, mRadius * KNOB_RADIUS_RATIO, mKnobPaint);
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (getControlLayoutParent() != null && getControlLayoutParent().getModifiable()) {
            return false;
        }
        int action = event.getActionMasked();
        float x = event.getX();
        float y = event.getY();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                mActiveTouch = true;
                if (mForwardLocked) {
                    mForwardLocked = false;
                    sendInput(mDirectionForwardLock, false);
                    updateDirection(mCurrentDirection, DIRECTION_NONE);
                    mCurrentDirection = DIRECTION_NONE;
                }
                if (mControlData.absolute) {
                    resetCenter();
                } else {
                    mBaseCx = Math.max(mRadius, Math.min(getWidth() - mRadius, x));
                    mBaseCy = Math.max(mRadius, Math.min(getHeight() - mRadius, y));
                }
                updateKnobAndDirection(x, y);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (mActiveTouch) {
                    updateKnobAndDirection(x, y);
                }
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                mActiveTouch = false;
                if (!mForwardLocked || action == MotionEvent.ACTION_CANCEL) {
                    if (mForwardLocked) {
                        mForwardLocked = false;
                        sendInput(mDirectionForwardLock, false);
                    }
                    updateDirection(mCurrentDirection, DIRECTION_NONE);
                    mCurrentDirection = DIRECTION_NONE;
                    resetCenter();
                } else {
                    mKnobX = mBaseCx;
                    mKnobY = mBaseCy - Math.max(0f, mRadius * (1f - KNOB_RADIUS_RATIO));
                }
                invalidate();
                return true;
            default:
                return true;
        }
    }

    private void updateKnobAndDirection(float x, float y) {
        float dx = x - mBaseCx;
        float dy = y - mBaseCy;
        float dist = (float) Math.hypot(dx, dy);
        float clamped = Math.min(dist, mRadius);
        float visualMax = Math.max(0f, mRadius * (1f - KNOB_RADIUS_RATIO));
        float visualClamped = Math.min(dist, visualMax);
        float newKx = dist > 1e-4f ? mBaseCx + (dx / dist) * visualClamped : mBaseCx;
        float newKy = dist > 1e-4f ? mBaseCy + (dy / dist) * visualClamped : mBaseCy;
        boolean moved = Math.abs(newKx - mKnobX) >= 0.75f || Math.abs(newKy - mKnobY) >= 0.75f;
        mKnobX = newKx;
        mKnobY = newKy;

        if (mControlData.forwardLock && (mBaseCy - y) >= Tools.dpToPx(60f)) {
            if (!mForwardLocked) {
                mForwardLocked = true;
                sendInput(mDirectionForwardLock, true);
                moved = true;
            }
            if (mCurrentDirection != DIRECTION_NORTH) {
                updateDirection(mCurrentDirection, DIRECTION_NORTH);
                mCurrentDirection = DIRECTION_NORTH;
                moved = true;
            }
            if (moved) invalidate();
            return;
        }

        if (mForwardLocked) {
            mForwardLocked = false;
            sendInput(mDirectionForwardLock, false);
            moved = true;
        }

        int strength = (int) ((clamped / mRadius) * 100f);
        int angle = (int) Math.toDegrees(Math.atan2(-dy, dx));
        int nextDir = strength <= DEADZONE_PCT
                ? DIRECTION_NONE
                : LibreControls.processJoystick(angle, strength, DEADZONE_PCT);
        if (nextDir != mCurrentDirection) {
            updateDirection(mCurrentDirection, nextDir);
            mCurrentDirection = nextDir;
            moved = true;
        }
        if (moved) invalidate();
    }

    @Override
    public void handlePressed() {/*STUB since non swipeable*/}

    @Override
    public void handleReleased() {/*STUB since non swipeable*/}

    @Override
    public void setBackground() {
        mBorderWidthPx = Tools.dpToPx(getProperties().strokeWidth * (getControlLayoutParent().getLayoutScale() / 100f));
        mBorderColor = getProperties().strokeColor;
        mBgColor = getProperties().bgColor;
        invalidate();
    }

    @Override
    public void loadEditValues(EditControlSideDialog editControlPopup) {
        editControlPopup.loadJoystickValues(mControlData);
    }

    private void updateDirection(int oldDir, int newDir) {
        boolean oldW = (oldDir == DIRECTION_NORTH || oldDir == DIRECTION_NORTH_EAST || oldDir == DIRECTION_NORTH_WEST);
        boolean oldS = (oldDir == DIRECTION_SOUTH || oldDir == DIRECTION_SOUTH_EAST || oldDir == DIRECTION_SOUTH_WEST);
        boolean oldA = (oldDir == DIRECTION_WEST || oldDir == DIRECTION_NORTH_WEST || oldDir == DIRECTION_SOUTH_WEST);
        boolean oldD = (oldDir == DIRECTION_EAST || oldDir == DIRECTION_NORTH_EAST || oldDir == DIRECTION_SOUTH_EAST);

        boolean newW = (newDir == DIRECTION_NORTH || newDir == DIRECTION_NORTH_EAST || newDir == DIRECTION_NORTH_WEST);
        boolean newS = (newDir == DIRECTION_SOUTH || newDir == DIRECTION_SOUTH_EAST || newDir == DIRECTION_SOUTH_WEST);
        boolean newA = (newDir == DIRECTION_WEST || newDir == DIRECTION_NORTH_WEST || newDir == DIRECTION_SOUTH_WEST);
        boolean newD = (newDir == DIRECTION_EAST || newDir == DIRECTION_NORTH_EAST || newDir == DIRECTION_SOUTH_EAST);

        if (oldW && !newW) sendInput(mDirectionForward, false);
        if (oldS && !newS) sendInput(mDirectionBackward, false);
        if (oldA && !newA) sendInput(mDirectionLeft, false);
        if (oldD && !newD) sendInput(mDirectionRight, false);

        if (!oldW && newW) sendInput(mDirectionForward, true);
        if (!oldS && newS) sendInput(mDirectionBackward, true);
        if (!oldA && newA) sendInput(mDirectionLeft, true);
        if (!oldD && newD) sendInput(mDirectionRight, true);
    }

    @Override
    public boolean hasOverlappingRendering() {
        return false;
    }
}
