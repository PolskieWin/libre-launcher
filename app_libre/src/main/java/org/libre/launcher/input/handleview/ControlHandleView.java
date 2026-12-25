package org.libre.launcher.input.handleview;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;

import androidx.annotation.Nullable;
import androidx.core.content.res.ResourcesCompat;

import org.libre.launcher.R;
import org.libre.launcher.input.buttons.ControlInterface;

public class ControlHandleView extends View {
    public ControlHandleView(Context context) {
        super(context);
        init();
    }

    public ControlHandleView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    private final Drawable mDrawable = ResourcesCompat.getDrawable(getResources(), R.drawable.ic_view_handle, getContext().getTheme());
    private ControlInterface mView;
    private float mXOffset, mYOffset;
    private final ViewTreeObserver.OnPreDrawListener mPositionListener = new ViewTreeObserver.OnPreDrawListener() {
        @Override
        public boolean onPreDraw() {
            if(mView == null || !mView.getControlView().isShown()){
                hide();
                return true;
            }

            positionHandle(mView.getControlView());
            return true;
        }
    };

    private void positionHandle(View target) {
        float x = target.getX() + target.getWidth();
        float y = target.getY() + target.getHeight();
        if (getParent() instanceof ViewGroup) {
            ViewGroup parent = (ViewGroup) getParent();
            float maxX = Math.max(0f, parent.getWidth() - getWidth());
            float maxY = Math.max(0f, parent.getHeight() - getHeight());
            x = Math.max(0f, Math.min(maxX, x));
            y = Math.max(0f, Math.min(maxY, y));
        }
        setX(x);
        setY(y);
    }

    private void init(){
        int size = getResources().getDimensionPixelOffset(R.dimen._22sdp);
        mDrawable.setBounds(0,0,size,size);
        ViewGroup.LayoutParams params = new ViewGroup.LayoutParams(size, size);
        setLayoutParams(params);
        setBackground(mDrawable);
        setTranslationZ(10.5F);
        setVisibility(GONE);
    }

    public void setControlButton(ControlInterface controlInterface){
        if(mView != null) mView.getControlView().getViewTreeObserver().removeOnPreDrawListener(mPositionListener);

        if(controlInterface == null){
            hide();
            return;
        }

        setVisibility(VISIBLE);
        mView = controlInterface;
        mView.getControlView().getViewTreeObserver().addOnPreDrawListener(mPositionListener);

        positionHandle(controlInterface.getControlView());
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (mView == null) return false;
        switch (event.getActionMasked()){
            case MotionEvent.ACTION_DOWN:
                mXOffset = event.getX();
                mYOffset = event.getY();
                break;
            case MotionEvent.ACTION_MOVE: {
                float minSize = 24f * getResources().getDisplayMetrics().density;
                float newX = getX() + event.getX() - mXOffset;
                float newY = getY() + event.getY() - mYOffset;
                View target = mView.getControlView();
                float newW = Math.max(minSize, newX - target.getX());
                float newH = Math.max(minSize, newY - target.getY());
                newX = target.getX() + newW;
                newY = target.getY() + newH;
                if (getParent() instanceof ViewGroup) {
                    ViewGroup parent = (ViewGroup) getParent();
                    newX = Math.max(0f, Math.min(parent.getWidth() - getWidth(), newX));
                    newY = Math.max(0f, Math.min(parent.getHeight() - getHeight(), newY));
                }
                setX(newX);
                setY(newY);
                mView.getProperties().setWidth(newW);
                mView.getProperties().setHeight(newH);
                mView.regenerateDynamicCoordinates();
                break;
            }
        }

        return true;
    }

    public void hide(){
        if(mView != null) {
            mView.getControlView().getViewTreeObserver().removeOnPreDrawListener(mPositionListener);
            mView = null;
        }
        setVisibility(GONE);
    }
}
