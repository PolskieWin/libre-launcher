package org.libre.launcher.game;

import android.view.MotionEvent;

import androidx.annotation.CallSuper;

import org.libre.launcher.CallbackBridge;
import org.libre.launcher.game.platform.Platform;
import org.libre.launcher.input.mouse.PointerTracker;
import org.libre.launcher.prefs.LauncherPreferences;

public abstract class TouchEventProcessor {
    protected final PointerTracker mTracker = new PointerTracker();
    private final GameView mHostView;
    public TouchEventProcessor(GameView hostView) {
        mHostView = hostView;
    }

    protected void sendTouchCoordinates(float x, float y) {
        float viewWidth = mHostView.getWidth();
        float viewHeight = mHostView.getHeight();
        if (viewWidth > 0 && viewHeight > 0 && CallbackBridge.windowWidth > 0 && CallbackBridge.windowHeight > 0) {
            float sx = org.libre.launcher.TouchScaleState.scaleX;
            float sy = org.libre.launcher.TouchScaleState.scaleY;
            if (sx > 0f && sy > 0f) {
                Platform.cursorX = x * sx;
                Platform.cursorY = y * sy;
            } else {
                Platform.cursorX = (x / viewWidth) * CallbackBridge.windowWidth;
                Platform.cursorY = (y / viewHeight) * CallbackBridge.windowHeight;
            }
        } else if (mHostView.cursorRatioX > 0 && mHostView.cursorRatioY > 0) {
            Platform.cursorX = x / mHostView.cursorRatioX;
            Platform.cursorY = y / mHostView.cursorRatioY;
        }
        Platform.sendCursorPosition();
    }

    protected void applyMoveVector(float[] vector) {
        applyMoveVector(vector[0], vector[1]);
    }

    private final float[] mRustAimOut = new float[2];

    protected void applyMoveVector(float x, float y) {
        org.libre.launcher.input.LibreControls.processAim(
                x, y, LauncherPreferences.PREF_MOUSESPEED,
                org.libre.launcher.input.LibreControls.AIM_LINEAR, 1.0f, mRustAimOut);
        if (!Platform.isGrabbing()) {
            Platform.cursorX += mRustAimOut[0] * org.libre.launcher.TouchScaleState.scaleX;
            Platform.cursorY += mRustAimOut[1] * org.libre.launcher.TouchScaleState.scaleY;
        } else {
            Platform.cursorX += mRustAimOut[0];
            Platform.cursorY += mRustAimOut[1];
        }
        Platform.sendCursorPosition();
    }

    @CallSuper
    public void prepareForSwitching() {
        // Ensure that the tracker is in a cold start state when the processor stops being used
        mTracker.cancelTracking();
    }

    abstract public boolean processTouchEvent(MotionEvent motionEvent);
}
