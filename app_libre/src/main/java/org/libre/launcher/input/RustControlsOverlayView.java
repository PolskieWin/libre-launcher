package org.libre.launcher.input;

import static org.libre.launcher.CallbackBridge.sendMouseButton;
import static org.libre.launcher.game.platform.Platform.PLATFORM;
import static org.libre.launcher.prefs.LauncherPreferences.PREF_BUTTONSIZE;
import static org.libre.launcher.prefs.LauncherPreferences.PREF_BUTTON_ALL_CAPS;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.text.TextPaint;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;

import androidx.annotation.NonNull;

import org.libre.launcher.CallbackBridge;
import org.libre.launcher.R;
import org.libre.launcher.Tools;
import org.libre.launcher.game.GameActivity;
import org.libre.launcher.game.platform.Platform;
import org.libre.launcher.game.platform.input.PlatformGrabListener;
import org.libre.launcher.input.buttons.BackgroundTint;
import org.libre.launcher.input.buttons.ControlInterface;

import java.util.Locale;

/**
 * Single-View, zero-allocation gameplay renderer driven by the Rust libre_controls runtime.
 * Eliminates PojavLauncher's 30+ live TextView/JoystickView FPS-drain bottleneck by batching
 * hit-testing, state transitions, and drawing inside one non-overlapping canvas layer.
 */
@SuppressLint("ViewConstructor")
public class RustControlsOverlayView extends View implements PlatformGrabListener {
    private static final int MAX_TRACKED_POINTERS = 16;
    private static final int FALLBACK_BUTTON_BG = 0x4D000000;
    private static final float JOY_KNOB_RADIUS_RATIO = 0.22f;

    private final ControlLayout mParentLayout;
    private final float mDensity;
    private final float mMarginPx;
    private final Rect mUsableRect = new Rect();
    private final int mAccentColor;
    private final int mTextShadowColor = Color.argb(220, 0, 0, 0);

    // Pre-allocated drawing primitives (zero allocations in onDraw)
    private final Paint mFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mOverlayPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mBitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final TextPaint mTextPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint.FontMetrics mFontMetrics = new Paint.FontMetrics();
    private final RectF mRect = new RectF();

    // Pre-allocated JNI transfer buffers
    private final int[] mActionBuf = new int[LibreControls.MAX_ACTIONS * 3];
    private final float[] mRenderFloats = new float[LibreControls.MAX_CONTROLS * LibreControls.FLOATS_PER_CTRL];
    private final int[] mRenderInts = new int[LibreControls.MAX_CONTROLS];

    // Per-control render metadata indexed identically to Rust slots
    private final String[] mNames = new String[LibreControls.MAX_CONTROLS];
    private final int[] mBgColors = new int[LibreControls.MAX_CONTROLS];
    private final int[] mStrokeColors = new int[LibreControls.MAX_CONTROLS];
    private final float[] mStrokeWidthsPx = new float[LibreControls.MAX_CONTROLS];
    private final float[] mOpacities = new float[LibreControls.MAX_CONTROLS];
    private final Bitmap[] mBitmaps = new Bitmap[LibreControls.MAX_CONTROLS];
    private final boolean[] mIsToggle = new boolean[LibreControls.MAX_CONTROLS];
    private int mCount = 0;

    // Multi-touch pointer ownership (fixed array, zero heap alloc)
    private final int[] mOwnedPointers = new int[MAX_TRACKED_POINTERS];
    private int mOwnedCount = 0;
    private int mGameForwardedPointerId = -1;
    private long mGameForwardDownTime = 0L;

    private float mGlobalOpacity = 1.0f;
    private float mLayoutScale = 100f;
    private boolean mControlsVisible = false;
    private int mLastLayoutW = 0;
    private int mLastLayoutH = 0;

    public RustControlsOverlayView(Context context, ControlLayout parentLayout) {
        super(context);
        mParentLayout = parentLayout;
        mDensity = ControlCoordinateSpace.getDensity(context);
        mMarginPx = ControlCoordinateSpace.getMarginPx();

        TypedValue tv = new TypedValue();
        context.getTheme().resolveAttribute(R.attr.colorAccent, tv, true);
        mAccentColor = tv.data;

        mFillPaint.setStyle(Paint.Style.FILL);
        mStrokePaint.setStyle(Paint.Style.STROKE);
        mOverlayPaint.setStyle(Paint.Style.FILL);

        mTextPaint.setColor(Color.WHITE);
        mTextPaint.setTextAlign(Paint.Align.CENTER);
        mTextPaint.setTextSize(14f * getResources().getDisplayMetrics().scaledDensity);
        mTextPaint.getFontMetrics(mFontMetrics);

        setFocusable(false);
        setFocusableInTouchMode(false);
        setClickable(false);
    }

    @Override
    public boolean hasOverlappingRendering() {
        return false;
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        Platform.addGrabListener(this);
    }

    @Override
    protected void onDetachedFromWindow() {
        Platform.removeGrabListener(this);
        releaseAll();
        super.onDetachedFromWindow();
    }

    public void bindLayout(CustomControls layout, float globalOpacity) {
        releaseAll();
        mGlobalOpacity = Math.max(0f, Math.min(1f, globalOpacity));
        clearMetadata();
        LibreControls.rtClear();

        if (layout == null) {
            mCount = 0;
            invalidate();
            return;
        }

        mLayoutScale = layout.scaledAt > 0f ? layout.scaledAt : 100f;
        float sizeScale = PREF_BUTTONSIZE / mLayoutScale;
        float strokeScale = mLayoutScale / 100f;
        LayoutBitmaps bitmaps = layout.mLayoutBitmaps;
        boolean allCaps = PREF_BUTTON_ALL_CAPS;

        // 1. Joysticks first (lowest Z-order, matching ControlLayout convention)
        if (layout.mJoystickDataList != null) {
            for (ControlJoystickData joy : layout.mJoystickDataList) {
                int flags = buildBaseFlags(joy, true);
                if (joy.forwardLock) flags |= LibreControls.FLAG_JOY_FORWARD_LOCK;
                if (joy.absolute) flags |= LibreControls.FLAG_JOY_ABSOLUTE;
                int idx = registerControl(
                        LibreControls.KIND_JOYSTICK, flags, -1, LibreControls.ORIENT_FREE,
                        joy, sizeScale, strokeScale, bitmaps, allCaps);
                if (idx < 0) break;
            }
        }

        // 2. Regular buttons
        if (layout.mControlDataList != null) {
            for (ControlData btn : layout.mControlDataList) {
                boolean hideable = isButtonHideable(btn);
                int flags = buildBaseFlags(btn, hideable);
                int idx = registerControl(
                        LibreControls.KIND_BUTTON, flags, -1, LibreControls.ORIENT_FREE,
                        btn, sizeScale, strokeScale, bitmaps, allCaps);
                if (idx < 0) break;
            }
        }

        // 3. Drawers and their sub-buttons
        if (layout.mDrawerDataList != null) {
            for (ControlDrawerData drawer : layout.mDrawerDataList) {
                if (drawer == null || drawer.properties == null) continue;
                int orient = ControlDrawerData.orientationToInt(drawer.orientation);
                if (orient < 0) orient = LibreControls.ORIENT_LEFT;
                int drawerFlags = buildBaseFlags(drawer.properties, true);
                int drawerIdx = registerControl(
                        LibreControls.KIND_DRAWER, drawerFlags, -1, orient,
                        drawer.properties, sizeScale, strokeScale, bitmaps, allCaps);
                if (drawerIdx < 0) break;
                if (drawer.buttonProperties != null) {
                    for (ControlData sub : drawer.buttonProperties) {
                        int subFlags = buildBaseFlags(sub, true);
                        int subIdx = registerControl(
                                LibreControls.KIND_SUB_BUTTON, subFlags, drawerIdx, orient,
                                sub, sizeScale, strokeScale, bitmaps, allCaps);
                        if (subIdx < 0) break;
                    }
                }
            }
        }

        mCount = LibreControls.rtGetCount();
        mLastLayoutW = 0;
        mLastLayoutH = 0;
        if (getWidth() > 0 && getHeight() > 0) {
            recomputeLayout(getWidth(), getHeight());
        }
        syncVisibility(mControlsVisible, Platform.isGrabbing());
        invalidate();
    }

    private int registerControl(
            int kind, int flags, int parentDrawer, int drawerOrient,
            ControlData data, float sizeScale, float strokeScale,
            LayoutBitmaps bitmaps, boolean allCaps) {
        if (data == null) return -1;
        int k0 = data.keycodes != null && data.keycodes.length > 0 ? data.keycodes[0] : 0;
        int k1 = data.keycodes != null && data.keycodes.length > 1 ? data.keycodes[1] : 0;
        int k2 = data.keycodes != null && data.keycodes.length > 2 ? data.keycodes[2] : 0;
        int k3 = data.keycodes != null && data.keycodes.length > 3 ? data.keycodes[3] : 0;

        float widthPx = Math.round(data.getWidth() * sizeScale);
        float heightPx = Math.round(data.getHeight() * sizeScale);
        int idx = LibreControls.rtAddControl(
                kind, flags, parentDrawer, drawerOrient,
                widthPx, heightPx, data.cornerRadius,
                k0, k1, k2, k3,
                data.dynamicX != null ? data.dynamicX : "0",
                data.dynamicY != null ? data.dynamicY : "0");
        if (idx < 0 || idx >= LibreControls.MAX_CONTROLS) return -1;

        String rawName = data.name != null ? data.name : "";
        mNames[idx] = allCaps ? rawName.toUpperCase(Locale.ROOT) : rawName;
        mBgColors[idx] = data.bgColor;
        mStrokeColors[idx] = data.strokeColor;
        mStrokeWidthsPx[idx] = Tools.dpToPx(data.strokeWidth * strokeScale);
        mOpacities[idx] = Math.max(0f, Math.min(1f, data.opacity));
        mIsToggle[idx] = data.isToggle;
        if (bitmaps != null && Tools.isValidString(data.bitmapTag)) {
            mBitmaps[idx] = bitmaps.getBitmap(data.bitmapTag);
        } else {
            mBitmaps[idx] = null;
        }
        return idx;
    }

    private void clearMetadata() {
        for (int i = 0; i < mCount; i++) {
            mNames[i] = null;
            mBitmaps[i] = null;
        }
        mCount = 0;
    }

    private static boolean isButtonHideable(ControlData data) {
        return !data.containsKeycode(ControlData.SPECIALBTN_TOGGLECTRL)
                && !data.containsKeycode(ControlData.SPECIALBTN_VIRTUALMOUSE);
    }

    private static int buildBaseFlags(ControlData data, boolean hideable) {
        int flags = 0;
        if (data.isToggle) flags |= LibreControls.FLAG_TOGGLE;
        if (data.passThruEnabled) flags |= LibreControls.FLAG_PASSTHRU;
        if (data.isSwipeable) flags |= LibreControls.FLAG_SWIPEABLE;
        if (data.displayInGame) flags |= LibreControls.FLAG_DISPLAY_IN_GAME;
        if (data.displayInMenu) flags |= LibreControls.FLAG_DISPLAY_IN_MENU;
        if (hideable) flags |= LibreControls.FLAG_HIDEABLE;
        return flags;
    }

    public void recomputeLayout(int width, int height) {
        if (width <= 0 || height <= 0 || mCount == 0) return;
        mLastLayoutW = width;
        mLastLayoutH = height;
        ControlCoordinateSpace.computeUsableRect(mParentLayout, mUsableRect);
        int uw = mUsableRect.width();
        int uh = mUsableRect.height();
        if (uw <= 0 || uh <= 0) return;
        LibreControls.rtLayout(uw, uh, ControlCoordinateSpace.getDensity(getContext()), ControlCoordinateSpace.getMarginPx(), PREF_BUTTONSIZE);
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w != mLastLayoutW || h != mLastLayoutH) {
            recomputeLayout(w, h);
        }
    }

    public void setControlsVisible(boolean visible) {
        mControlsVisible = visible;
        syncVisibility(visible, Platform.isGrabbing());
    }

    public void setGlobalOpacity(float opacity) {
        float clamped = Math.max(0f, Math.min(1f, opacity));
        if (Math.abs(clamped - mGlobalOpacity) > 1e-4f) {
            mGlobalOpacity = clamped;
            invalidate();
        }
    }

    public void releaseAll() {
        mOwnedCount = 0;
        mGameForwardedPointerId = -1;
        if (mCount == 0) return;
        int actionCount = LibreControls.rtReleaseAll(mActionBuf);
        if (actionCount > 0) {
            dispatchActions(actionCount);
        }
        invalidate();
    }

    private void syncVisibility(boolean visible, boolean isGrabbing) {
        if (mCount == 0) return;
        int actionCount = LibreControls.rtSetVisibility(visible, isGrabbing, mActionBuf);
        if (actionCount > 0) {
            dispatchActions(actionCount);
        }
        invalidate();
    }

    @Override
    public void onGrabState(boolean isGrabbing) {
        if (mParentLayout.getModifiable()) return;
        syncVisibility(mControlsVisible, isGrabbing);
    }

    private boolean isOwned(int pointerId) {
        for (int i = 0; i < mOwnedCount; i++) {
            if (mOwnedPointers[i] == pointerId) return true;
        }
        return false;
    }

    private void addOwned(int pointerId) {
        if (isOwned(pointerId) || mOwnedCount >= MAX_TRACKED_POINTERS) return;
        mOwnedPointers[mOwnedCount++] = pointerId;
    }

    private void removeOwned(int pointerId) {
        for (int i = 0; i < mOwnedCount; i++) {
            if (mOwnedPointers[i] == pointerId) {
                mOwnedPointers[i] = mOwnedPointers[--mOwnedCount];
                return;
            }
        }
    }

    private void forwardSinglePointerToGame(MotionEvent src, int action, int pointerIndex) {
        View gameSurface = mParentLayout.getGameSurface();
        if (gameSurface == null) return;
        float offsetX = getLeft() - gameSurface.getLeft();
        float offsetY = getTop() - gameSurface.getTop();
        float x = src.getX(pointerIndex) + offsetX;
        float y = src.getY(pointerIndex) + offsetY;
        if (action == MotionEvent.ACTION_DOWN) {
            mGameForwardDownTime = src.getEventTime();
        }
        MotionEvent single = MotionEvent.obtain(
                mGameForwardDownTime, src.getEventTime(), action, x, y, 0);
        gameSurface.dispatchTouchEvent(single);
        single.recycle();
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (mCount == 0 || mParentLayout.getModifiable()) return false;
        int actionMasked = event.getActionMasked();
        boolean dirty = false;

        switch (actionMasked) {
            case MotionEvent.ACTION_DOWN: {
                mOwnedCount = 0;
                mGameForwardedPointerId = -1;
                int pid = event.getPointerId(0);
                int res = LibreControls.rtOnTouch(
                        pid, MotionEvent.ACTION_DOWN, event.getX(0) - mUsableRect.left, event.getY(0) - mUsableRect.top, mDensity, mActionBuf);
                if ((res & LibreControls.RESULT_CONSUMED) == 0) {
                    // Not on any control: return false so Android dispatches the entire
                    // gesture directly to GameView without touching this view again.
                    return false;
                }
                addOwned(pid);
                if ((res & LibreControls.RESULT_VISUAL_DIRTY) != 0) dirty = true;
                int count = res & 0xff;
                if (count > 0) dispatchActions(count);
                if ((res & LibreControls.RESULT_PASSTHROUGH) != 0) {
                    mGameForwardedPointerId = pid;
                    forwardSinglePointerToGame(event, MotionEvent.ACTION_DOWN, 0);
                }
                break;
            }
            case MotionEvent.ACTION_POINTER_DOWN: {
                int idx = event.getActionIndex();
                int pid = event.getPointerId(idx);
                int res = LibreControls.rtOnTouch(
                        pid, MotionEvent.ACTION_POINTER_DOWN, event.getX(idx) - mUsableRect.left, event.getY(idx) - mUsableRect.top, mDensity, mActionBuf);
                if ((res & LibreControls.RESULT_CONSUMED) != 0) {
                    addOwned(pid);
                    if ((res & LibreControls.RESULT_VISUAL_DIRTY) != 0) dirty = true;
                    int count = res & 0xff;
                    if (count > 0) dispatchActions(count);
                    if ((res & LibreControls.RESULT_PASSTHROUGH) != 0 && mGameForwardedPointerId == -1) {
                        mGameForwardedPointerId = pid;
                        forwardSinglePointerToGame(event, MotionEvent.ACTION_DOWN, idx);
                    }
                } else if (mGameForwardedPointerId == -1) {
                    // Free finger touched the game area while another finger holds a control.
                    mGameForwardedPointerId = pid;
                    forwardSinglePointerToGame(event, MotionEvent.ACTION_DOWN, idx);
                }
                break;
            }
            case MotionEvent.ACTION_MOVE: {
                int ptrCount = event.getPointerCount();
                for (int i = 0; i < ptrCount; i++) {
                    int pid = event.getPointerId(i);
                    if (isOwned(pid)) {
                        int res = LibreControls.rtOnTouch(
                                pid, MotionEvent.ACTION_MOVE, event.getX(i) - mUsableRect.left, event.getY(i) - mUsableRect.top, mDensity, mActionBuf);
                        if ((res & LibreControls.RESULT_VISUAL_DIRTY) != 0) dirty = true;
                        int count = res & 0xff;
                        if (count > 0) dispatchActions(count);
                    }
                    if (pid == mGameForwardedPointerId) {
                        forwardSinglePointerToGame(event, MotionEvent.ACTION_MOVE, i);
                    }
                }
                break;
            }
            case MotionEvent.ACTION_POINTER_UP: {
                int idx = event.getActionIndex();
                int pid = event.getPointerId(idx);
                if (isOwned(pid)) {
                    int res = LibreControls.rtOnTouch(
                            pid, MotionEvent.ACTION_POINTER_UP, event.getX(idx) - mUsableRect.left, event.getY(idx) - mUsableRect.top, mDensity, mActionBuf);
                    removeOwned(pid);
                    if ((res & LibreControls.RESULT_VISUAL_DIRTY) != 0) dirty = true;
                    int count = res & 0xff;
                    if (count > 0) dispatchActions(count);
                }
                if (pid == mGameForwardedPointerId) {
                    forwardSinglePointerToGame(event, MotionEvent.ACTION_UP, idx);
                    mGameForwardedPointerId = -1;
                }
                break;
            }
            case MotionEvent.ACTION_UP: {
                int pid = event.getPointerId(0);
                if (isOwned(pid)) {
                    int res = LibreControls.rtOnTouch(
                            pid, MotionEvent.ACTION_UP, event.getX(0) - mUsableRect.left, event.getY(0) - mUsableRect.top, mDensity, mActionBuf);
                    removeOwned(pid);
                    if ((res & LibreControls.RESULT_VISUAL_DIRTY) != 0) dirty = true;
                    int count = res & 0xff;
                    if (count > 0) dispatchActions(count);
                }
                if (mOwnedCount > 0) {
                    int count = LibreControls.rtReleaseAll(mActionBuf);
                    mOwnedCount = 0;
                    dirty = true;
                    if (count > 0) dispatchActions(count);
                }
                if (mGameForwardedPointerId != -1) {
                    int gameIdx = event.findPointerIndex(mGameForwardedPointerId);
                    forwardSinglePointerToGame(event, MotionEvent.ACTION_UP, gameIdx >= 0 ? gameIdx : 0);
                    mGameForwardedPointerId = -1;
                }
                break;
            }
            case MotionEvent.ACTION_CANCEL: {
                if (mOwnedCount > 0) {
                    int count = LibreControls.rtReleaseAll(mActionBuf);
                    mOwnedCount = 0;
                    dirty = true;
                    if (count > 0) dispatchActions(count);
                }
                if (mGameForwardedPointerId != -1) {
                    int gameIdx = event.findPointerIndex(mGameForwardedPointerId);
                    forwardSinglePointerToGame(event, MotionEvent.ACTION_CANCEL, gameIdx >= 0 ? gameIdx : 0);
                    mGameForwardedPointerId = -1;
                }
                break;
            }
            default:
                return false;
        }

        if (dirty) {
            invalidate();
        }
        return true;
    }

    private void dispatchActions(int count) {
        int safeCount = Math.min(count, LibreControls.MAX_ACTIONS);
        for (int i = 0; i < safeCount; i++) {
            int base = i * 3;
            int type = mActionBuf[base];
            int code = mActionBuf[base + 1];
            int value = mActionBuf[base + 2];
            boolean isDown = value != 0;
            if (type == LibreControls.OUT_KEY) {
                CallbackBridge.setModifiers(code, isDown);
                int modifiers = CallbackBridge.getCurrentMods();
                PLATFORM.sendKeyEvent(code, isDown ? 1 : 0, modifiers);
            } else if (type == LibreControls.OUT_SPECIAL) {
                dispatchSpecialKey(code, isDown);
            }
        }
    }

    private void dispatchSpecialKey(int keycode, boolean isDown) {
        switch (keycode) {
            case ControlData.SPECIALBTN_KEYBOARD:
                if (isDown) GameActivity.switchKeyboardState(false);
                break;
            case ControlData.SPECIALBTN_KEYBOARDPAN:
                if (isDown) GameActivity.switchKeyboardState(true);
                break;
            case ControlData.SPECIALBTN_TOGGLECTRL:
                if (isDown) mParentLayout.toggleControlVisible();
                break;
            case ControlData.SPECIALBTN_VIRTUALMOUSE:
                if (isDown) GameActivity.toggleMouse(getContext());
                break;
            case ControlData.SPECIALBTN_MOUSEPRI:
                sendMouseButton(MotionEvent.BUTTON_PRIMARY, isDown);
                break;
            case ControlData.SPECIALBTN_MOUSEMID:
                sendMouseButton(MotionEvent.BUTTON_TERTIARY, isDown);
                break;
            case ControlData.SPECIALBTN_MOUSESEC:
                sendMouseButton(MotionEvent.BUTTON_SECONDARY, isDown);
                break;
            case ControlData.SPECIALBTN_SCROLLDOWN:
                if (!isDown) CallbackBridge.sendScroll(0, 1d);
                break;
            case ControlData.SPECIALBTN_SCROLLUP:
                if (!isDown) CallbackBridge.sendScroll(0, -1d);
                break;
            case ControlData.SPECIALBTN_MENU:
                if (isDown) mParentLayout.notifyAppMenu();
                break;
            default:
                break;
        }
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        if (mCount == 0) return;
        int n = LibreControls.rtCopyRenderState(mRenderFloats, mRenderInts);
        if (n <= 0) return;
        int limit = Math.min(n, mCount);
        float textCenterOffset = -(mFontMetrics.ascent + mFontMetrics.descent) * 0.5f;

        canvas.save();
        canvas.translate(mUsableRect.left, mUsableRect.top);
        for (int i = 0; i < limit; i++) {
            int rf = mRenderInts[i];
            if ((rf & LibreControls.RFLAG_VISIBLE) == 0) continue;

            float alphaMul = mOpacities[i] * mGlobalOpacity;
            if (alphaMul <= 0.004f) continue;

            int b = i * LibreControls.FLOATS_PER_CTRL;
            float left = mRenderFloats[b];
            float top = mRenderFloats[b + 1];
            float right = mRenderFloats[b + 2];
            float bottom = mRenderFloats[b + 3];
            float radius = mRenderFloats[b + 4];

            if ((rf & LibreControls.RFLAG_IS_JOYSTICK) != 0) {
                float baseCx = mRenderFloats[b + 5];
                float baseCy = mRenderFloats[b + 6];
                float knobX = mRenderFloats[b + 7];
                float knobY = mRenderFloats[b + 8];
                float joyRadius = mRenderFloats[b + 9];
                boolean locked = (rf & LibreControls.RFLAG_JOY_LOCKED) != 0;

                // Outer ring background
                int bg = applyAlpha(mBgColors[i], alphaMul);
                if (Color.alpha(bg) > 0) {
                    mFillPaint.setColor(bg);
                    canvas.drawCircle(baseCx, baseCy, joyRadius, mFillPaint);
                }

                // Outer border
                float strokeW = mStrokeWidthsPx[i];
                if (strokeW > 0f) {
                    mStrokePaint.setStrokeWidth(strokeW);
                    mStrokePaint.setColor(applyAlpha(locked ? mAccentColor : mStrokeColors[i], alphaMul));
                    canvas.drawCircle(baseCx, baseCy, Math.max(1f, joyRadius - strokeW * 0.5f), mStrokePaint);
                }

                // Inner knob
                float knobR = joyRadius * JOY_KNOB_RADIUS_RATIO;
                int knobColor = locked ? mAccentColor : Color.argb(180, 255, 255, 255);
                mFillPaint.setColor(applyAlpha(knobColor, alphaMul));
                canvas.drawCircle(knobX, knobY, knobR, mFillPaint);
                continue;
            }

            mRect.set(left, top, right, bottom);
            if (mRect.width() < 1f || mRect.height() < 1f) continue;
            float safeRadius = (Float.isFinite(radius) && radius > 0f) ? radius : 0f;
            Bitmap bmp = mBitmaps[i];
            boolean pressed = (rf & LibreControls.RFLAG_PRESSED) != 0;
            boolean toggled = (rf & LibreControls.RFLAG_TOGGLED) != 0;
            boolean active = pressed || toggled;

            if (bmp != null && !bmp.isRecycled()) {
                mBitmapPaint.setAlpha(Math.round(alphaMul * 255f));
                canvas.drawBitmap(bmp, null, mRect, mBitmapPaint);
            } else {
                boolean hasFill = Color.alpha(mBgColors[i]) > 0;
                boolean hasStroke = mStrokeWidthsPx[i] > 0f && Color.alpha(mStrokeColors[i]) > 0;
                boolean hasLabel = mNames[i] != null && !mNames[i].isEmpty();
                int effectiveBgColor = (!hasFill && !hasStroke && hasLabel)
                        ? FALLBACK_BUTTON_BG
                        : mBgColors[i];
                int bg = applyAlpha(effectiveBgColor, alphaMul);
                if (Color.alpha(bg) > 0) {
                    mFillPaint.setColor(bg);
                    canvas.drawRoundRect(mRect, safeRadius, safeRadius, mFillPaint);
                }
                float strokeW = mStrokeWidthsPx[i];
                if (strokeW > 0f) {
                    mStrokePaint.setStrokeWidth(strokeW);
                    mStrokePaint.setColor(applyAlpha(mStrokeColors[i], alphaMul));
                    canvas.drawRoundRect(mRect, safeRadius, safeRadius, mStrokePaint);
                }
            }

            // Active / pressed / toggled highlight (no extra draw pass when idle)
            if (active) {
                int overlayColor = mIsToggle[i] ? mAccentColor : Color.WHITE;
                int overlayBaseAlpha = mIsToggle[i]
                        ? BackgroundTint.BACKGROUND_TOGGLE_TINT_ALPHA
                        : BackgroundTint.BACKGROUND_DEFAULT_TINT_ALPHA;
                mOverlayPaint.setColor(overlayColor);
                mOverlayPaint.setAlpha(Math.round(overlayBaseAlpha * alphaMul));
                canvas.drawRoundRect(mRect, safeRadius, safeRadius, mOverlayPaint);
            }

            String label = mNames[i];
            if (label != null && !label.isEmpty()) {
                float cx = (left + right) * 0.5f;
                float cy = (top + bottom) * 0.5f + textCenterOffset;
                canvas.save();
                canvas.clipRect(mRect);
                // Crisp 1px offset drop shadow instead of GPU-blurring setShadowLayer()
                mTextPaint.setColor(applyAlpha(mTextShadowColor, alphaMul));
                canvas.drawText(label, cx + 1f, cy + 1f, mTextPaint);
                mTextPaint.setColor(applyAlpha(Color.WHITE, alphaMul));
                canvas.drawText(label, cx, cy, mTextPaint);
                canvas.restore();
            }
        }
        canvas.restore();
    }

    private static int applyAlpha(int color, float mul) {
        int a = Math.round(Color.alpha(color) * mul);
        if (a < 0) a = 0;
        else if (a > 255) a = 255;
        return (color & 0x00FFFFFF) | (a << 24);
    }
}
