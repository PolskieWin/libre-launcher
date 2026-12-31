package org.libre.launcher.input;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import static android.content.Context.INPUT_METHOD_SERVICE;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Insets;
import android.graphics.Point;
import android.graphics.Rect;
import android.os.Build;
import android.util.AttributeSet;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.Toast;

import androidx.annotation.RequiresApi;
import androidx.appcompat.app.AlertDialog;

import com.google.gson.JsonSyntaxException;
import com.kdt.pickafile.FileListView;
import com.kdt.pickafile.FileSelectedListener;

import org.libre.launcher.game.GameView;

import org.libre.launcher.R;
import org.libre.launcher.Tools;
import org.libre.launcher.input.buttons.ControlButton;
import org.libre.launcher.input.buttons.ControlDrawer;
import org.libre.launcher.input.buttons.ControlInterface;
import org.libre.launcher.input.buttons.ControlJoystick;
import org.libre.launcher.input.buttons.ControlSubButton;
import org.libre.launcher.input.handleview.ActionRow;
import org.libre.launcher.input.handleview.ControlHandleView;
import org.libre.launcher.input.handleview.EditControlSideDialog;
import org.libre.launcher.game.platform.Platform;
import org.libre.launcher.prefs.LauncherPreferences;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

public class ControlLayout extends FrameLayout {
	protected CustomControls mLayout;
	/* Accessible when inside the game by ControlInterface implementations, cached for perf. */
	private GameView mGameSurface = null;

	/* Cache to buttons for performance purposes */
	private List<ControlInterface> mButtons;
	private boolean mModifiable = false;
	private boolean mIsModified;
	private boolean mControlVisible = false;

	private float mButtonsOpacity = 1.0f;

	private EditControlSideDialog mControlDialog = null;
	private ControlHandleView mHandleView;
	private ControlButtonMenuListener mMenuListener;
	private RustControlsOverlayView mRustOverlay = null;
	private final Rect mUsableRect = new Rect();
	private String mCurrentLayoutPath = null;
	public ActionRow mActionRow = null;
	public String mLayoutFileName;

	private boolean useRustRuntime() {
		return !mModifiable && LibreControls.isAvailable();
	}

	private void ensureRustOverlay() {
		if (mRustOverlay != null) return;
		mRustOverlay = new RustControlsOverlayView(getContext(), this);
		LayoutParams lp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT);
		View drawerPull = findViewById(R.id.drawer_button);
		int insertIdx = drawerPull != null ? indexOfChild(drawerPull) : -1;
		if (insertIdx >= 0) {
			addView(mRustOverlay, insertIdx, lp);
		} else {
			addView(mRustOverlay, lp);
		}
	}

	private void populateEditorViews(CustomControls controlLayout) {
		if (controlLayout == null) return;
		if (controlLayout.mJoystickDataList != null) {
			for (ControlJoystickData joystick : controlLayout.mJoystickDataList) {
				addJoystickView(joystick);
			}
		}
		if (controlLayout.mControlDataList != null) {
			for (ControlData button : controlLayout.mControlDataList) {
				addControlView(button);
			}
		}
		if (controlLayout.mDrawerDataList != null) {
			for (ControlDrawerData drawerData : controlLayout.mDrawerDataList) {
				ControlDrawer drawer = addDrawerView(drawerData);
				if (mModifiable) drawer.areButtonsVisible = true;
			}
		}
	}

	public void releaseActiveControls() {
		if (mRustOverlay != null) {
			mRustOverlay.releaseAll();
		}
	}

	public ControlLayout(Context ctx) {
		super(ctx);
	}

	public ControlLayout(Context ctx, AttributeSet attrs) {
		super(ctx, attrs);
	}


	public String getCurrentLayoutPath() {
		return mCurrentLayoutPath;
	}

	public void loadLayout(String jsonPath) throws IOException, JsonSyntaxException {
		Rect usable = new Rect();
		ControlCoordinateSpace.computeUsableRect(this, usable);
		Point size = new Point(usable.width() > 0 ? usable.width() : getWidth(), usable.height() > 0 ? usable.height() : getHeight());
        try {
            CustomControls layout = LayoutConverter.loadAndConvertIfNecessary(size, jsonPath);
            loadLayout(layout);
            mCurrentLayoutPath = new File(jsonPath).getAbsolutePath();
            updateLoadedFileName(mCurrentLayoutPath);
        }catch (IOException | JsonSyntaxException e) {
            // Load an empty layout on exception to avoid breakage when adding buttons in the editor
            CustomControls customControls = new CustomControls();
            customControls.mLayoutBitmaps = LayoutBitmaps.createEmpty();
            loadLayout(customControls);
            mCurrentLayoutPath = null;
            throw e;
        }
	}

	public void loadLayout(CustomControls controlLayout) {
		this.mButtonsOpacity = (float) LauncherPreferences.PREF_BUTTON_TRANSPARENCY / 100;
		boolean sanitizedModified = false;
		if(controlLayout != null) {
			sanitizedModified = LayoutSanitizer.sanitizeLayout(controlLayout);
			ControlCoordinateSpace.normalizeLayoutScale(controlLayout, LauncherPreferences.PREF_BUTTONSIZE);
		}
		if(mActionRow == null){
			mActionRow = new ActionRow(getContext());
			addView(mActionRow);
		}

		removeAllButtons();
		if (mRustOverlay != null) {
			mRustOverlay.releaseAll();
		}
		if(mLayout != null) {
			mLayout = null;
		}

		mapTable.clear();

		// Cleanup buttons only when input layout is null
		if (controlLayout == null) {
			if (mRustOverlay != null) {
				mRustOverlay.bindLayout(null, mButtonsOpacity);
				mRustOverlay.setVisibility(GONE);
			}
			mButtons = null;
			return;
		}

		mLayout = controlLayout;

		if (useRustRuntime()) {
			ensureRustOverlay();
			mRustOverlay.setVisibility(VISIBLE);
			mRustOverlay.bindLayout(mLayout, mButtonsOpacity);
			mRustOverlay.setControlsVisible(mControlVisible);
		} else {
			if (mRustOverlay != null) {
				mRustOverlay.bindLayout(null, mButtonsOpacity);
				mRustOverlay.setVisibility(GONE);
			}
			populateEditorViews(mLayout);
		}

		setModified(sanitizedModified);
		mButtons = null;
		getButtonChildren(); // Force refresh
	} // loadLayout

	//CONTROL BUTTON
	public void addNewControlButton(ControlData controlButton) {
		ControlCoordinateSpace.scaleNewControlData(controlButton, mLayout != null ? mLayout.scaledAt : LauncherPreferences.PREF_BUTTONSIZE);
		addControlButton(controlButton);
	}

	public void addControlButton(ControlData controlButton) {
		mLayout.mControlDataList.add(controlButton);
		addControlView(controlButton);
	}

	private void addControlView(ControlData controlButton) {
		final ControlButton view = new ControlButton(this, controlButton);

		if (!mModifiable) {
			view.setAlpha(view.getProperties().opacity * mButtonsOpacity);
			view.setFocusable(false);
			view.setFocusableInTouchMode(false);
		}
		addView(view);

		setModified(true);
	}

	// CONTROL DRAWER
	public void addNewDrawer(ControlDrawerData drawerData) {
		float targetScale = mLayout != null ? mLayout.scaledAt : LauncherPreferences.PREF_BUTTONSIZE;
		ControlCoordinateSpace.scaleNewControlData(drawerData.properties, targetScale);
		if (drawerData.buttonProperties != null) {
			for (ControlData sub : drawerData.buttonProperties) {
				ControlCoordinateSpace.scaleNewControlData(sub, targetScale);
			}
		}
		addDrawer(drawerData);
	}

	public void addDrawer(ControlDrawerData drawerData){
		mLayout.mDrawerDataList.add(drawerData);
		addDrawerView();
	}

	private void addDrawerView(){
		addDrawerView(null);
	}

	private ControlDrawer addDrawerView(ControlDrawerData drawerData){

		final ControlDrawer view = new ControlDrawer(this,drawerData == null ? mLayout.mDrawerDataList.get(mLayout.mDrawerDataList.size()-1) : drawerData);

		if (!mModifiable) {
			view.setAlpha(view.getProperties().opacity * mButtonsOpacity);
			view.setFocusable(false);
			view.setFocusableInTouchMode(false);
		}
		addView(view);
		//CONTROL SUB BUTTON
		for (ControlData subButton : view.getDrawerData().buttonProperties) {
			addSubView(view, subButton);
		}

		setModified(true);
		return view;
	}

	//CONTROL SUB-BUTTON
	public void addSubButton(ControlDrawer drawer, ControlData controlButton){
		//Yep there isn't much here
		drawer.getDrawerData().buttonProperties.add(controlButton);
		addSubView(drawer, drawer.getDrawerData().buttonProperties.get(drawer.getDrawerData().buttonProperties.size()-1 ));
	}

	private void addSubView(ControlDrawer drawer, ControlData controlButton){
		final ControlSubButton view = new ControlSubButton(this, controlButton, drawer);

		if (!mModifiable) {
			view.setAlpha(view.getProperties().opacity * mButtonsOpacity);
			view.setFocusable(false);
			view.setFocusableInTouchMode(false);
		}else{
			view.setVisible(true);
		}

		addView(view);
		drawer.addButton(view);


		setModified(true);
	}

	// JOYSTICK BUTTON
	public void addNewJoystickButton(ControlJoystickData data) {
		ControlCoordinateSpace.scaleNewControlData(data, mLayout != null ? mLayout.scaledAt : LauncherPreferences.PREF_BUTTONSIZE);
		addJoystickButton(data);
	}

	public void addJoystickButton(ControlJoystickData data){
		mLayout.mJoystickDataList.add(data);
		addJoystickView(data);
	}

	private void addJoystickView(ControlJoystickData data){
		ControlJoystick view = new ControlJoystick(this, data);

		if (!mModifiable) {
			view.setAlpha(view.getProperties().opacity * mButtonsOpacity);
			view.setFocusable(false);
			view.setFocusableInTouchMode(false);
		}
		addView(view);

	}


	private void removeAllButtons() {
		for (int i = getChildCount() - 1; i >= 0; --i) {
			View child = getChildAt(i);
			if (child instanceof ControlInterface) {
				removeViewAt(i);
			}
		}
		mButtons = null;
	}

	public void saveLayout(String path) throws Exception {
		File target = new File(path);
		String canonicalPath = target.getAbsolutePath();
		mLayout.save(canonicalPath);
		mCurrentLayoutPath = canonicalPath;
		updateLoadedFileName(canonicalPath);
		setModified(false);
	}

	public void toggleControlVisible(){
		mControlVisible = !mControlVisible;
		setControlVisible(mControlVisible);
	}

	public float getLayoutScale(){
		return mLayout.scaledAt;
	}

	public CustomControls getLayout(){
		return mLayout;
	}

	public void setControlVisible(boolean isVisible) {
		if (mModifiable) return; // Not using on custom controls activity

		mControlVisible = isVisible;
		if (useRustRuntime()) {
			if (mRustOverlay != null) {
				mRustOverlay.setControlsVisible(isVisible);
			}
			return;
		}
		for(ControlInterface button : getButtonChildren()){
            // Avoid going through the JNI each time.
            button.setVisible(((button.getProperties().displayInGame && Platform.isGrabbing()) || (button.getProperties().displayInMenu && !Platform.isGrabbing())) && isVisible);
		}
	}

	public void setModifiable(boolean isModifiable) {
		boolean changed = (mModifiable != isModifiable);
		if(!isModifiable && mModifiable){
			removeEditWindow();
		}
		mModifiable = isModifiable;
		if (changed && mLayout != null) {
			boolean prevModified = mIsModified;
			removeAllButtons();
			if (useRustRuntime()) {
				ensureRustOverlay();
				mRustOverlay.setVisibility(VISIBLE);
				mRustOverlay.bindLayout(mLayout, mButtonsOpacity);
				mRustOverlay.setControlsVisible(mControlVisible);
			} else {
				if (mRustOverlay != null) {
					mRustOverlay.releaseAll();
					mRustOverlay.bindLayout(null, mButtonsOpacity);
					mRustOverlay.setVisibility(GONE);
				}
				populateEditorViews(mLayout);
			}
			mButtons = null;
			setModified(prevModified);
		}
		updateButtonOpacity();
	}

	public boolean getModifiable(){
		return mModifiable;
	}

	public void setModified(boolean isModified) {
		mIsModified = isModified;
	}

	public List<ControlInterface> getButtonChildren(){
		if(mModifiable || mButtons == null){
			mButtons = new ArrayList<>();
			for(int i=0; i<getChildCount(); ++i){
				View v = getChildAt(i);
				if(v instanceof ControlInterface)
					mButtons.add(((ControlInterface) v));
			}
		}

		return mButtons;
	}

	public void refreshControlButtonPositions(){
		if (useRustRuntime() && mRustOverlay != null) {
			mRustOverlay.recomputeLayout(getWidth(), getHeight());
			return;
		}
		requestLayout();
	}

    @Override
    public void onViewRemoved(View child) {
        super.onViewRemoved(child);
        if(child instanceof ControlInterface && mControlDialog != null){
			mControlDialog.disappearColor();
            mControlDialog.disappear(false);
        }
        if(child instanceof ControlInterface){
            if(mActionRow != null) mActionRow.hide();
            if(mHandleView != null) mHandleView.hide();
        }
    }

    /**
	 * Load the layout if needed, and pass down the burden of filling values
	 * to the button at hand.
	 */
	public void editControlButton(ControlInterface button){
		if(mControlDialog == null){
			// When the panel is null, it needs to inflate first.
			// So inflate it, then process it on the next frame
			mControlDialog = new EditControlSideDialog(getContext(), this);
			post(() -> editControlButton(button));
			return;
		}

		mControlDialog.internalChanges = true;
		mControlDialog.setCurrentlyEditedButton(button);

		mControlDialog.appear(button.getControlView().getX() + button.getControlView().getWidth()/2f < getWidth()/2f);
		button.loadEditValues(mControlDialog);

		mControlDialog.internalChanges = false;

		mControlDialog.disappearColor();

		if(mHandleView == null){
			mHandleView = new ControlHandleView(getContext());
			addView(mHandleView);
		}
		mHandleView.setControlButton(button);

		//mHandleView.show();
	}

	/** Swap the panel if the button position requires it */
	public void adaptPanelPosition(){
		if(mControlDialog != null) mControlDialog.adaptPanelPosition();
	}


	final HashMap<View, ControlInterface> mapTable = new HashMap<>();

	private static boolean eventInViewBounds(MotionEvent event, View view) {
		float x = event.getX();
		float y = event.getY();
		return x > view.getLeft() && x < view.getRight() && y > view.getTop() && y < view.getBottom();
	}

	//While this is called onTouch, this should only be called from a ControlButton.
	public void onTouch(View v, MotionEvent ev) {
		int action = ev.getActionMasked();
		ControlInterface lastControlButton = mapTable.get(v);

		// Map location to screen coordinates
		ev.offsetLocation(v.getX(), v.getY());


		//Check if the action is cancelling, reset the lastControl button associated to the view
		if (action == MotionEvent.ACTION_UP
				|| action == MotionEvent.ACTION_CANCEL
				|| action == MotionEvent.ACTION_POINTER_UP) {
			if (lastControlButton != null) lastControlButton.handleReleased();
			mapTable.put(v, null);
			return;
		}

		if (action != MotionEvent.ACTION_MOVE && action != MotionEvent.ACTION_DOWN) return;

		//Optimization pass to avoid looking at all children again
		if (lastControlButton != null) {
			if (eventInViewBounds(ev, lastControlButton.getControlView())) {
				return;
			}
		}

		//Release last keys
		if (lastControlButton != null) lastControlButton.handleReleased();
		mapTable.remove(v);

		// Update the state of all swipeable buttons
		for (ControlInterface button : getButtonChildren()) {
			if (!button.getProperties().isSwipeable) continue;
			if (eventInViewBounds(ev, button.getControlView())) {
				//Press the new key
				if (!button.equals(lastControlButton)) {
					button.handlePressed();
					mapTable.put(v, button);
					return;
				}

			}
		}
	}

    @RequiresApi(30)
    private boolean isKeyboardShown() {
        WindowInsets windowInsets = getRootWindowInsets();
        Insets imeInsets = windowInsets.getInsets(WindowInsets.Type.ime());
        return imeInsets.bottom != 0 || imeInsets.left != 0 || imeInsets.top != 0 || imeInsets.right != 0;
    }

	@SuppressLint("ClickableViewAccessibility")
	@Override
	public boolean onTouchEvent(MotionEvent event) {
		if (mModifiable && event.getActionMasked() != MotionEvent.ACTION_UP || mControlDialog == null)
			return true;
		InputMethodManager imm = (InputMethodManager) getContext().getSystemService(INPUT_METHOD_SERVICE);

        boolean isKeyboardHidden;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            boolean keyboardShown = isKeyboardShown();
            isKeyboardHidden = !keyboardShown;
            if(keyboardShown) imm.hideSoftInputFromWindow(getWindowToken(), 0);
        }else {
            // When the input window cannot be hidden (meaning it's already hidden), it returns false
            // Docs don't seem to suggest that this is the case anymore. But it is on a10 and i
            // don't want to mess with the way insets are done on a10
            isKeyboardHidden = !imm.hideSoftInputFromWindow(getWindowToken(), 0);
        }
        if(isKeyboardHidden){
			if(mControlDialog.disappearLayer()){
				if(mActionRow != null) mActionRow.hide();
				if(mHandleView != null) mHandleView.hide();
			}
		}
		return true;
	}

	public void removeEditWindow() {
		InputMethodManager imm = (InputMethodManager) getContext().getSystemService(INPUT_METHOD_SERVICE);

		// When the input window cannot be hidden, it returns false
		imm.hideSoftInputFromWindow(getWindowToken(), 0);
		if(mControlDialog != null) {
			mControlDialog.disappearColor();
			mControlDialog.disappear(true);
		}

		if(mActionRow != null) mActionRow.hide();
		if(mHandleView != null) mHandleView.hide();
	}

	public void save(String path){
		try {
			mLayout.save(path);
		} catch (IOException e) {Log.e("ControlLayout", "Failed to save the layout at:" + path);}
	}


	public boolean hasMenuButton() {
		if (mLayout != null) {
			if (mLayout.mControlDataList != null) {
				for (ControlData data : mLayout.mControlDataList) {
					if (data != null && data.containsKeycode(ControlData.SPECIALBTN_MENU)) return true;
				}
			}
			if (mLayout.mDrawerDataList != null) {
				for (ControlDrawerData drawer : mLayout.mDrawerDataList) {
					if (drawer == null) continue;
					if (drawer.properties != null && drawer.properties.containsKeycode(ControlData.SPECIALBTN_MENU)) return true;
					if (drawer.buttonProperties != null) {
						for (ControlData sub : drawer.buttonProperties) {
							if (sub != null && sub.containsKeycode(ControlData.SPECIALBTN_MENU)) return true;
						}
					}
				}
			}
			return false;
		}
		for(ControlInterface controlInterface : getButtonChildren()){
			for (int keycode : controlInterface.getProperties().keycodes) {
				if (keycode == ControlData.SPECIALBTN_MENU) return true;
			}
		}
		return false;
	}

	public void setMenuListener(ControlButtonMenuListener menuListener) {
		this.mMenuListener = menuListener;
	}

	public void notifyAppMenu() {
		if(mMenuListener != null) mMenuListener.onClickedMenu();
	}

	/** Cached getter for perf purposes */
	public GameView getGameSurface(){
		if(mGameSurface == null){
			mGameSurface = findViewById(R.id.main_game_render_view);
		}
		return mGameSurface;
	}

	public void askToExit(EditorExitable editorExitable) {
		if(mIsModified) {
			openSaveDialog(editorExitable);
		}else{
			openExitDialog(editorExitable);
		}
	}

	public void updateLoadedFileName(String path) {
		String name = new File(path).getName();
		if (name.endsWith(".json")) {
			name = name.substring(0, name.length() - 5);
		}
		mLayoutFileName = name;
	}

	public String saveToDirectory(String name) throws Exception{
		String cleanName = name == null ? "" : name.trim();
		while (cleanName.startsWith("./") || cleanName.startsWith("/")) {
			cleanName = cleanName.startsWith("./") ? cleanName.substring(2) : cleanName.substring(1);
		}
		if (cleanName.endsWith(".json")) {
			cleanName = cleanName.substring(0, cleanName.length() - 5);
		}
		File outFile = new File(Tools.CTRLMAP_PATH, cleanName + ".json");
		String jsonPath = outFile.getAbsolutePath();
		saveLayout(jsonPath);
		return jsonPath;
	}

	class OnClickExitListener implements View.OnClickListener {
		private final AlertDialog mDialog;
		private final EditText mEditText;
		private final EditorExitable mListener;

		public OnClickExitListener(AlertDialog mDialog, EditText mEditText, EditorExitable mListener) {
			this.mDialog = mDialog;
			this.mEditText = mEditText;
			this.mListener = mListener;
		}

		@Override
		public void onClick(View v) {
			Context context = v.getContext();
			if (mEditText.getText().toString().isEmpty()) {
				mEditText.setError(context.getString(R.string.global_error_field_empty));
				return;
			}
			try {
				String jsonPath = saveToDirectory(mEditText.getText().toString());
				Toast.makeText(context, context.getString(R.string.global_save) + ": " + jsonPath, Toast.LENGTH_SHORT).show();
				mDialog.dismiss();
				if(mListener != null) mListener.exitEditor();
			} catch (Throwable th) {
				Tools.showError(context, th, mListener != null);
			}
		}
	}

	public void openSaveDialog(EditorExitable editorExitable) {
		final Context context = getContext();
		final EditText edit = new EditText(context);
		edit.setSingleLine();
		edit.setText(mLayoutFileName);
		edit.setBackgroundResource(R.drawable.bg_input_field);
		edit.setTextColor(org.libre.launcher.utils.ThemeColors.get(context, com.google.android.material.R.attr.colorOnSurface));
		edit.setHintTextColor(org.libre.launcher.utils.ThemeColors.get(context, com.google.android.material.R.attr.colorOnSurfaceVariant));

		FrameLayout container = new FrameLayout(context);
		int px = (int) (20 * context.getResources().getDisplayMetrics().density);
		container.setPadding(px, px / 2, px, 0);
		container.addView(edit);

		AlertDialog.Builder builder = new MaterialAlertDialogBuilder(context, R.style.ThemeOverlay_Copper_MaterialAlertDialog);
		builder.setTitle(R.string.global_save);
		builder.setView(container);
		builder.setPositiveButton(android.R.string.ok, null);
		builder.setNegativeButton(android.R.string.cancel, null);
		if(editorExitable != null) builder.setNeutralButton(R.string.global_save_and_exit, null);
		final AlertDialog dialog = builder.create();
		dialog.setOnShowListener(dialogInterface -> {
			dialog.getButton(AlertDialog.BUTTON_POSITIVE)
					.setOnClickListener(new OnClickExitListener(dialog, edit, null));
			if(editorExitable != null) dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
					.setOnClickListener(new OnClickExitListener(dialog, edit, editorExitable));
		});
		dialog.show();
	}

	public void openLoadDialog() {
		AlertDialog.Builder builder = new MaterialAlertDialogBuilder(getContext(), R.style.ThemeOverlay_Copper_MaterialAlertDialog);
		builder.setTitle(R.string.global_load);
		builder.setPositiveButton(android.R.string.cancel, null);

		final AlertDialog dialog = builder.create();
		FileListView flv = new FileListView(dialog, "json");
		if(Build.VERSION.SDK_INT < 29)flv.listFileAt(new File(Tools.CTRLMAP_PATH));
		else flv.lockPathAt(new File(Tools.CTRLMAP_PATH));
		flv.setFileSelectedListener(new FileSelectedListener(){

			@Override
			public void onFileSelected(File file, String path) {
				try {
					loadLayout(path);
				}catch (IOException e) {
					Tools.showError(getContext(), e);
				}
				dialog.dismiss();
			}
		});
		dialog.setView(flv);
		dialog.show();
	}

	public void openSetDefaultDialog() {
		AlertDialog.Builder builder = new MaterialAlertDialogBuilder(getContext(), R.style.ThemeOverlay_Copper_MaterialAlertDialog);
		builder.setTitle(R.string.customctrl_selectdefault);
		builder.setPositiveButton(android.R.string.cancel, null);

		final AlertDialog dialog = builder.create();
		FileListView flv = new FileListView(dialog, "json");
		flv.lockPathAt(new File(Tools.CTRLMAP_PATH));
		flv.setFileSelectedListener(new FileSelectedListener(){

			@Override
			public void onFileSelected(File file, String path) {
				try {
					LauncherPreferences.DEFAULT_PREF.edit().putString("defaultCtrl", path).apply();
					LauncherPreferences.PREF_DEFAULTCTRL_PATH = path;loadLayout(path);
				}catch (IOException|JsonSyntaxException e) {
					Tools.showError(getContext(), e);
				}
				dialog.dismiss();
			}
		});
		dialog.setView(flv);
		dialog.show();
	}

	public void openExitDialog(EditorExitable exitListener) {
		AlertDialog.Builder builder = new MaterialAlertDialogBuilder(getContext(), R.style.ThemeOverlay_Copper_MaterialAlertDialog);
		builder.setTitle(R.string.customctrl_editor_exit_title);
		builder.setMessage(R.string.customctrl_editor_exit_msg);
		builder.setPositiveButton(R.string.global_yes, (d,w)->exitListener.exitEditor());
		builder.setNegativeButton(R.string.global_no, (d,w)->{});
		builder.show();
	}

	// Copied from https://android.googlesource.com/platform/frameworks/base/+/master/core/java/android/widget/FrameLayout.java
	// (and edited to avoid laying out control buttons)
	@SuppressWarnings("RtlHardcoded") // Handled explicitly via getAbsoluteGravity()
	private void layoutNonButtonChildren(int left, int top, int right, int bottom) {
		final int count = getChildCount();
		final int parentLeft = getPaddingLeft();
		final int parentRight = right - left - getPaddingRight();
		final int parentTop = getPaddingTop();
		final int parentBottom = bottom - top - getPaddingBottom();
		final int layoutDirection = getLayoutDirection();
		for (int i = 0; i < count; i++) {
			final View child = getChildAt(i);
			if(child instanceof ControlInterface || child.getVisibility() == GONE) continue;
			final LayoutParams lp = (LayoutParams) child.getLayoutParams();
			final int width = child.getMeasuredWidth();
			final int height = child.getMeasuredHeight();
			int childLeft, childTop;
			int gravity = lp.gravity;
			if (gravity == -1) {
				gravity = Gravity.START | Gravity.TOP;
			}
			final int absoluteGravity = Gravity.getAbsoluteGravity(gravity, layoutDirection);
			switch (absoluteGravity & Gravity.HORIZONTAL_GRAVITY_MASK) {
				case Gravity.CENTER_HORIZONTAL:
					childLeft = parentLeft + (parentRight - parentLeft - width) / 2 +
							lp.leftMargin - lp.rightMargin;
					break;
				case Gravity.RIGHT:
					childLeft = parentRight - width - lp.rightMargin;
					break;
				case Gravity.LEFT:
				default:
					childLeft = parentLeft + lp.leftMargin;
			}
			switch (gravity & Gravity.VERTICAL_GRAVITY_MASK) {
				case Gravity.TOP:
				default:
					childTop = parentTop + lp.topMargin;
					break;
				case Gravity.CENTER_VERTICAL:
					childTop = parentTop + (parentBottom - parentTop - height) / 2 +
							lp.topMargin - lp.bottomMargin;
					break;
				case Gravity.BOTTOM:
					childTop = parentBottom - height - lp.bottomMargin;
					break;
			}
			child.layout(childLeft, childTop, childLeft + width, childTop + height);
		}
	}

	@Override
	public WindowInsets onApplyWindowInsets(WindowInsets insets) {
		WindowInsets result = super.onApplyWindowInsets(insets);
		refreshControlButtonPositions();
		return result;
	}

	@Override
	protected void onSizeChanged(int w, int h, int oldw, int oldh) {
		super.onSizeChanged(w, h, oldw, oldh);
		if (w != oldw || h != oldh) {
			refreshControlButtonPositions();
		}
	}

	@Override
	protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
		layoutNonButtonChildren(left, top, right, bottom);
		if (useRustRuntime()) {
			return;
		}
		ControlCoordinateSpace.computeUsableRect(this, mUsableRect);
		int uw = mUsableRect.width();
		int uh = mUsableRect.height();
		float marginPx = ControlCoordinateSpace.getMarginPx();
		List<ControlInterface> children = getButtonChildren();

		// Pass 1: top-level controls and FREE drawer sub-buttons in the shared usable rect
		for (ControlInterface controlInterface : children) {
			if (controlInterface instanceof ControlSubButton) {
				ControlSubButton sub = (ControlSubButton) controlInterface;
				if (sub.parentDrawer != null && sub.parentDrawer.drawerData.orientation != ControlDrawerData.Orientation.FREE) {
					continue;
				}
			}
			ControlData properties = controlInterface.getProperties();
			View interfaceView = controlInterface.getControlView();

			if (!changed && !interfaceView.isLayoutRequested()) {
				continue;
			}

			int width = Math.round(properties.getWidth());
			int height = Math.round(properties.getHeight());

			interfaceView.measure(
					MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
					MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY)
			);

			int l = mUsableRect.left + Math.round(properties.insertDynamicPos(properties.dynamicX, uw, uh));
			int t = mUsableRect.top + Math.round(properties.insertDynamicPos(properties.dynamicY, uw, uh));

			interfaceView.layout(l, t, l + width, t + height);
		}

		// Pass 2: non-FREE drawer sub-buttons aligned relative to their parent drawer
		HashMap<ControlDrawer, Integer> subCounts = new HashMap<>();
		for (ControlInterface controlInterface : children) {
			if (!(controlInterface instanceof ControlSubButton)) continue;
			ControlSubButton sub = (ControlSubButton) controlInterface;
			ControlDrawer parent = sub.parentDrawer;
			if (parent == null || parent.drawerData.orientation == ControlDrawerData.Orientation.FREE) {
				continue;
			}
			if (!changed && !sub.isLayoutRequested() && !parent.isLayoutRequested()) {
				continue;
			}
			int ord = (subCounts.containsKey(parent) ? subCounts.get(parent) : 0) + 1;
			subCounts.put(parent, ord);

			int pw = parent.getMeasuredWidth() > 0 ? parent.getMeasuredWidth() : Math.round(parent.getProperties().getWidth());
			int ph = parent.getMeasuredHeight() > 0 ? parent.getMeasuredHeight() : Math.round(parent.getProperties().getHeight());
			sub.measure(
					MeasureSpec.makeMeasureSpec(pw, MeasureSpec.EXACTLY),
					MeasureSpec.makeMeasureSpec(ph, MeasureSpec.EXACTLY)
			);

			float stepX = (pw + marginPx) * ord;
			float stepY = (ph + marginPx) * ord;
			float px = parent.getLeft();
			float py = parent.getTop();
			int sl, st;
			switch (parent.drawerData.orientation) {
				case RIGHT: sl = Math.round(px + stepX); st = Math.round(py); break;
				case LEFT:  sl = Math.round(px - stepX); st = Math.round(py); break;
				case UP:    sl = Math.round(px);         st = Math.round(py - stepY); break;
				case DOWN:  sl = Math.round(px);         st = Math.round(py + stepY); break;
				default:    sl = Math.round(px);         st = Math.round(py); break;
			}
			sub.layout(sl, st, sl + pw, st + ph);
		}
	}

	public boolean areControlVisible(){
		return mControlVisible;
	}

	public LayoutBitmaps getBitmaps() {
		return mLayout.mLayoutBitmaps;
	}

	public void updateButtonOpacity() {
		mButtonsOpacity = Math.clamp((float) LauncherPreferences.PREF_BUTTON_TRANSPARENCY / 100, 0, 1);
		if (useRustRuntime()) {
			if (mRustOverlay != null) {
				mRustOverlay.setGlobalOpacity(mButtonsOpacity);
			}
			return;
		}
		for(ControlInterface button : getButtonChildren()) {
			// In edit mode, all controls have to be shown
			if(mModifiable) button.setVisible(true);
			button.getControlView().setAlpha(mModifiable ? button.getProperties().opacity : mButtonsOpacity * button.getProperties().opacity);
		}
	}
}
