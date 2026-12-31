package org.libre.launcher.input;

public final class LibreControls {
    public static final int AIM_LINEAR = 0;
    public static final int AIM_EXPONENTIAL = 1;
    public static final int AIM_SIGMOID = 2;

    // Runtime controls constants (matches rust/libre_controls/src/runtime.rs)
    public static final int MAX_CONTROLS = 256;
    public static final int MAX_ACTIONS = 64;
    public static final int FLOATS_PER_CTRL = 10;

    public static final int KIND_BUTTON = 0;
    public static final int KIND_DRAWER = 1;
    public static final int KIND_SUB_BUTTON = 2;
    public static final int KIND_JOYSTICK = 3;

    public static final int FLAG_TOGGLE = 1 << 0;
    public static final int FLAG_PASSTHRU = 1 << 1;
    public static final int FLAG_SWIPEABLE = 1 << 2;
    public static final int FLAG_DISPLAY_IN_GAME = 1 << 3;
    public static final int FLAG_DISPLAY_IN_MENU = 1 << 4;
    public static final int FLAG_HIDEABLE = 1 << 5;
    public static final int FLAG_JOY_FORWARD_LOCK = 1 << 6;
    public static final int FLAG_JOY_ABSOLUTE = 1 << 7;

    public static final int ORIENT_DOWN = 0;
    public static final int ORIENT_LEFT = 1;
    public static final int ORIENT_UP = 2;
    public static final int ORIENT_RIGHT = 3;
    public static final int ORIENT_FREE = 4;

    public static final int RFLAG_VISIBLE = 1 << 0;
    public static final int RFLAG_PRESSED = 1 << 1;
    public static final int RFLAG_TOGGLED = 1 << 2;
    public static final int RFLAG_IS_JOYSTICK = 1 << 3;
    public static final int RFLAG_IS_DRAWER = 1 << 4;
    public static final int RFLAG_DRAWER_OPEN = 1 << 5;
    public static final int RFLAG_JOY_LOCKED = 1 << 6;

    public static final int OUT_KEY = 1;
    public static final int OUT_SPECIAL = 2;

    public static final int RESULT_CONSUMED = 1 << 16;
    public static final int RESULT_PASSTHROUGH = 1 << 17;
    public static final int RESULT_VISUAL_DIRTY = 1 << 18;

    private static volatile boolean sAvailable = false;
    private static final float[] sDeltaBuf = new float[2];

    static {
        try {
            System.loadLibrary("libre_controls");
        } catch (Throwable ignored) {}
        try {
            System.loadLibrary("mojort");
            sAvailable = nativeInit();
        } catch (Throwable ignored) {
            sAvailable = false;
        }
    }

    private LibreControls() {}

    public static boolean isAvailable() {
        return sAvailable;
    }

    public static void reset() {
        if (sAvailable) nativeReset();
    }

    public static void setSmoothing(float factor) {
        if (sAvailable) nativeSetSmoothing(factor);
    }

    public static int processJoystick(int angle, int strength, int deadzone) {
        if (sAvailable) {
            return nativeProcessJoystick(angle, strength, deadzone);
        }
        if (strength <= deadzone) return -1;
        int norm = ((angle % 360) + 360) % 360;
        return (int) (((norm + 22.5f) / 45f) % 8);
    }

    public static synchronized void processAim(float dx, float dy, float sensitivity, int profile, float accelExp, float[] out) {
        if (sAvailable) {
            nativeProcessAim(dx, dy, sensitivity, profile, accelExp, sDeltaBuf);
            out[0] = sDeltaBuf[0];
            out[1] = sDeltaBuf[1];
        } else {
            out[0] = dx * sensitivity;
            out[1] = dy * sensitivity;
        }
    }

    public static synchronized void processTouch(int pointerId, int action, float x, float y, float sensitivity, float[] out) {
        if (sAvailable) {
            nativeProcessTouch(pointerId, action, x, y, sensitivity, sDeltaBuf);
            out[0] = sDeltaBuf[0];
            out[1] = sDeltaBuf[1];
        } else {
            out[0] = 0f;
            out[1] = 0f;
        }
    }

    public static int mapKeycode(int androidKey) {
        return sAvailable ? nativeMapKeycode(androidKey) : 0;
    }

    public static String convertToLibreJson(String anyJson, float screenW, float screenH, float density) {
        return sAvailable ? nativeConvertToLibreJson(anyJson, screenW, screenH, density) : null;
    }

    public static String convertLibreToPojavJson(String libreJson) {
        return sAvailable ? nativeLibreToPojavJson(libreJson) : null;
    }

    public static float evalExpr(String expr, float screenW, float screenH, float width, float height, float margin, float prefScale, float density) {
        return sAvailable ? nativeEvalExpr(expr, screenW, screenH, width, height, margin, prefScale, density) : 0f;
    }

    public static void rtClear() {
        if (sAvailable) nativeRtClear();
    }

    public static int rtAddControl(
            int kind, int flags, int parentDrawer, int drawerOrient,
            float widthPx, float heightPx, float cornerRadiusPct,
            int k0, int k1, int k2, int k3,
            String dynX, String dynY) {
        return sAvailable
                ? nativeRtAddControl(kind, flags, parentDrawer, drawerOrient, widthPx, heightPx, cornerRadiusPct, k0, k1, k2, k3, dynX, dynY)
                : -1;
    }

    public static void rtLayout(float screenW, float screenH, float density, float marginPx, float prefButtonSize) {
        if (sAvailable) nativeRtLayout(screenW, screenH, density, marginPx, prefButtonSize);
    }

    public static int rtSetVisibility(boolean controlsVisible, boolean isGrabbing, int[] outActions) {
        return sAvailable ? nativeRtSetVisibility(controlsVisible, isGrabbing, outActions) : 0;
    }

    public static int rtOnTouch(int pointerId, int action, float x, float y, float density, int[] outActions) {
        return sAvailable ? nativeRtOnTouch(pointerId, action, x, y, density, outActions) : 0;
    }

    public static int rtReleaseAll(int[] outActions) {
        return sAvailable ? nativeRtReleaseAll(outActions) : 0;
    }

    public static int rtGetCount() {
        return sAvailable ? nativeRtGetCount() : 0;
    }

    public static int rtCopyRenderState(float[] outFloats, int[] outInts) {
        return sAvailable ? nativeRtCopyRenderState(outFloats, outInts) : 0;
    }

    public static native boolean nativeInit();
    public static native void nativeReset();
    public static native void nativeSetSmoothing(float factor);
    public static native int nativeProcessJoystick(int angle, int strength, int deadzone);
    public static native void nativeProcessTouch(int pointerId, int action, float x, float y, float sensitivity, float[] outDelta);
    public static native void nativeProcessAim(float dx, float dy, float sensitivity, int profile, float accelExp, float[] outDelta);
    public static native int nativeMapKeycode(int androidKey);
    public static native String nativeConvertToLibreJson(String json, float screenW, float screenH, float density);
    public static native String nativeLibreToPojavJson(String libreJson);

    public static native float nativeEvalExpr(String expr, float screenW, float screenH, float width, float height, float margin, float prefScale, float density);
    public static native void nativeRtClear();
    public static native int nativeRtAddControl(int kind, int flags, int parentDrawer, int drawerOrient, float widthPx, float heightPx, float cornerRadiusPct, int k0, int k1, int k2, int k3, String dynX, String dynY);
    public static native void nativeRtLayout(float screenW, float screenH, float density, float marginPx, float prefButtonSize);
    public static native int nativeRtSetVisibility(boolean controlsVisible, boolean isGrabbing, int[] outActions);
    public static native int nativeRtOnTouch(int pointerId, int action, float x, float y, float density, int[] outActions);
    public static native int nativeRtReleaseAll(int[] outActions);
    public static native int nativeRtGetCount();
    public static native int nativeRtCopyRenderState(float[] outFloats, int[] outInts);
}
