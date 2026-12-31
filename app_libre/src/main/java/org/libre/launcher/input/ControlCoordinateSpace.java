package org.libre.launcher.input;

import android.content.Context;
import android.graphics.Insets;
import android.graphics.Rect;
import android.os.Build;
import android.view.DisplayCutout;
import android.view.View;
import android.view.WindowInsets;

import org.libre.launcher.Tools;
import org.libre.launcher.input.buttons.ControlInterface;
import org.libre.launcher.prefs.LauncherPreferences;

/**
 * Single source of truth for usable display bounds (after cutout/system-bar insets),
 * density, margin, layout scale normalization, and normalized 0.0-1.0 coordinate expressions
 * shared by both the controls editor and the Rust gameplay overlay.
 */
public final class ControlCoordinateSpace {
    private static final int[] TMP_CONTAINER_LOC = new int[2];
    private static final int[] TMP_CONTENT_LOC = new int[2];

    private ControlCoordinateSpace() {}

    public static void computeUsableRect(View container, Rect outRect) {
        if (container == null) {
            outRect.setEmpty();
            return;
        }
        int left = container.getPaddingLeft();
        int top = container.getPaddingTop();
        int right = Math.max(left, container.getWidth() - container.getPaddingRight());
        int bottom = Math.max(top, container.getHeight() - container.getPaddingBottom());

        if (!LauncherPreferences.PREF_IGNORE_NOTCH && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            WindowInsets rootInsets = container.getRootWindowInsets();
            if (rootInsets != null) {
                int insetLeft = 0;
                int insetTop = 0;
                int insetRight = 0;
                int insetBottom = 0;

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Insets cutout = rootInsets.getInsets(WindowInsets.Type.displayCutout());
                    insetLeft = cutout.left;
                    insetTop = cutout.top;
                    insetRight = cutout.right;
                    insetBottom = cutout.bottom;
                } else {
                    DisplayCutout cutout = rootInsets.getDisplayCutout();
                    if (cutout != null) {
                        insetLeft = cutout.getSafeInsetLeft();
                        insetTop = cutout.getSafeInsetTop();
                        insetRight = cutout.getSafeInsetRight();
                        insetBottom = cutout.getSafeInsetBottom();
                    }
                }

                // Subtract any inset already consumed as padding on android.R.id.content
                // so DisplayCutout/system-bar padding is never applied twice.
                View contentView = container.getRootView() != null
                        ? container.getRootView().findViewById(android.R.id.content)
                        : null;
                if (contentView != null && contentView != container) {
                    contentView.getLocationInWindow(TMP_CONTENT_LOC);
                    container.getLocationInWindow(TMP_CONTAINER_LOC);
                    int contentPaddedLeft = TMP_CONTAINER_LOC[0] - TMP_CONTENT_LOC[0] + contentView.getPaddingLeft();
                    int contentPaddedTop = TMP_CONTAINER_LOC[1] - TMP_CONTENT_LOC[1] + contentView.getPaddingTop();
                    int contentRightEdge = TMP_CONTENT_LOC[0] + contentView.getWidth() - contentView.getPaddingRight();
                    int containerRightEdge = TMP_CONTAINER_LOC[0] + container.getWidth();
                    int contentBottomEdge = TMP_CONTENT_LOC[1] + contentView.getHeight() - contentView.getPaddingBottom();
                    int containerBottomEdge = TMP_CONTAINER_LOC[1] + container.getHeight();

                    int appliedLeft = Math.max(0, Math.max(contentView.getPaddingLeft(), contentPaddedLeft));
                    int appliedTop = Math.max(0, Math.max(contentView.getPaddingTop(), contentPaddedTop));
                    int appliedRight = Math.max(0, Math.max(contentView.getPaddingRight(), containerRightEdge - contentRightEdge));
                    int appliedBottom = Math.max(0, Math.max(contentView.getPaddingBottom(), containerBottomEdge - contentBottomEdge));

                    insetLeft = Math.max(0, insetLeft - appliedLeft);
                    insetTop = Math.max(0, insetTop - appliedTop);
                    insetRight = Math.max(0, insetRight - appliedRight);
                    insetBottom = Math.max(0, insetBottom - appliedBottom);
                }

                left = Math.min(right, left + insetLeft);
                top = Math.min(bottom, top + insetTop);
                right = Math.max(left, right - insetRight);
                bottom = Math.max(top, bottom - insetBottom);
            }
        }

        outRect.set(left, top, right, bottom);
    }

    public static float getDensity(Context context) {
        if (Tools.currentDisplayMetrics != null && Tools.currentDisplayMetrics.density > 0f) {
            return Tools.currentDisplayMetrics.density;
        }
        if (context != null && context.getResources() != null) {
            float d = context.getResources().getDisplayMetrics().density;
            if (d > 0f) return d;
        }
        return Tools.dpToPx(1f);
    }

    public static float getMarginPx() {
        return ControlInterface.getMarginDistance();
    }

    public static void normalizeLayoutScale(CustomControls layout, float targetScale) {
        if (layout == null) return;
        float oldScale = layout.scaledAt > 0f ? layout.scaledAt : 100f;
        float safeTarget = targetScale > 0f ? targetScale : 100f;
        if (Math.abs(oldScale - safeTarget) > 1e-4f) {
            float factor = safeTarget / oldScale;
            if (layout.mControlDataList != null) {
                for (ControlData data : layout.mControlDataList) {
                    scaleControlData(data, factor);
                }
            }
            if (layout.mDrawerDataList != null) {
                for (ControlDrawerData drawer : layout.mDrawerDataList) {
                    if (drawer == null) continue;
                    scaleControlData(drawer.properties, factor);
                    if (drawer.buttonProperties != null) {
                        for (ControlData sub : drawer.buttonProperties) {
                            scaleControlData(sub, factor);
                        }
                    }
                }
            }
            if (layout.mJoystickDataList != null) {
                for (ControlJoystickData joy : layout.mJoystickDataList) {
                    scaleControlData(joy, factor);
                }
            }
        }
        layout.scaledAt = safeTarget;
    }

    public static void scaleNewControlData(ControlData data, float targetScale) {
        if (data == null) return;
        float safeTarget = targetScale > 0f ? targetScale : 100f;
        if (Math.abs(safeTarget - 100f) > 1e-4f) {
            scaleControlData(data, safeTarget / 100f);
        }
    }

    private static void scaleControlData(ControlData data, float factor) {
        if (data == null) return;
        data.setWidth(data.getWidth() * factor);
        data.setHeight(data.getHeight() * factor);
    }

    public static String generateNormalizedX(float xPx, float btnWidthPx, Rect usableRect) {
        float uw = Math.max(1, usableRect.width());
        float relX = xPx - usableRect.left;
        if (relX + (btnWidthPx * 0.5f) > uw * 0.5f) {
            float ratio = clamp01((relX + btnWidthPx) / uw);
            return ratio + " * ${screen_width} - ${width}";
        }
        float ratio = clamp01(relX / uw);
        return ratio + " * ${screen_width}";
    }

    public static String generateNormalizedY(float yPx, float btnHeightPx, Rect usableRect) {
        float uh = Math.max(1, usableRect.height());
        float relY = yPx - usableRect.top;
        if (relY + (btnHeightPx * 0.5f) > uh * 0.5f) {
            float ratio = clamp01((relY + btnHeightPx) / uh);
            return ratio + " * ${screen_height} - ${height}";
        }
        float ratio = clamp01(relY / uh);
        return ratio + " * ${screen_height}";
    }

    private static float clamp01(float v) {
        if (!Float.isFinite(v)) return 0f;
        if (v < 0f) return 0f;
        if (v > 1f) return 1f;
        return v;
    }
}
