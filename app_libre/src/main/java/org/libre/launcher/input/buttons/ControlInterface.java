package org.libre.launcher.input.buttons;

import static android.view.View.GONE;
import static android.view.View.VISIBLE;
import static org.libre.launcher.prefs.LauncherPreferences.PREF_BUTTONSIZE;

import android.annotation.SuppressLint;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;

import androidx.annotation.CallSuper;
import androidx.annotation.NonNull;
import androidx.core.math.MathUtils;

import org.libre.launcher.Tools;
import org.libre.launcher.input.ControlCoordinateSpace;
import org.libre.launcher.input.ControlData;
import org.libre.launcher.input.ControlLayout;
import org.libre.launcher.input.LayoutBitmaps;
import org.libre.launcher.input.handleview.EditControlSideDialog;
import org.libre.launcher.game.platform.input.PlatformGrabListener;
import org.libre.launcher.game.platform.Platform;



/**
 * Interface injecting custom behavior to a View.
 * Most of the injected behavior is editing behavior,
 * sending keys has to be implemented by sub classes.
 */
public interface ControlInterface extends View.OnLongClickListener, PlatformGrabListener {
    /**
     * Get this ControlInterface implementation as a View.
     * @return this
     */
    View getControlView();

    ControlData getProperties();

    default void setProperties(ControlData properties) {
        setProperties(properties, true);
    }

    /**
     * Remove the button presence from the CustomControl object
     * You need to use {getControlParent()} for this.
     */
    void removeButton();

    /**
     * Duplicate the data of the button and add a view with the duplicated data
     * Relies on the ControlLayout for the implementation.
     */
    void cloneButton();

    default void setVisible(boolean isVisible) {
        if(getProperties().isHideable)
            getControlView().setVisibility(isVisible ? VISIBLE : GONE);
    }

    void handlePressed();
    void handleReleased();

    /**
     * Load the values and hide non useful forms
     */
    void loadEditValues(EditControlSideDialog editControlDialog);

    @Override
    default void onGrabState(boolean isGrabbing) {
        if (getControlLayoutParent() == null || getControlLayoutParent().getModifiable()) return; // Disable when edited
        setVisible(((getProperties().displayInGame && isGrabbing) || (getProperties().displayInMenu && !isGrabbing))
                && getControlLayoutParent().areControlVisible());
    }

    default ControlLayout getControlLayoutParent() {
        return (ControlLayout) getControlView().getParent();
    }

    /**
     * Apply conversion steps for when the view is created
     */
    default ControlData preProcessProperties(ControlData properties, ControlLayout layout) {
        // Visibility only: layout scale normalization runs once in ControlLayout.loadLayout()
        // so toggling between editor and play mode never double-scales dimensions.
        properties.isHideable = !properties.containsKeycode(ControlData.SPECIALBTN_TOGGLECTRL) && !properties.containsKeycode(ControlData.SPECIALBTN_VIRTUALMOUSE);

        return properties;
    }

    default void updateProperties() {
        setProperties(getProperties());
    }

    /* This function should be overridden to store the properties */
    @CallSuper
    default void setProperties(ControlData properties, boolean changePos) {
        if(changePos && !getControlView().isInLayout()) {
            getControlView().requestLayout();
        }
    }

    /**
     * Apply the background according to properties
     */
    default void setBackground() {
        Drawable drawable = getControlView().getBackground();
        String bitmapTag = getProperties().bitmapTag;
        boolean usedBitmap = false;
        if (Tools.isValidString(bitmapTag)) {
            LayoutBitmaps storage = getControlLayoutParent().getBitmaps();
            Bitmap bgBitmap = storage != null ? storage.getBitmap(bitmapTag) : null;
            if (bgBitmap != null && !bgBitmap.isRecycled()) {
                if (drawable instanceof BitmapDrawable && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    ((BitmapDrawable) drawable).setBitmap(bgBitmap);
                } else {
                    drawable = new BitmapDrawable(getControlView().getResources(), bgBitmap);
                }
                usedBitmap = true;
            }
        }
        if (!usedBitmap) {
            GradientDrawable gd = drawable instanceof GradientDrawable ?
                    (GradientDrawable) drawable : new GradientDrawable();
            int strokePx = (int) Tools.dpToPx(getProperties().strokeWidth * (getControlLayoutParent().getLayoutScale() / 100f));
            int bgColor = getProperties().bgColor;
            int strokeColor = getProperties().strokeColor;
            if (Color.alpha(bgColor) == 0
                    && (strokePx < 1 || Color.alpha(strokeColor) == 0)
                    && Tools.isValidString(getProperties().name)) {
                bgColor = 0x4D000000;
            }
            gd.setColor(bgColor);
            gd.setStroke(strokePx, strokeColor);
            gd.setCornerRadius(computeCornerRadius(getProperties().cornerRadius));
            drawable = gd;
        }

        getControlView().setBackground(drawable);
    }

    /**
     * Apply the dynamic equation on the x axis.
     *
     * @param dynamicX The equation to compute the position from
     */
    default void setDynamicX(String dynamicX) {
        getProperties().dynamicX = dynamicX;
    }

    /**
     * Apply the dynamic equation on the y axis.
     *
     * @param dynamicY The equation to compute the position from
     */
    default void setDynamicY(String dynamicY) {
        getProperties().dynamicY = dynamicY;
    }

    /**
     * Generate a dynamic equation from an absolute position, used to scale properly across devices
     *
     * @param x The absolute position on the horizontal axis
     * @return The equation as a String
     */
    default String generateDynamicX(float x) {
        Rect usable = new Rect();
        ControlCoordinateSpace.computeUsableRect(getControlLayoutParent(), usable);
        return ControlCoordinateSpace.generateNormalizedX(x, getProperties().getWidth(), usable);
    }

    /**
     * Generate a dynamic equation from an absolute position, used to scale properly across devices
     *
     * @param y The absolute position on the vertical axis
     * @return The equation as a String
     */
    default String generateDynamicY(float y) {
        Rect usable = new Rect();
        ControlCoordinateSpace.computeUsableRect(getControlLayoutParent(), usable);
        return ControlCoordinateSpace.generateNormalizedY(y, getProperties().getHeight(), usable);
    }

    /**
     * Regenerate and apply coordinates with supposedly modified properties
     */
    default void regenerateDynamicCoordinates() {
        getProperties().dynamicX = generateDynamicX(getControlView().getX());
        getProperties().dynamicY = generateDynamicY(getControlView().getY());
        updateProperties();
    }

    /**
     * Do a pre-conversion of an equation using values from a button,
     * so the variables can be used for another button
     * <p>
     * Internal use only.
     *
     * @param equation The dynamic position as a String
     * @param button   The button to get the values from.
     * @return The pre-processed equation as a String.
     */
    default String applySize(String equation, ControlInterface button) {
        return equation
                .replace("${right}", "(${screen_width} - ${width})")
                .replace("${bottom}", "(${screen_height} - ${height})")
                .replace("${height}", "(px(" + Tools.pxToDp(button.getProperties().getHeight()) + ") /" + PREF_BUTTONSIZE + " * ${preferred_scale})")
                .replace("${width}", "(px(" + Tools.pxToDp(button.getProperties().getWidth()) + ") / " + PREF_BUTTONSIZE + " * ${preferred_scale})");
    }


    /**
     * Convert a corner radius percentage into a px corner radius,
     * smoothly scaling relative to button height.
     */
    default float computeCornerRadius(float radiusInPercent) {
        if (getProperties() == null || !Float.isFinite(radiusInPercent) || radiusInPercent <= 0f) return 0f;
        float height = getProperties().getHeight();
        if (height <= 0 && getControlView() != null && getControlView().getHeight() > 0) {
            height = getControlView().getHeight();
        }
        if (height <= 0) {
            height = getProperties().getWidth();
            if (height <= 0 && getControlView() != null && getControlView().getWidth() > 0) {
                height = getControlView().getWidth();
            }
        }
        if (height <= 0) return 0f;
        return (height / 2f) * (radiusInPercent / 100f);
    }

    /**
     * Passe a series of checks to determine if the ControlButton isn't available to be snapped on.
     *
     * @param button The button to check
     * @return whether or not the button
     */
    @SuppressWarnings("BooleanMethodIsAlwaysInverted")
    default boolean canSnap(ControlInterface button) {
        float MIN_DISTANCE = getSnapDistance();

        if (button == this) return false;
        return !(org.libre.launcher.utils.MathUtils.dist(
                button.getControlView().getX() + button.getControlView().getWidth() / 2f,
                button.getControlView().getY() + button.getControlView().getHeight() / 2f,
                getControlView().getX() + getControlView().getWidth() / 2f,
                getControlView().getY() + getControlView().getHeight() / 2f)
                > Math.max(button.getControlView().getWidth() / 2f + getControlView().getWidth() / 2f,
                button.getControlView().getHeight() / 2f + getControlView().getHeight() / 2f) + MIN_DISTANCE);
    }

    /**
     * Try to snap, then align to neighboring buttons, given the provided coordinates.
     * The new position is automatically applied to the View,
     * regardless of if the View snapped or not.
     * <p>
     * The new position is always dynamic, thus replacing previous dynamic positions
     *
     * @param x Coordinate on the x axis
     * @param y Coordinate on the y axis
     */
    default void snapAndAlign(float x, float y) {
        final float MIN_DISTANCE = getSnapDistance();
        final float MARGIN = ControlCoordinateSpace.getMarginPx();
        final ControlLayout parent = getControlLayoutParent();
        final Rect usable = new Rect();
        ControlCoordinateSpace.computeUsableRect(parent, usable);

        final View selfView = getControlView();
        final float selfW = selfView.getWidth() > 0 ? selfView.getWidth() : getProperties().getWidth();
        final float selfH = selfView.getHeight() > 0 ? selfView.getHeight() : getProperties().getHeight();

        float maxX = Math.max(usable.left, usable.right - selfW);
        float maxY = Math.max(usable.top, usable.bottom - selfH);
        float snappedX = MathUtils.clamp(x, usable.left, maxX);
        float snappedY = MathUtils.clamp(y, usable.top, maxY);

        boolean xSnapped = false;
        boolean ySnapped = false;

        for (ControlInterface button : parent.getButtonChildren()) {
            if (!canSnap(button)) continue;

            View otherView = button.getControlView();
            float button_top = otherView.getY();
            float button_bottom = button_top + otherView.getHeight();
            float button_left = otherView.getX();
            float button_right = button_left + otherView.getWidth();

            float top = snappedY;
            float bottom = snappedY + selfH;
            float left = snappedX;
            float right = snappedX + selfW;

            if (!ySnapped) {
                if (Math.abs(top - button_bottom) < MIN_DISTANCE) { // Bottom snap
                    snappedY = button_bottom + MARGIN;
                    ySnapped = true;
                } else if (Math.abs(button_top - bottom) < MIN_DISTANCE) { // Top snap
                    snappedY = button_top - selfH - MARGIN;
                    ySnapped = true;
                }
                if (ySnapped && !xSnapped) {
                    if (Math.abs(button_left - left) < MIN_DISTANCE) { // Left align snap
                        snappedX = button_left;
                        xSnapped = true;
                    } else if (Math.abs(button_right - right) < MIN_DISTANCE) { // Right align snap
                        snappedX = button_right - selfW;
                        xSnapped = true;
                    }
                }
            }

            if (!xSnapped) {
                if (Math.abs(button_left - right) < MIN_DISTANCE) { // Left snap
                    snappedX = button_left - selfW - MARGIN;
                    xSnapped = true;
                } else if (Math.abs(left - button_right) < MIN_DISTANCE) { // Right snap
                    snappedX = button_right + MARGIN;
                    xSnapped = true;
                }
                if (xSnapped && !ySnapped) {
                    if (Math.abs(button_top - top) < MIN_DISTANCE) { // Top align snap
                        snappedY = button_top;
                        ySnapped = true;
                    } else if (Math.abs(button_bottom - bottom) < MIN_DISTANCE) { // Bottom align snap
                        snappedY = button_bottom - selfH;
                        ySnapped = true;
                    }
                }
            }
        }

        snappedX = MathUtils.clamp(snappedX, usable.left, maxX);
        snappedY = MathUtils.clamp(snappedY, usable.top, maxY);

        selfView.setX(snappedX);
        selfView.setY(snappedY);

        // Store compact normalized 0.0-1.0 expressions instead of chaining neighbor formulas.
        setDynamicX(ControlCoordinateSpace.generateNormalizedX(snappedX, getProperties().getWidth(), usable));
        setDynamicY(ControlCoordinateSpace.generateNormalizedY(snappedY, getProperties().getHeight(), usable));
    }

    /**
     * Wrapper for multiple injections at once
     */
    default void injectBehaviors() {
        injectProperties();
        injectTouchEventBehavior();
        injectLayoutParamBehavior();
        injectGrabListenerBehavior();
    }

    /**
     * Inject the grab listener, remove it when the view is gone
     */
    default void injectGrabListenerBehavior() {
        if (getControlView() == null) {
            Log.e(ControlInterface.class.toString(), "Failed to inject grab listener behavior !");
            return;
        }


        getControlView().addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(@NonNull View v) {
                Platform.addGrabListener(ControlInterface.this);
            }

            @Override
            public void onViewDetachedFromWindow(@NonNull View v) {
                Platform.removeGrabListener(ControlInterface.this);
            }
        });


    }

    default void injectProperties() {
        getControlView().setTranslationZ(10);
    }

    /**
     * Inject a touch listener on the view to make editing controls straight forward
     */
    default void injectTouchEventBehavior() {
        getControlView().setOnTouchListener(new View.OnTouchListener() {
            private boolean mCanTriggerLongClick = true;
            private float downX, downY;
            private float downRawX, downRawY;

            @SuppressLint("ClickableViewAccessibility")
            @Override
            public boolean onTouch(View view, MotionEvent event) {
                if (!getControlLayoutParent().getModifiable()) {
                    // Basically, editing behavior is forced while in game behavior is specific
                    view.onTouchEvent(event);
                    return true;
                }

                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        mCanTriggerLongClick = true;
                        downRawX = event.getRawX();
                        downRawY = event.getRawY();
                        downX = downRawX - view.getX();
                        downY = downRawY - view.getY();
                        break;

                    case MotionEvent.ACTION_MOVE:
                        if (mCanTriggerLongClick
                                && (Math.abs(event.getRawX() - downRawX) > 8 || Math.abs(event.getRawY() - downRawY) > 8)) {
                            mCanTriggerLongClick = false;
                        }
                        if (!mCanTriggerLongClick) {
                            Rect usable = new Rect();
                            ControlLayout parent = getControlLayoutParent();
                            ControlCoordinateSpace.computeUsableRect(parent, usable);
                            parent.adaptPanelPosition();
                            float clampedX = MathUtils.clamp(event.getRawX() - downX, usable.left, Math.max(usable.left, usable.right - view.getWidth()));
                            float clampedY = MathUtils.clamp(event.getRawY() - downY, usable.top, Math.max(usable.top, usable.bottom - view.getHeight()));
                            snapAndAlign(clampedX, clampedY);
                            parent.setModified(true);
                        }
                        break;
                    case MotionEvent.ACTION_UP:
                        if (mCanTriggerLongClick) {
                            onLongClick(view);
                        } else {
                            // Internally, setX and setY just set the view translation.
                            // Reset before layout to apply the layout pos correctly.
                            view.setTranslationX(0);
                            view.setTranslationY(0);
                            view.requestLayout();
                        }
                        break;
                }
                return true;
            }
        });
    }

    default void injectLayoutParamBehavior() {
        getControlView().addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (l != ol || t != ot || r != or || b != ob) {
                setBackground();
            }
        });
    }

    @Override
    default boolean onLongClick(View v) {
        if (getControlLayoutParent().getModifiable()) {
            getControlLayoutParent().editControlButton(this);
            if (getControlLayoutParent().mActionRow != null) {
                getControlLayoutParent().mActionRow.hide();
            }
        }

        return true;
    }

    static float getSnapDistance() {
        try {
            return Tools.dpToPx(6);
        } catch (Throwable t) {
            return 6.0f;
        }
    }

    static float getMarginDistance() {
        try {
            return Tools.dpToPx(2);
        } catch (Throwable t) {
            return 2.0f;
        }
    }
}
