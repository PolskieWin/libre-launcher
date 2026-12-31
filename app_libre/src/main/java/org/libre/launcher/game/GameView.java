package org.libre.launcher.game;

import static org.libre.launcher.CallbackBridge.windowRate;
import static org.libre.launcher.game.GameActivity.touchCharInput;
import static org.libre.launcher.utils.MCOptionUtils.getMcScale;
import static org.libre.launcher.CallbackBridge.sendMouseButton;
import static org.libre.launcher.CallbackBridge.windowHeight;
import static org.libre.launcher.CallbackBridge.windowWidth;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.os.Build;
import android.util.AttributeSet;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;

import androidx.annotation.RequiresApi;

import org.libre.launcher.CallbackBridge;
import org.libre.launcher.Tools;
import org.libre.launcher.input.ControlLayout;
import org.libre.launcher.input.gamepad.Gamepad;
import org.libre.launcher.input.mouse.AndroidPointerCapture;
import org.libre.launcher.game.platform.input.PlatformGrabListener;
import org.libre.launcher.game.platform.Platform;

import org.libre.launcher.prefs.LauncherPreferences;
import org.libre.launcher.game.render.SurfaceProvider;
import org.libre.launcher.game.render.SurfaceViewSurfaceProvider;
import org.libre.launcher.game.render.TextureViewSurfaceProvider;
import org.libre.launcher.utils.MCOptionUtils;

import org.libre.launcher.R;
import git.artdeell.mojoexec.MojoExec;

import static org.libre.launcher.game.platform.Platform.PLATFORM;

/**
 * Class dealing with showing minecraft surface and taking inputs to dispatch them to minecraft
 */
public class GameView extends FrameLayout implements PlatformGrabListener, SurfaceProvider.SurfaceCallback {

    /* Sensitivity, adjusted according to screen size */
    private final double mSensitivityFactor = (1.4 * (1080f/ Tools.getDisplayMetrics((Activity) getContext()).heightPixels));

    private final SurfaceProvider mSurfaceProvider = LauncherPreferences.PREF_USE_ALTERNATE_SURFACE ? new SurfaceViewSurfaceProvider() : new TextureViewSurfaceProvider();
    private boolean mRefreshOnly = true;
    /* Surface ready listener, used by the activity to launch minecraft */
    SurfaceReadyListener mSurfaceReadyListener = null;
    final Object mSurfaceReadyListenerLock = new Object();
    /* View holding the surface, either a SurfaceView or a TextureView */
    View mSurface;
    private Surface mActiveSurface = null;
    private int mLastNotifiedAnwW = 0;
    private int mLastNotifiedAnwH = 0;
    private final double[] mTmpCursorXY = new double[2];
    GameCursorView mCursorView;

    private static native int[] nativeGetSurfaceSize(Surface surface);
    private static native int[] nativeGetGlfwWindowSize();
    private static native boolean nativeGetLiveViewportMetrics(int[] out6);
    private final int[] mLiveViewportMetrics = new int[6];
    private double mViewportNormLeft = 0.0;
    private double mViewportNormTop = 0.0;
    private double mViewportNormWidth = 1.0;
    private double mViewportNormHeight = 1.0;

    private final InGameEventProcessor mIngameProcessor = new InGameEventProcessor(this, mSensitivityFactor);
    private final InGUIEventProcessor mInGUIProcessor = new InGUIEventProcessor(this);
    private TouchEventProcessor mCurrentTouchProcessor = mInGUIProcessor;
    private AndroidPointerCapture mPointerCapture;
    private boolean mLastGrabState = false;
    private static int sCurrentViewWidth = 0;
    private static int sCurrentViewHeight = 0;
    private int mLastWidth = 0;
    private int mLastHeight = 0;
    private int mCustomWidth = 0;
    private int mCustomHeight = 0;
    private boolean mForceSurfaceUpdate = false;
    private Runnable mResolutionChangedListener = null;
    private ViewTreeObserver.OnGlobalLayoutListener mOneShotLayoutListener = null;
    private boolean mInitialLayoutApplied = false;
    double cursorRatioX = 0;
    double cursorRatioY = 0;

    public static int getCurrentViewWidth() {
        return sCurrentViewWidth;
    }

    public static int getCurrentViewHeight() {
        return sCurrentViewHeight;
    }

    public GameView(Context context) {
        this(context, null);
    }

    public GameView(Context context, AttributeSet attributeSet) {
        super(context, attributeSet);
        setFocusable(true);
        setFocusableInTouchMode(true);
        Platform.addGrabListener(this);
    }

    // This is required to actually get the CursorView object
    @Override
    public void onFinishInflate(){
        super.onFinishInflate();
        mCursorView = findViewById(R.id.main_cursorview);
        Platform.setCursorImplementor(mCursorView);
    }

    @RequiresApi(api = Build.VERSION_CODES.O)
    private void setUpPointerCapture() {
        if(mPointerCapture != null) mPointerCapture.detach();
        mPointerCapture = new AndroidPointerCapture(mCursorView, this);
    }

    /** Initialize the view and all its settings
     * @param isAlreadyRunning set to true to tell the view that the game is already running
     *                         (only updates the window without calling the start listener)
     */
    public void start(boolean isAlreadyRunning) {
        if (Tools.isAndroid8OrHigher()) setUpPointerCapture();
        mInGUIProcessor.setAbstractTouchpad(mCursorView);
        mRefreshOnly = isAlreadyRunning;
        updateResolutionState(0, 0);
        mSurface = mSurfaceProvider.create(getContext(), this);
        this.addView(mSurface);
        this.mCursorView.bringToFront();
        installOneShotGlobalLayoutFallback();
        this.requestFocus();
    }

    public void setResolutionChangedListener(Runnable listener) {
        mResolutionChangedListener = listener;
    }

    private void installOneShotGlobalLayoutFallback() {
        if (mInitialLayoutApplied) return;
        removeOneShotGlobalLayoutFallback();
        mOneShotLayoutListener = new ViewTreeObserver.OnGlobalLayoutListener() {
            @Override
            public void onGlobalLayout() {
                if (getWidth() > 0 && getHeight() > 0) {
                    removeOneShotGlobalLayoutFallback();
                    mInitialLayoutApplied = true;
                    reapplyCurrentResolution();
                }
            }
        };
        getViewTreeObserver().addOnGlobalLayoutListener(mOneShotLayoutListener);
    }

    private void removeOneShotGlobalLayoutFallback() {
        if (mOneShotLayoutListener == null) return;
        ViewTreeObserver vto = getViewTreeObserver();
        if (vto != null && vto.isAlive()) {
            vto.removeOnGlobalLayoutListener(mOneShotLayoutListener);
        }
        mOneShotLayoutListener = null;
    }

    @Override
    protected void onDetachedFromWindow() {
        removeOneShotGlobalLayoutFallback();
        super.onDetachedFromWindow();
    }

    /**
     * The touch event for both grabbed an non-grabbed mouse state on the touch screen
     * Does not cover the virtual mouse touchpad
     */
    @Override
    @SuppressWarnings("accessibility")
    public boolean onTouchEvent(MotionEvent e) {
        // Kinda need to send this back to the layout
        if(((ControlLayout)getParent()).getModifiable()) return false;
        // Looking for a mouse to handle, won't have an effect if no mouse exists.
        for (int i = 0; i < e.getPointerCount(); i++) {
            int toolType = e.getToolType(i);
            if(toolType == MotionEvent.TOOL_TYPE_MOUSE) {
                if(Tools.isAndroid8OrHigher() &&
                        mPointerCapture != null) {
                    mPointerCapture.handleAutomaticCapture();
                    return true;
                }
            }else if(toolType != MotionEvent.TOOL_TYPE_STYLUS) continue;

            // Mouse found
            // Avoid going through the JNI each time.
            if(Platform.isGrabbing()) return false;
            syncActualSurfaceDimensions();
            if (mapViewTouchToWindow(e.getX(i), e.getY(i), mTmpCursorXY)) {
                Platform.cursorX = mTmpCursorXY[0];
                Platform.cursorY = mTmpCursorXY[1];
            }
            Platform.sendCursorPosition();
            return true; //mouse event handled successfully
        }
        int actionMasked = e.getActionMasked();
        if (actionMasked == MotionEvent.ACTION_DOWN || actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            syncActualSurfaceDimensions();
        }
        if (org.libre.launcher.input.TouchBridge.isEnabled()) {
            float surfLeft = mSurface != null ? mSurface.getX() : 0f;
            float surfTop = mSurface != null ? mSurface.getY() : 0f;
            int surfW = (mSurface != null && mSurface.getWidth() > 0) ? mSurface.getWidth() : getWidth();
            int surfH = (mSurface != null && mSurface.getHeight() > 0) ? mSurface.getHeight() : getHeight();
            if (surfLeft != 0f || surfTop != 0f) {
                MotionEvent shifted = MotionEvent.obtain(e);
                shifted.offsetLocation(-surfLeft, -surfTop);
                org.libre.launcher.input.TouchBridge.pushMotionEvent(shifted, surfW, surfH, windowWidth, windowHeight);
                shifted.recycle();
            } else {
                org.libre.launcher.input.TouchBridge.pushMotionEvent(e, surfW, surfH, windowWidth, windowHeight);
            }
        }
        if (mIngameProcessor == null || mInGUIProcessor == null) return true;
        boolean ret = mCurrentTouchProcessor.processTouchEvent(e);
        // Keep cursor on screen if panning with IME inset
        if(LauncherPreferences.PREF_KEYBOARD_AUTOPANNING && GameActivity.mImeHeight > 0){
            int translationY = Tools.getTranslationFromCursorY(
                    (int) (Platform.cursorY * cursorRatioY + 100),
                    getHeight(),
                    GameActivity.mImeHeight,
                    0
            );
            // If the view was force panned (KeyboardPan keycode) apply an animation instead of immediate override
            // This fixes weird jumps when the user moves the cursor first time after pressing that keycode
            if(GameActivity.mForcedPanningHeight != 0) {
                mSurface.animate().setDuration(100).translationY(-translationY).start();
                mCursorView.animate().setDuration(100).translationY(-translationY).start();
                GameActivity.mForcedPanningHeight = 0;
            } else {
                mSurface.setTranslationY(-translationY);
                mCursorView.setTranslationY(-translationY);
            }
        }
        return ret;
    }

    /**
     * The event for mouse/joystick movements.
     * Note that the mouse motion here is a fallback in case if AndroidPointerCapture has not
     * grabbed the mouse yet (or if it's not supported)
     */
    @SuppressLint("NewApi")
    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent event) {
        int mouseCursorIndex = -1;

        if(Gamepad.isGamepadEvent(event)){
            if(Platform.getPlatformGamepad() == null)
                Platform.createGenericGamepad(event.getDevice(), mCursorView);
            Platform.getPlatformGamepad().sendMotionEvent(event);
            return true;
        }

        for(int i = 0; i < event.getPointerCount(); i++) {
            if(event.getToolType(i) != MotionEvent.TOOL_TYPE_MOUSE && event.getToolType(i) != MotionEvent.TOOL_TYPE_STYLUS ) continue;
            // Mouse found
            mouseCursorIndex = i;
            break;
        }
        if(mouseCursorIndex == -1) return false; // we cant consoom that, theres no mice!

        switch(event.getActionMasked()) {
            case MotionEvent.ACTION_HOVER_MOVE:
                syncActualSurfaceDimensions();
                if (mapViewTouchToWindow(event.getX(mouseCursorIndex), event.getY(mouseCursorIndex), mTmpCursorXY)) {
                    Platform.cursorX = mTmpCursorXY[0];
                    Platform.cursorY = mTmpCursorXY[1];
                }
                Platform.sendCursorPosition();
                return true;
            case MotionEvent.ACTION_SCROLL:
                CallbackBridge.sendScroll(event.getAxisValue(MotionEvent.AXIS_HSCROLL), event.getAxisValue(MotionEvent.AXIS_VSCROLL));
                return true;
            case MotionEvent.ACTION_BUTTON_PRESS: sendMouseButton(event.getActionButton(),true); return true;
            case MotionEvent.ACTION_BUTTON_RELEASE: sendMouseButton(event.getActionButton(),false); return true;
            default:
                return false;
        }
    }

    /** The event for keyboard/ gamepad button inputs */
    public boolean processKeyEvent(KeyEvent event) {
        //Log.i("KeyEvent", event.toString());

        //Filtering useless events by order of probability
        int eventKeycode = event.getKeyCode();
        if(eventKeycode == KeyEvent.KEYCODE_UNKNOWN) return true;
        if(eventKeycode == KeyEvent.KEYCODE_VOLUME_DOWN) return false;
        if(eventKeycode == KeyEvent.KEYCODE_VOLUME_UP) return false;
        if(event.getRepeatCount() != 0) return true;
        int action = event.getAction();
        if(action == KeyEvent.ACTION_MULTIPLE) return true;
        // Ignore the cancelled up events. They occur when the user switches layouts.
        // In accordance with https://developer.android.com/reference/android/view/KeyEvent#FLAG_CANCELED
        if(action == KeyEvent.ACTION_UP &&
                (event.getFlags() & KeyEvent.FLAG_CANCELED) != 0) return true;

        //Sometimes, key events comes from SOME keys of the software keyboard
        //Even weirder, is is unknown why a key or another is selected to trigger a keyEvent
        if((event.getFlags() & KeyEvent.FLAG_SOFT_KEYBOARD) == KeyEvent.FLAG_SOFT_KEYBOARD){
            if(eventKeycode == KeyEvent.KEYCODE_ENTER) return true; //We already listen to it.
            touchCharInput.dispatchKeyEvent(event);
            return true;
        }

        //Sometimes, key events may come from the mouse
        if(event.getDevice() != null
                && ( (event.getSource() & InputDevice.SOURCE_MOUSE_RELATIVE) == InputDevice.SOURCE_MOUSE_RELATIVE
                ||   (event.getSource() & InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE)  ){

            if(eventKeycode == KeyEvent.KEYCODE_BACK || eventKeycode == KeyEvent.KEYCODE_NAVIGATE_PREVIOUS){
                sendMouseButton(MotionEvent.BUTTON_BACK, event.getAction() == KeyEvent.ACTION_DOWN);
                return true;
            }
            if(eventKeycode == KeyEvent.KEYCODE_FORWARD || eventKeycode == KeyEvent.KEYCODE_NAVIGATE_NEXT){
                sendMouseButton(MotionEvent.BUTTON_FORWARD, event.getAction() == KeyEvent.ACTION_DOWN);
                return true;
            }
        }

        if(Gamepad.isGamepadEvent(event)){
            if(Platform.getPlatformGamepad() == null)
                Platform.createGenericGamepad(event.getDevice(), mCursorView);
            Platform.getPlatformGamepad().sendKeyEvent(event);
            return true;
        }

        CallbackBridge.setModifiers(event);
        char codepoint = action == KeyEvent.ACTION_DOWN ? (char) event.getUnicodeChar(event.getMetaState()) : 0;
        if(PLATFORM.sendKeyEvent(eventKeycode, action == KeyEvent.ACTION_DOWN ? 1 : 0, CallbackBridge.getCurrentMods(), codepoint))
            return true;

        // Some events will be generated an infinite number of times when no consumed
        return (event.getFlags() & KeyEvent.FLAG_FALLBACK) == KeyEvent.FLAG_FALLBACK;
    }

    /** Called when the size need to be set at any point during the surface lifecycle **/
    public void refreshSize(){
        refreshSize(false);
    }

    /** Apply a live custom render resolution without restarting the game. */
    public void setCustomResolution(int width, int height) {
        if (width <= 0 || height <= 0) {
            clearCustomResolution();
            return;
        }
        mCustomWidth = width;
        mCustomHeight = height;
        applyResolution(true, true);
    }

    /** Restore native/scaler resolution live without restarting the game. */
    public void clearCustomResolution() {
        mCustomWidth = 0;
        mCustomHeight = 0;
        applyResolution(true, true);
    }

    public boolean hasCustomResolution() {
        return mCustomWidth > 0 && mCustomHeight > 0;
    }

    /** Re-apply the active resolution (including surface buffer size) and notify the backend. */
    public void reapplyCurrentResolution() {
        applyResolution(true, true);
    }

    /** One-shot sync triggered once Platform switches from DummyBackend to GLFW/SDL. */
    public void onPlatformBackendReady() {
        applyResolution(true, true);
        syncActualSurfaceDimensions();
        post(this::syncActualSurfaceDimensions);
    }

    /**
     * Aligns CallbackBridge.windowWidth/windowHeight and cursor ratios with the real
     * window size reported by GLFW (ground truth for Minecraft's MouseHandler), falling
     * back to live ANativeWindow dimensions before the first GLFW frame.
     */
    public void syncActualSurfaceDimensions() {
        if (PLATFORM != null && "SDL".equals(PLATFORM.backendName())) {
            return;
        }
        int surfW = (mSurface != null && mSurface.getWidth() > 0) ? mSurface.getWidth() : getWidth();
        int surfH = (mSurface != null && mSurface.getHeight() > 0) ? mSurface.getHeight() : getHeight();
        if (surfW <= 0 || surfH <= 0) return;

        int[] glfwDims = null;
        try {
            long packed = git.artdeell.dnbootstrap.glfw.GLFW.nativeGetWindowSizePacked();
            if (packed != 0L) {
                int pw = (int) (packed >>> 32);
                int ph = (int) (packed & 0xFFFFFFFFL);
                if (pw > 0 && ph > 0) {
                    glfwDims = new int[] { pw, ph };
                }
            }
        } catch (Throwable ignored) {}
        if (glfwDims == null) {
            try {
                glfwDims = nativeGetGlfwWindowSize();
            } catch (Throwable ignored) {}
        }

        int[] anwDims = null;
        Surface surface = mActiveSurface;
        if (surface != null && surface.isValid()) {
            try {
                anwDims = nativeGetSurfaceSize(surface);
            } catch (Throwable ignored) {}
        }

        int eglSurfW = 0;
        int eglSurfH = 0;
        boolean hasLiveVp = false;
        try {
            hasLiveVp = nativeGetLiveViewportMetrics(mLiveViewportMetrics);
        } catch (UnsatisfiedLinkError ignored) {}
        if (hasLiveVp) {
            int vpX = mLiveViewportMetrics[0];
            int vpY = mLiveViewportMetrics[1];
            int vpW = mLiveViewportMetrics[2];
            int vpH = mLiveViewportMetrics[3];
            eglSurfW = mLiveViewportMetrics[4];
            eglSurfH = mLiveViewportMetrics[5];
            if (eglSurfW > 0 && eglSurfH > 0) {
                if (glfwDims != null
                        && (eglSurfW != glfwDims[0] || eglSurfH != glfwDims[1])
                        && (eglSurfW != mLastNotifiedAnwW || eglSurfH != mLastNotifiedAnwH)) {
                    mLastNotifiedAnwW = eglSurfW;
                    mLastNotifiedAnwH = eglSurfH;
                    if (PLATFORM != null) PLATFORM.surfaceUpdated();
                }
                if (vpW > 0 && vpH > 0 && vpX >= 0 && vpY >= 0
                        && (vpX + vpW) <= eglSurfW && (vpY + vpH) <= eglSurfH) {
                    mViewportNormLeft = (double) vpX / eglSurfW;
                    mViewportNormTop = (double) (eglSurfH - (vpY + vpH)) / eglSurfH;
                    mViewportNormWidth = (double) vpW / eglSurfW;
                    mViewportNormHeight = (double) vpH / eglSurfH;
                } else {
                    mViewportNormLeft = 0.0;
                    mViewportNormTop = 0.0;
                    mViewportNormWidth = 1.0;
                    mViewportNormHeight = 1.0;
                }
            } else {
                mViewportNormLeft = 0.0;
                mViewportNormTop = 0.0;
                mViewportNormWidth = 1.0;
                mViewportNormHeight = 1.0;
            }
        } else {
            mViewportNormLeft = 0.0;
            mViewportNormTop = 0.0;
            mViewportNormWidth = 1.0;
            mViewportNormHeight = 1.0;
        }

        int actualW = 0;
        int actualH = 0;
        if (glfwDims != null && glfwDims.length >= 2 && glfwDims[0] > 0 && glfwDims[1] > 0) {
            actualW = glfwDims[0];
            actualH = glfwDims[1];
            if (anwDims != null && anwDims.length >= 2 && anwDims[0] > 0 && anwDims[1] > 0) {
                int anwW = anwDims[0];
                int anwH = anwDims[1];
                if ((anwW != actualW || anwH != actualH)
                        && (anwW != mLastNotifiedAnwW || anwH != mLastNotifiedAnwH)) {
                    mLastNotifiedAnwW = anwW;
                    mLastNotifiedAnwH = anwH;
                    if (PLATFORM != null) PLATFORM.surfaceUpdated();
                }
            }
        } else if (anwDims != null && anwDims.length >= 2 && anwDims[0] > 0 && anwDims[1] > 0) {
            actualW = anwDims[0];
            actualH = anwDims[1];
        } else if (eglSurfW > 0 && eglSurfH > 0) {
            actualW = eglSurfW;
            actualH = eglSurfH;
        } else {
            return;
        }

        double newRatioX = (double) surfW / actualW;
        double newRatioY = (double) surfH / actualH;
        if (actualW != windowWidth || actualH != windowHeight
                || Math.abs(cursorRatioX - newRatioX) > 1e-4
                || Math.abs(cursorRatioY - newRatioY) > 1e-4) {
            windowWidth = actualW;
            windowHeight = actualH;
            sCurrentViewWidth = surfW;
            sCurrentViewHeight = surfH;
            cursorRatioX = newRatioX;
            cursorRatioY = newRatioY;
            org.libre.launcher.TouchScaleState.update(actualW, actualH, surfW, surfH);
        }
    }

    /**
     * Maps a touch coordinate in GameView space into the live surface window coordinate space,
     * accounting for any surface view offset (including translation), sub-viewport rect,
     * and synced GLFW/ANativeWindow/EGL size.
     */
    public boolean mapViewTouchToWindow(float rawX, float rawY, double[] outXY) {
        float surfLeft = mSurface != null ? mSurface.getX() : 0f;
        float surfTop = mSurface != null ? mSurface.getY() : 0f;
        int surfW = (mSurface != null && mSurface.getWidth() > 0) ? mSurface.getWidth() : getWidth();
        int surfH = (mSurface != null && mSurface.getHeight() > 0) ? mSurface.getHeight() : getHeight();
        float localX = Math.max(0f, Math.min(rawX - surfLeft, surfW));
        float localY = Math.max(0f, Math.min(rawY - surfTop, surfH));
        if (surfW > 0 && surfH > 0 && windowWidth > 0 && windowHeight > 0) {
            double normX = localX / (double) surfW;
            double normY = localY / (double) surfH;
            double vpW = mViewportNormWidth > 0.0 ? mViewportNormWidth : 1.0;
            double vpH = mViewportNormHeight > 0.0 ? mViewportNormHeight : 1.0;
            double u = Math.max(0.0, Math.min(1.0, (normX - mViewportNormLeft) / vpW));
            double v = Math.max(0.0, Math.min(1.0, (normY - mViewportNormTop) / vpH));
            outXY[0] = u * windowWidth;
            outXY[1] = v * windowHeight;
            return true;
        }
        if (cursorRatioX > 0 && cursorRatioY > 0) {
            outXY[0] = localX / cursorRatioX;
            outXY[1] = localY / cursorRatioY;
            return true;
        }
        return false;
    }

    /** Inverse of mapViewTouchToWindow X coordinate for cursor overlay alignment. */
    public double mapWindowToViewX(double winX) {
        float surfLeft = mSurface != null ? mSurface.getX() : 0f;
        int surfW = (mSurface != null && mSurface.getWidth() > 0) ? mSurface.getWidth() : getWidth();
        if (surfW > 0 && windowWidth > 0) {
            double u = Math.max(0.0, Math.min(1.0, winX / (double) windowWidth));
            double normX = mViewportNormLeft + u * (mViewportNormWidth > 0.0 ? mViewportNormWidth : 1.0);
            return surfLeft + normX * surfW;
        }
        return surfLeft + winX * cursorRatioX;
    }

    /** Inverse of mapViewTouchToWindow Y coordinate for cursor overlay alignment. */
    public double mapWindowToViewY(double winY) {
        float surfTop = mSurface != null ? mSurface.getY() : 0f;
        int surfH = (mSurface != null && mSurface.getHeight() > 0) ? mSurface.getHeight() : getHeight();
        if (surfH > 0 && windowHeight > 0) {
            double v = Math.max(0.0, Math.min(1.0, winY / (double) windowHeight));
            double normY = mViewportNormTop + v * (mViewportNormHeight > 0.0 ? mViewportNormHeight : 1.0);
            return surfTop + normY * surfH;
        }
        return surfTop + winY * cursorRatioY;
    }

    /**
     * Applies an AFK/thermal surface downscale factor while keeping window dimensions,
     * cursor ratios, and TouchScaleState consistent.
     */
    public void applyDownscaleFactor(float scale) {
        if (scale >= 1.0f) {
            refreshSize(true);
            syncActualSurfaceDimensions();
            post(this::syncActualSurfaceDimensions);
            return;
        }
        int viewW = (mSurface != null && mSurface.getWidth() > 0) ? mSurface.getWidth() : getWidth();
        int viewH = (mSurface != null && mSurface.getHeight() > 0) ? mSurface.getHeight() : getHeight();
        if (viewW < 1 || viewH < 1) return;
        float effectiveScale = LauncherPreferences.PREF_SCALE_FACTOR * scale;
        int newW = Tools.getDisplayFriendlyRes(viewW, effectiveScale);
        int newH = Tools.getDisplayFriendlyRes(viewH, effectiveScale);
        if (newW < 1 || newH < 1) return;
        windowWidth = newW;
        windowHeight = newH;
        sCurrentViewWidth = viewW;
        sCurrentViewHeight = viewH;
        this.cursorRatioX = (double) viewW / newW;
        this.cursorRatioY = (double) viewH / newH;
        org.libre.launcher.TouchScaleState.update(newW, newH, viewW, viewH);
        try {
            MojoExec.setDisplayParams(newW, newH, windowRate);
        } catch (UnsatisfiedLinkError ignored) {}
        if (mSurface != null) {
            mSurfaceProvider.updateSize();
        }
        if (PLATFORM != null) {
            PLATFORM.surfaceUpdated();
        }
        post(this::syncActualSurfaceDimensions);
    }

    private boolean updateResolutionState(int fallbackViewW, int fallbackViewH) {
        int viewW = getWidth() > 0 ? getWidth() : fallbackViewW;
        int viewH = getHeight() > 0 ? getHeight() : fallbackViewH;

        int newWidth;
        int newHeight;
        if (mCustomWidth > 0 && mCustomHeight > 0) {
            int refW = viewW;
            int refH = viewH;
            DisplayMetrics dm = Tools.currentDisplayMetrics;
            if (refW < 1 || refH < 1) {
                if (dm != null && dm.widthPixels > 0 && dm.heightPixels > 0) {
                    refW = Math.max(dm.widthPixels, dm.heightPixels);
                    refH = Math.min(dm.widthPixels, dm.heightPixels);
                } else {
                    refW = mCustomWidth;
                    refH = mCustomHeight;
                }
            } else if (refW < refH && dm != null && dm.widthPixels > 0 && dm.heightPixels > 0) {
                refW = Math.max(refW, Math.max(dm.widthPixels, dm.heightPixels));
                refH = Math.max(refH, Math.min(dm.widthPixels, dm.heightPixels));
            }
            newWidth = Math.max(320, Math.min(mCustomWidth, refW * 2));
            newHeight = Math.max(240, Math.min(mCustomHeight, refH * 2));
        } else {
            if (viewW < 1 || viewH < 1) {
                return false;
            }
            // Use the width and height of the View instead of display dimensions to avoid
            // getting squiched/stretched due to inconsistencies between the layout and
            // screen dimensions.
            newWidth = Tools.getDisplayFriendlyRes(viewW, LauncherPreferences.PREF_SCALE_FACTOR);
            newHeight = Tools.getDisplayFriendlyRes(viewH, LauncherPreferences.PREF_SCALE_FACTOR);
        }
        if (newHeight < 1 || newWidth < 1) {
            Log.e("MGLSurface", String.format("Impossible resolution : %dx%d", newWidth, newHeight));
            return false;
        }
        boolean sizeChanged = (newWidth != windowWidth || newHeight != windowHeight);
        windowWidth = newWidth;
        windowHeight = newHeight;

        if (viewW > 0 && viewH > 0) {
            sCurrentViewWidth = viewW;
            sCurrentViewHeight = viewH;

            // Update cursor ratio values and stretched touch scale state
            // Mouse events are sent in the full view coordinate space, the game accepts them only in the window space
            this.cursorRatioX = (double) viewW / windowWidth;
            this.cursorRatioY = (double) viewH / windowHeight;
            org.libre.launcher.TouchScaleState.update(windowWidth, windowHeight, viewW, viewH);
        }

        android.view.Display display = (mSurface != null) ? mSurface.getDisplay() : getDisplay();
        if (display != null) {
            windowRate = display.getRefreshRate();
        }
        try {
            MojoExec.setDisplayParams(windowWidth, windowHeight, windowRate);
        } catch (UnsatisfiedLinkError ignored) {}
        return sizeChanged;
    }

    private void applyResolution(boolean forceSurfaceUpdate, boolean notifyPlatform) {
        boolean sizeChanged = updateResolutionState(0, 0);
        if (windowWidth <= 0 || windowHeight <= 0) {
            return;
        }
        if (mSurface != null) {
            if (sizeChanged || forceSurfaceUpdate || mForceSurfaceUpdate) {
                mForceSurfaceUpdate = false;
                mSurfaceProvider.updateSize();
            }
        } else if (forceSurfaceUpdate || sizeChanged) {
            mForceSurfaceUpdate = true;
        }
        if (notifyPlatform && PLATFORM != null) {
            PLATFORM.surfaceUpdated();
        }
        post(this::syncActualSurfaceDimensions);
        if ((sizeChanged || forceSurfaceUpdate) && mResolutionChangedListener != null) {
            mResolutionChangedListener.run();
        }
    }

    /** Same as refreshSize, but allows you to force an immediate size update **/
    public void refreshSize(boolean immediate) {
        if(isInLayout() && !immediate) {
            post(this::refreshSize);
            return;
        }
        applyResolution(false, false);
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        int w = getWidth();
        int h = getHeight();
        if (changed || w != mLastWidth || h != mLastHeight) {
            mLastWidth = w;
            mLastHeight = h;
            applyResolution(hasCustomResolution(), true);
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w != oldw || h != oldh) {
            mLastWidth = w;
            mLastHeight = h;
            applyResolution(hasCustomResolution(), true);
        }
    }

    private void realStart(){
        // Initial size set. Request immedate refresh, otherwise the initial width and height for the game
        // may be broken/unknown.
        refreshSize(true);
        if (windowWidth <= 0 || windowHeight <= 0) {
            DisplayMetrics dm = Tools.currentDisplayMetrics;
            if (dm != null && dm.widthPixels > 0 && dm.heightPixels > 0) {
                int landW = Math.max(dm.widthPixels, dm.heightPixels);
                int landH = Math.min(dm.widthPixels, dm.heightPixels);
                windowWidth = Math.max(320, Tools.getDisplayFriendlyRes(landW, LauncherPreferences.PREF_SCALE_FACTOR));
                windowHeight = Math.max(240, Tools.getDisplayFriendlyRes(landH, LauncherPreferences.PREF_SCALE_FACTOR));
                try {
                    MojoExec.setDisplayParams(windowWidth, windowHeight, windowRate);
                } catch (UnsatisfiedLinkError ignored) {}
            }
        }

        //Load Minecraft options:
        MCOptionUtils.set("fullscreen", "false");
        MCOptionUtils.set("overrideWidth", String.valueOf(windowWidth));
        MCOptionUtils.set("overrideHeight", String.valueOf(windowHeight));
        MCOptionUtils.save();
        getMcScale();

        new Thread(() -> {
            try {
                // Wait until the listener is attached
                synchronized(mSurfaceReadyListenerLock) {
                    if(mSurfaceReadyListener == null) mSurfaceReadyListenerLock.wait();
                }

                mSurfaceReadyListener.isReady();
            } catch (Throwable e) {
                Tools.showError(getContext(), e, true);
            }
        }, "JVM Main thread").start();
    }

    @Override
    public void onGrabState(boolean isGrabbing) {
        if(mLastGrabState != isGrabbing) {
            Log.i("MGLSurface", "Grabbing state changed! " + mLastGrabState + " -> " + isGrabbing);
            mCurrentTouchProcessor.prepareForSwitching();
            mCurrentTouchProcessor = pickEventProcessor(isGrabbing);
            mLastGrabState = isGrabbing;
        }
    }

    private TouchEventProcessor pickEventProcessor(boolean isGrabbing) {
        return isGrabbing ? mIngameProcessor : mInGUIProcessor;
    }

    private void updateGrabState(boolean isGrabbing) {

    }

    @Override
    public void onPrepareSurfaceSize(int fallbackWidth, int fallbackHeight) {
        updateResolutionState(fallbackWidth, fallbackHeight);
    }

    @Override
    public void onSurfaceAvailable(Surface surface) {
        mActiveSurface = surface;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && surface != null && surface.isValid()) {
            try {
                surface.setFrameRate(0f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT);
                Log.i("GameView", "Set surface frame rate to 0f (unlocked)");
            } catch (Throwable t) {
                Log.w("GameView", "Failed to setFrameRate on surface", t);
            }
        }
        applyResolution(false, false);
        Platform.updateSurface(surface);
        syncActualSurfaceDimensions();
        post(this::syncActualSurfaceDimensions);
        if (mRefreshOnly) {
            if (PLATFORM != null) PLATFORM.surfaceUpdated();
            return;
        }
        realStart();
        mRefreshOnly = true;
    }

    @Override
    public void onSurfaceResized(int surfaceWidth, int surfaceHeight) {
        updateResolutionState(surfaceWidth, surfaceHeight);
        syncActualSurfaceDimensions();
        post(this::syncActualSurfaceDimensions);
        if (mResolutionChangedListener != null) {
            mResolutionChangedListener.run();
        }
        if (PLATFORM != null)
            PLATFORM.surfaceUpdated();
    }

    @Override
    public void onSurfaceBufferUpdated() {
        syncActualSurfaceDimensions();
        post(this::syncActualSurfaceDimensions);
        if (PLATFORM != null)
            PLATFORM.surfaceUpdated();
    }

    @Override
    public void onSurfaceDestroyed() {
        mActiveSurface = null;
        if(PLATFORM != null)
            PLATFORM.surfaceDestroyed();
    }

    /** A small interface called when the listener is ready for the first time */
    public interface SurfaceReadyListener {
        void isReady();
    }

    public void setSurfaceReadyListener(SurfaceReadyListener listener){
        synchronized (mSurfaceReadyListenerLock) {
            mSurfaceReadyListener = listener;
            mSurfaceReadyListenerLock.notifyAll();
        }
    }
    public static int getWindowWidth(){
        return windowWidth;
    }
    public static int getWindowHeight(){
        return windowHeight;
    }
    public static float getWindowRate(){
        return windowRate;
    }
    public double getCursorRatioX(){
        return cursorRatioX;
    }

    public double getCursorRatioY() {
        return cursorRatioY;
    }
    public SurfaceProvider getSurfaceProvider() {
        return mSurfaceProvider;
    }

    public View getGameSurfaceView() {
        return mSurface;
    }

    @Override
    public void onPointerCaptureChange(boolean hasCapture) {
        super.onPointerCaptureChange(hasCapture);
        if (!hasCapture && mPointerCapture != null) {
            mPointerCapture.onCaptureLost();
        }
    }
}
