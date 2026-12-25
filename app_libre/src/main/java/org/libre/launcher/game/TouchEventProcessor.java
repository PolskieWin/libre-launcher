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
    private final double[] mTmpCursor = new double[2];
    public TouchEventProcessor(GameView hostView) {
        mHostView = hostView;
    }

    protected void sendTouchCoordinates(float x, float y) {
        if (mHostView.mapViewTouchToWindow(x, y, mTmpCursor)) {
            Platform.cursorX = mTmpCursor[0];
            Platform.cursorY = mTmpCursor[1];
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
