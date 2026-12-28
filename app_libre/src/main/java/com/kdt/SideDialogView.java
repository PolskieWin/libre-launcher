package com.kdt;


import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ObjectAnimator;
import android.content.Context;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.widget.Button;
import android.widget.TextView;

import androidx.annotation.CallSuper;
import androidx.annotation.LayoutRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.core.content.res.ResourcesCompat;

import org.libre.launcher.R;

/**
 * The base class for side dialog views
 * A side dialog is a dialog appearing from one side of the screen
 */
public abstract class SideDialogView {

    private final ViewGroup mParent;
    private final @LayoutRes int mLayoutId;
    private ViewGroup mDialogLayout;
    private DefocusableScrollView mScrollView;
    protected View mDialogContent;

    protected final int mMargin;
    private ObjectAnimator mSideDialogAnimator;
    protected boolean mDisplaying = false;

    /* UI elements */
    private Button mStartButton, mEndButton;
    private TextView mTitleTextview;
    private View mTitleDivider;
    private ViewGroup mHeaderActionsContainer;
    private View mHeaderActionsDivider;

    /* Data to store when the UI element has yet to be inflated */
    private @StringRes int mStartButtonStringId, mEndButtonStringId, mTitleStringId;
    private View.OnClickListener mStartButtonListener, mEndButtonListener;


    public SideDialogView(Context context, ViewGroup parent, @LayoutRes int layoutId) {
        mMargin = Math.round(10 * context.getResources().getDisplayMetrics().density);
        mParent = parent;
        mLayoutId = layoutId;
    }

    protected boolean matchParentHeight() {
        return false;
    }

    protected ViewGroup getHeaderActionsContainer() {
        return mHeaderActionsContainer;
    }

    protected View getHeaderActionsDivider() {
        return mHeaderActionsDivider;
    }

    protected void scrollToTop() {
        if (mScrollView != null) {
            mScrollView.scrollTo(0, 0);
        }
    }

    public void setTitle(@StringRes int textId) {
        mTitleStringId = textId;
        if (mDialogLayout != null) {
            mTitleTextview.setText(textId);
            mTitleTextview.setVisibility(View.VISIBLE);
            mTitleDivider.setVisibility(View.VISIBLE);
        }
    }

    public final void setStartButtonListener(@StringRes int textId, @Nullable View.OnClickListener listener) {
        mStartButtonStringId = textId;
        mStartButtonListener = listener;
        if (mDialogLayout != null) setButton(mStartButton, textId, listener);
    }

    public final void setEndButtonListener(@StringRes int textId, @Nullable View.OnClickListener listener) {
        mEndButtonStringId = textId;
        mEndButtonListener = listener;
        if (mDialogLayout != null) setButton(mEndButton, textId, listener);
    }

    private void setButton(@NonNull Button button, @StringRes int textId, @Nullable View.OnClickListener listener) {
        button.setText(textId);
        button.setOnClickListener(listener);
        button.setVisibility(View.VISIBLE);
    }


    private void inflateLayout() {
        if(mDialogLayout != null) {
            Log.w("SideDialogView", "Layout already inflated");
            return;
        }

        // Inflate layouts
        mDialogLayout = (ViewGroup) LayoutInflater.from(mParent.getContext()).inflate(R.layout.dialog_side_dialog, mParent, false);
        mScrollView = mDialogLayout.findViewById(R.id.side_dialog_scrollview);
        mStartButton = mDialogLayout.findViewById(R.id.side_dialog_start_button);
        mEndButton = mDialogLayout.findViewById(R.id.side_dialog_end_button);
        mTitleTextview = mDialogLayout.findViewById(R.id.side_dialog_title_textview);
        mTitleDivider = mDialogLayout.findViewById(R.id.side_dialog_title_divider);
        mHeaderActionsContainer = mDialogLayout.findViewById(R.id.side_dialog_header_actions);
        mHeaderActionsDivider = mDialogLayout.findViewById(R.id.side_dialog_header_divider);

        if (matchParentHeight()) {
            ViewGroup.LayoutParams lp = mDialogLayout.getLayoutParams();
            if (lp != null) {
                lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
                if (lp instanceof ViewGroup.MarginLayoutParams) {
                    int vMargin = Math.round(12 * mParent.getContext().getResources().getDisplayMetrics().density);
                    ((ViewGroup.MarginLayoutParams) lp).topMargin = vMargin;
                    ((ViewGroup.MarginLayoutParams) lp).bottomMargin = vMargin;
                }
                mDialogLayout.setLayoutParams(lp);
            }
        }

        LayoutInflater.from(mParent.getContext()).inflate(mLayoutId, mScrollView, true);
        mDialogContent = mScrollView.getChildAt(0);

        // Attach layouts
        mParent.addView(mDialogLayout);

        mSideDialogAnimator = ObjectAnimator.ofFloat(mDialogLayout, "x", 0).setDuration(600);
        mSideDialogAnimator.setInterpolator(new AccelerateDecelerateInterpolator());

        mDialogLayout.setElevation(10);
        mDialogLayout.setTranslationZ(10);

        mDialogLayout.setVisibility(View.GONE);
        mDialogLayout.setBackground(ResourcesCompat.getDrawable(mDialogLayout.getResources(), R.drawable.background_control_editor, mDialogLayout.getContext().getTheme()));
        mDialogLayout.setClipToOutline(true);

        // Set up UI elements
        if (mTitleStringId != 0) setTitle(mTitleStringId);
        if (mStartButtonStringId != 0) setStartButtonListener(mStartButtonStringId, mStartButtonListener);
        if (mEndButtonStringId != 0) setEndButtonListener(mEndButtonStringId, mEndButtonListener);
    }

    /** Destroy the layout, cleanup variables */
    private void deflateLayout() {
        if(mDialogLayout == null) {
            Log.w("SideDialogView", "Layout not inflated");
            return;
        }

        mSideDialogAnimator.removeAllUpdateListeners();
        mSideDialogAnimator.removeAllListeners();

        mParent.removeView(mDialogLayout);

        mDialogLayout = null;
        mScrollView = null;
        mSideDialogAnimator = null;
        mDialogContent = null;
        mTitleTextview = null;
        mTitleDivider = null;
        mHeaderActionsContainer = null;
        mHeaderActionsDivider = null;
        mStartButton = null;
        mEndButton = null;
    }


    /**
     * Slide the layout into the visible screen area
     */
    @CallSuper
    public final void appear(boolean fromRight) {
        if (mDialogLayout == null) {
            inflateLayout();
            onInflate();
        }

        if (mSideDialogAnimator != null) {
            mSideDialogAnimator.removeAllListeners();
            mSideDialogAnimator.cancel();
        }

        // To avoid UI sizing issue when the dialog is not fully inflated
        onAppear();
        final ViewGroup parent = getParent();
        mDialogLayout.setVisibility(View.VISIBLE);
        mDisplaying = true;
        mDialogLayout.post(() -> {
            if (mDialogLayout == null || !mDisplaying) return;
            if (mSideDialogAnimator == null) throw new RuntimeException("Unexpected side animator state when dialog is inflated");
            int parentW = parent.getWidth();
            int parentH = parent.getHeight();
            float density = mDialogLayout.getResources().getDisplayMetrics().density;
            int minW = Math.round(240 * density);
            int maxW = Math.max(minW, (int) (parentW * 0.44f));
            int desiredW = mDialogLayout.getWidth() > 0 ? mDialogLayout.getWidth() : mDialogLayout.getMeasuredWidth();
            ViewGroup.LayoutParams lp = mDialogLayout.getLayoutParams();
            if (lp != null && parentW > 0) {
                int clampedW = Math.min(desiredW > 0 ? desiredW : mDialogLayout.getResources().getDimensionPixelSize(R.dimen._260sdp), maxW);
                if (lp.width != clampedW) {
                    lp.width = clampedW;
                    mDialogLayout.setLayoutParams(lp);
                    desiredW = clampedW;
                }
            }
            if (!matchParentHeight() && lp != null && parentH > 0) {
                int vMargin = Math.round(12 * density);
                int maxH = Math.max(0, parentH - 2 * vMargin);
                int curH = mDialogLayout.getHeight() > 0 ? mDialogLayout.getHeight() : mDialogLayout.getMeasuredHeight();
                if (curH > maxH && maxH > 0) {
                    lp.height = maxH;
                    mDialogLayout.setLayoutParams(lp);
                }
            }
            int dialogW = desiredW > 0 ? desiredW : mDialogLayout.getMeasuredWidth();
            if (fromRight) {
                float startX = parentW + mMargin;
                float endX = parentW - dialogW - mMargin;
                mDialogLayout.setX(startX);
                mSideDialogAnimator.setFloatValues(startX, endX);
                mSideDialogAnimator.start();
            } else {
                float startX = -dialogW - mMargin;
                float endX = mMargin;
                mDialogLayout.setX(startX);
                mSideDialogAnimator.setFloatValues(startX, endX);
                mSideDialogAnimator.start();
            }
        });
    }

    protected final boolean isAtRight() {
        if(mDialogLayout == null) throw new RuntimeException("attempted to check dialog position when deflated");
        return mDialogLayout.getX() > getParent().getWidth() / 2f;
    }

    /**
     * Slide out the layout
     * @param destroy Whether the layout should be destroyed after disappearing.
     *                Recommended to be true if the layout is not going to be used anymore
     */
    @CallSuper
    public final void disappear(boolean destroy) {
        if(mDialogLayout == null) {
            Log.w("SideDialogView", "Layout not inflated");
            return;
        }

        if (mSideDialogAnimator != null) {
            mSideDialogAnimator.removeAllListeners();
            mSideDialogAnimator.cancel();
        }

        if (!mDisplaying) {
            mDialogLayout.setVisibility(View.GONE);
            if(destroy) {
                onDisappear();
                onDestroy();
                deflateLayout();
            }
            return;
        }

        mDisplaying = false;
        int dialogW = mDialogLayout.getWidth() > 0 ? mDialogLayout.getWidth() : mDialogLayout.getMeasuredWidth();
        int parentW = getParent().getWidth();
        float startX = mDialogLayout.getX();
        float endX = isAtRight() ? (parentW + mMargin) : (-dialogW - mMargin);
        mSideDialogAnimator.setFloatValues(startX, endX);

        if(destroy) {
            onDisappear();
            onDestroy();
        }
        mSideDialogAnimator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (!mDisplaying && mDialogLayout != null) {
                    mDialogLayout.setVisibility(View.GONE);
                    if (destroy) {
                        deflateLayout();
                    }
                }
            }
        });

        mSideDialogAnimator.start();
    }

    private ViewGroup getParent() {
        return (ViewGroup) mDialogLayout.getParent();
    }

    /** @return Whether the dialog is currently displaying */
    public final boolean isDisplaying(){
        return mDisplaying;
    }

    /**
     * Called when the dialog is inflated, ideal for setting up UI elements bindings
     */
    protected void onInflate() {}

    /**
     * Called after the dialog has appeared
     */
    protected void onAppear() {}

    /**
     * Called after the dialog has disappeared
     */
    protected void onDisappear() {}

    /**
     * Called before the dialog gets destroyed (removing views from parent)
     * Ideal for cleaning up resources
     */
    protected void onDestroy() {}


}
