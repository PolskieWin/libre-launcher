package org.libre.launcher.input.handleview;

import android.annotation.SuppressLint;
import android.content.Context;
import android.util.AttributeSet;
import android.widget.Button;

import androidx.annotation.Nullable;

import org.libre.launcher.R;
import org.libre.launcher.input.ControlData;
import org.libre.launcher.input.buttons.ControlDrawer;
import org.libre.launcher.input.buttons.ControlInterface;

@SuppressLint("AppCompatCustomView")
public class AddSubButton extends Button implements ActionButtonInterface {
    public AddSubButton(Context context) {super(context); init();}
    public AddSubButton(Context context, @Nullable AttributeSet attrs) {super(context, attrs); init();}

    public void init() {
        setText(R.string.customctrl_addsubbutton);
        setOnClickListener(this);
        setBackgroundResource(R.drawable.bg_drawer_item);
        setTextColor(org.libre.launcher.utils.ThemeColors.get(getContext(), com.google.android.material.R.attr.colorOnSurface));
        setTextSize(12);
    }

    private ControlInterface mCurrentlySelectedButton = null;

    @Override
    public boolean shouldBeVisible() {
        return mCurrentlySelectedButton != null && mCurrentlySelectedButton instanceof ControlDrawer;
    }

    @Override
    public void setFollowedView(ControlInterface view) {
        mCurrentlySelectedButton = view;
    }

    @Override
    public void onClick() {
        performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY);
        if(mCurrentlySelectedButton instanceof ControlDrawer){
            ((ControlDrawer)mCurrentlySelectedButton).getControlLayoutParent().addSubButton(
                    (ControlDrawer)mCurrentlySelectedButton,
                    new ControlData()
            );
        }
    }


}
