package org.libre.launcher.fragments;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.os.Bundle;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.DrawableRes;
import androidx.annotation.StringRes;
import androidx.fragment.app.Fragment;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.libre.launcher.R;
import org.libre.launcher.Tools;
import org.libre.launcher.extra.ExtraConstants;
import org.libre.launcher.extra.ExtraCore;
import org.libre.launcher.game.renderer.RendererCache;
import org.libre.launcher.instances.Instance;
import org.libre.launcher.instances.InstanceShortcut;
import org.libre.launcher.instances.Instances;
import org.libre.launcher.modding.modpacks.ExportMrpackDialog;
import org.libre.launcher.multirt.MultiRTUtils;
import org.libre.launcher.multirt.RTSpinnerAdapter;
import org.libre.launcher.multirt.Runtime;
import org.libre.launcher.instances.InstanceIconProvider;
import org.libre.launcher.instances.RoundedIconDrawable;
import org.libre.launcher.utils.profiles.VersionSelectorDialog;
import org.libre.launcher.utils.CropperUtils;
import org.libre.launcher.vulkan.DriverManager;
import org.libre.launcher.vulkan.driver.BuiltinDriver;
import org.libre.launcher.vulkan.driver.Driver;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class InstanceEditorFragment extends Fragment implements CropperUtils.CropperReceiver {
    public static final String TAG = "InstanceEditorFragment";

    private Instance mInstance;
    private String mSelectedControlLayout;
    private Button mSaveButton, mDeleteButton, mControlSelectButton, mVersionSelectButton, mExportButton, mShortcutButton;
    private static final int[][] RES_PRESETS = {
            {0, 0},
            {1280, 960},
            {1440, 900},
            {1280, 720},
            {960, 540},
            {854, 480}
    };
    private static final int RES_PRESET_CUSTOM_INDEX = RES_PRESETS.length;

    private Spinner mDefaultRuntime, mDefaultRenderer, mDefaultDriver, mResolutionPreset;
    private LinearLayout mResolutionCustomRow;
    private EditText mResolutionWidth, mResolutionHeight;
    private boolean mSuppressResSelection = false;
    private List<Driver> mDriversList;
    private EditText mDefaultName, mDefaultJvmArgument;
    private TextView mDefaultVersion, mDefaultControl;
    private ImageView mInstanceIcon;
    private CheckBox mSharedDataCheckbox;
    private int mRecommendedIconSize;
    /** Name of the static icon picked in the icon dialog, applied on save. Null when none was picked */
    private String mPendingStaticIcon;
    private final ActivityResultLauncher<?> mCropperLauncher = CropperUtils.registerCropper(this, this);

    private List<String> mRenderNames;

    public InstanceEditorFragment(){
        super(R.layout.fragment_instance_editor);
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        // Paths, which can be changed
        String value = (String) ExtraCore.consumeValue(ExtraConstants.FILE_SELECTOR);
        if(value != null){
            mSelectedControlLayout = value;
        }
        return super.onCreateView(inflater, container, savedInstanceState);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        bindViews(view);

        RendererCache list = RendererCache.getCompatibleRenderers(view.getContext());
        mRenderNames = list.rendererIds;
        List<String> renderList = new ArrayList<>(list.rendererDisplayNames.length + 1);
        renderList.addAll(Arrays.asList(list.rendererDisplayNames));
        renderList.add(view.getContext().getString(R.string.global_default));
        mDefaultRenderer.setAdapter(new ArrayAdapter<>(view.getContext(), R.layout.item_simple_list_1, renderList));

        // Set up behaviors
        mSaveButton.setOnClickListener(v -> {
            if (mInstance == null) return;
            InstanceIconProvider.dropIcon(mInstance);
            save();
            Tools.backToMainMenu(requireActivity());
        });

        mExportButton.setOnClickListener(v -> {
            if(mInstance != null) ExportMrpackDialog.show(requireActivity(), mInstance);
        });

        mShortcutButton.setOnClickListener(v -> {
            if (mInstance != null) InstanceShortcut.create(requireContext(), mInstance);
        });

        mDeleteButton.setOnClickListener(v -> {
            if (mInstance == null) return;
            DeleteConfirmDialogFragment dialogFragment = new DeleteConfirmDialogFragment();
            dialogFragment.show(getChildFragmentManager(), "delete_dialog_confirm");
        });

        View.OnClickListener controlSelectListener = getControlSelectListener();
        mControlSelectButton.setOnClickListener(controlSelectListener);
        mDefaultControl.setOnClickListener(controlSelectListener);

        // Setup the expendable list behavior
        View.OnClickListener versionSelectListener = getVersionSelectListener();
        mVersionSelectButton.setOnClickListener(versionSelectListener);
        mDefaultVersion.setOnClickListener(versionSelectListener);

        // Set up the icon change click listener
        mInstanceIcon.setOnClickListener(v -> {
            // Fill recommended size on click to ge the most up to date data
            mRecommendedIconSize = Math.max(v.getWidth(), v.getHeight());
            showIconDialog(v.getContext());
        });

        mSharedDataCheckbox.setOnCheckedChangeListener((v,checked) ->{
            if (mInstance != null) mInstance.sharedData = checked;
            int text = R.string.instance_shared_data_off;
            if(checked) text = R.string.instance_shared_data_on;
            mSharedDataCheckbox.setText(text);
        });

        Instance selectedInstance = Instances.loadSelectedInstance();
        Context context = view.getContext();
        if(selectedInstance == null) {
            Toast.makeText(context, R.string.no_instance, Toast.LENGTH_LONG).show();
            getParentFragmentManager().popBackStack();
        }else {
            loadValues(selectedInstance, context);
        }
    }

    /** One choice of the icon dialog, a null name stands for the gallery */
    private static final class IconOption {
        @Nullable final String name;
        @StringRes final int label;
        @DrawableRes final int icon;

        IconOption(@Nullable String name, @StringRes int label, @DrawableRes int icon) {
            this.name = name;
            this.label = label;
            this.icon = icon;
        }
    }

    private void showIconDialog(@NonNull Context context) {
        List<IconOption> options = new ArrayList<>();
        options.add(new IconOption(null, R.string.instance_icon_gallery, R.drawable.ic_nav_gallery));
        options.add(staticIconOption("fabric", R.string.search_filter_fabric));
        options.add(staticIconOption("forge", R.string.search_filter_forge));
        options.add(staticIconOption("quilt", R.string.search_filter_quilt));
        options.add(staticIconOption("neoforge", R.string.search_filter_neoforge));
        options.add(staticIconOption(InstanceIconProvider.FALLBACK_ICON_NAME, R.string.global_default));

        ArrayAdapter<IconOption> adapter = new ArrayAdapter<IconOption>(context, 0, options) {
            @NonNull
            @Override
            public View getView(int position, @Nullable View convertView, @NonNull ViewGroup parent) {
                View row = convertView != null ? convertView : LayoutInflater.from(getContext())
                        .inflate(R.layout.item_instance_icon_option, parent, false);
                IconOption option = getItem(position);
                ((ImageView) row.findViewById(R.id.instance_icon_option_image)).setImageResource(option.icon);
                ((TextView) row.findViewById(R.id.instance_icon_option_label)).setText(option.label);
                return row;
            }
        };

        new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.instance_icon_dialog_title)
                .setAdapter(adapter, (dialog, which) -> {
                    IconOption option = options.get(which);
                    if(option.name == null) CropperUtils.startCropper(mCropperLauncher);
                    else pickStaticIcon(option.name);
                })
                .show();
    }

    private IconOption staticIconOption(String name, @StringRes int label) {
        return new IconOption(name, label, InstanceIconProvider.getStaticIconResource(name));
    }

    private void pickStaticIcon(@NonNull String name) {
        mPendingStaticIcon = name;
        mInstanceIcon.setImageDrawable(InstanceIconProvider.fetchStaticIconByName(getResources(), name));
    }

    private View.OnClickListener getControlSelectListener() {
        return v -> {
            Bundle bundle = new Bundle(3);
            bundle.putBoolean(FileSelectorFragment.BUNDLE_SELECT_FOLDER, false);
            bundle.putString(FileSelectorFragment.BUNDLE_ROOT_PATH, Tools.CTRLMAP_PATH);

            Tools.swapFragment(requireActivity(),
                    FileSelectorFragment.class, FileSelectorFragment.TAG, bundle);
        };
    }

    private View.OnClickListener getVersionSelectListener() {
        return v -> VersionSelectorDialog.open(v.getContext(), false, (id, snapshot)-> mDefaultVersion.setText(id));
    }

    private static String nullToEmpty(String in) {
        if(in == null) return "";
        return in;
    }

    private void loadValues(@NonNull Instance instance, @NonNull Context context){
        mInstance = instance;
        mInstanceIcon.setImageDrawable(
                InstanceIconProvider.fetchIcon(getResources(), instance)
        );

        // Runtime spinner
        List<Runtime> runtimes = MultiRTUtils.getRuntimes();
        int jvmIndex = -1;
        if(instance.selectedRuntime != null) {
            jvmIndex = runtimes.indexOf(new Runtime(instance.selectedRuntime));
        }
        mDefaultRuntime.setAdapter(new RTSpinnerAdapter(context, runtimes));
        if(jvmIndex == -1) jvmIndex = runtimes.size() - 1;
        mDefaultRuntime.setSelection(jvmIndex);

        // Renderer spinner
        int rendererIndex = instance.renderer != null ? mRenderNames.indexOf(instance.renderer) : -1;
        if(rendererIndex == -1) {
            rendererIndex = mDefaultRenderer.getAdapter().getCount() - 1;
        }
        mDefaultRenderer.setSelection(rendererIndex);

        if (mDefaultDriver != null) {
            mDriversList = DriverManager.getDrivers();
            List<String> driverNames = new ArrayList<>(mDriversList.size() + 1);
            driverNames.add(context.getString(R.string.global_default));
            for (Driver d : mDriversList) {
                driverNames.add(d.getName());
            }
            mDefaultDriver.setAdapter(new ArrayAdapter<>(context, R.layout.item_simple_list_1, driverNames));

            int driverIndex = 0;
            if (instance.driver != null && mDriversList != null) {
                for (int i = 0; i < mDriversList.size(); i++) {
                    Driver d = mDriversList.get(i);
                    if (("builtin".equals(instance.driver) && d instanceof BuiltinDriver)
                            || instance.driver.equals(d.getHash())) {
                        driverIndex = i + 1;
                        break;
                    }
                }
            }
            mDefaultDriver.setSelection(driverIndex);
        }

        if (mResolutionPreset != null) {
            List<String> resLabels = new ArrayList<>(RES_PRESETS.length + 1);
            resLabels.add(context.getString(R.string.pedit_resolution_preset_default));
            resLabels.add("1280×960 (Stretch 4:3)");
            resLabels.add("1440×900 (16:10)");
            resLabels.add("1280×720 (720p)");
            resLabels.add("960×540 (16:9)");
            resLabels.add("854×480 (480p)");
            resLabels.add(context.getString(R.string.pedit_resolution_custom));
            mSuppressResSelection = true;
            mResolutionPreset.setAdapter(new ArrayAdapter<>(context, R.layout.item_simple_list_1, resLabels));
            int resIdx = 0;
            if (instance.customResolutionWidth > 0 && instance.customResolutionHeight > 0) {
                resIdx = RES_PRESET_CUSTOM_INDEX;
                for (int i = 1; i < RES_PRESETS.length; i++) {
                    if (RES_PRESETS[i][0] == instance.customResolutionWidth
                            && RES_PRESETS[i][1] == instance.customResolutionHeight) {
                        resIdx = i;
                        break;
                    }
                }
                if (mResolutionWidth != null) mResolutionWidth.setText(String.valueOf(instance.customResolutionWidth));
                if (mResolutionHeight != null) mResolutionHeight.setText(String.valueOf(instance.customResolutionHeight));
            }
            mResolutionPreset.setSelection(resIdx);
            if (mResolutionCustomRow != null) {
                mResolutionCustomRow.setVisibility(resIdx == RES_PRESET_CUSTOM_INDEX ? View.VISIBLE : View.GONE);
            }
            mSuppressResSelection = false;
            mResolutionPreset.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                @Override
                public void onItemSelected(AdapterView<?> parent, View selected, int pos, long id) {
                    if (mSuppressResSelection) return;
                    if (pos == 0) {
                        if (mResolutionCustomRow != null) mResolutionCustomRow.setVisibility(View.GONE);
                    } else if (pos > 0 && pos < RES_PRESET_CUSTOM_INDEX) {
                        if (mResolutionWidth != null) mResolutionWidth.setText(String.valueOf(RES_PRESETS[pos][0]));
                        if (mResolutionHeight != null) mResolutionHeight.setText(String.valueOf(RES_PRESETS[pos][1]));
                        if (mResolutionCustomRow != null) mResolutionCustomRow.setVisibility(View.GONE);
                    } else {
                        if (mResolutionCustomRow != null) mResolutionCustomRow.setVisibility(View.VISIBLE);
                    }
                }

                @Override
                public void onNothingSelected(AdapterView<?> parent) {}
            });
        }

        mDefaultVersion.setText(instance.versionId);
        mDefaultJvmArgument.setText(nullToEmpty(instance.jvmArgs));
        mDefaultName.setText(nullToEmpty(instance.name));
        mDefaultControl.setText(mSelectedControlLayout == null ? nullToEmpty(instance.controlLayout) : mSelectedControlLayout);
        mSharedDataCheckbox.setChecked(instance.sharedData);
    }

    private void bindViews(@NonNull View view){
        mDefaultControl = view.findViewById(R.id.vprof_editor_ctrl_spinner);
        mDefaultRuntime = view.findViewById(R.id.vprof_editor_spinner_runtime);
        mDefaultRenderer = view.findViewById(R.id.vprof_editor_instance_renderer);
        mDefaultDriver = view.findViewById(R.id.vprof_editor_instance_driver);
        mResolutionPreset = view.findViewById(R.id.vprof_editor_instance_resolution_preset);
        mResolutionCustomRow = view.findViewById(R.id.vprof_editor_resolution_custom_row);
        mResolutionWidth = view.findViewById(R.id.vprof_editor_resolution_width);
        mResolutionHeight = view.findViewById(R.id.vprof_editor_resolution_height);
        mDefaultVersion = view.findViewById(R.id.vprof_editor_version_spinner);

        mDefaultName = view.findViewById(R.id.vprof_editor_instance_name);
        mDefaultJvmArgument = view.findViewById(R.id.vprof_editor_jre_args);

        mSaveButton = view.findViewById(R.id.vprof_editor_save_button);
        mDeleteButton = view.findViewById(R.id.vprof_editor_delete_button);
        mExportButton = view.findViewById(R.id.vprof_editor_export_button);
        mShortcutButton = view.findViewById(R.id.vprof_editor_shortcut_button);
        mControlSelectButton = view.findViewById(R.id.vprof_editor_ctrl_button);
        mVersionSelectButton = view.findViewById(R.id.vprof_editor_version_button);
        mInstanceIcon = view.findViewById(R.id.vprof_editor_instance_icon);
        mSharedDataCheckbox = view.findViewById(R.id.vprof_editor_data_checkbox_container);
    }

    private static int parseClampedInt(String raw, int min, int max) {
        if (raw == null) return 0;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return 0;
        try {
            int v = Integer.parseInt(trimmed);
            if (v <= 0) return 0;
            return Math.max(min, Math.min(max, v));
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private void save(){
        //First, check for potential issues in the inputs
        mInstance.versionId = mDefaultVersion.getText().toString();
        mInstance.controlLayout = mDefaultControl.getText().toString();
        mInstance.jvmArgs = mDefaultJvmArgument.getText().toString();

        String newName = mDefaultName.getText().toString();
        if(mInstance.controlLayout.isEmpty()) mInstance.controlLayout = null;
        if(mInstance.jvmArgs.isEmpty()) mInstance.jvmArgs = null;

        Runtime selectedRuntime = (Runtime) mDefaultRuntime.getSelectedItem();
        mInstance.selectedRuntime = (selectedRuntime == null || selectedRuntime.name == null
                || selectedRuntime.name.equals("<Default>") || selectedRuntime.versionString == null)
                ? null : selectedRuntime.name;

        int rendererPos = mDefaultRenderer.getSelectedItemPosition();
        if(rendererPos < 0 || rendererPos >= mRenderNames.size()) mInstance.renderer = null;
        else mInstance.renderer = mRenderNames.get(rendererPos);

        if(mDefaultDriver != null) {
            int pos = mDefaultDriver.getSelectedItemPosition();
            if(pos <= 0 || mDriversList == null || pos > mDriversList.size()) {
                mInstance.driver = null;
            } else {
                Driver d = mDriversList.get(pos - 1);
                mInstance.driver = (d instanceof BuiltinDriver) ? "builtin" : d.getHash();
            }
        }

        if (mResolutionPreset != null) {
            int pos = mResolutionPreset.getSelectedItemPosition();
            if (pos <= 0) {
                mInstance.customResolutionWidth = 0;
                mInstance.customResolutionHeight = 0;
            } else if (pos < RES_PRESET_CUSTOM_INDEX) {
                mInstance.customResolutionWidth = RES_PRESETS[pos][0];
                mInstance.customResolutionHeight = RES_PRESETS[pos][1];
            } else {
                int w = parseClampedInt(mResolutionWidth != null ? mResolutionWidth.getText().toString() : "", 320, 4096);
                int h = parseClampedInt(mResolutionHeight != null ? mResolutionHeight.getText().toString() : "", 240, 4096);
                if (w > 0 && h > 0) {
                    mInstance.customResolutionWidth = w;
                    mInstance.customResolutionHeight = h;
                } else {
                    mInstance.customResolutionWidth = 0;
                    mInstance.customResolutionHeight = 0;
                }
            }
        }

        try {
            if(mPendingStaticIcon != null) mInstance.useStaticIcon(mPendingStaticIcon);
            if(!newName.isEmpty() && !newName.equals(mInstance.name))
                Instances.renameInstanceDirectory(mInstance, newName);
            mInstance.name = newName;
            mInstance.write();
        }catch (Exception e) {
            Tools.showErrorRemote(e);
        }
    }

    @Override
    public float getAspectRatio() {
        return 1f;
    }

    @Override
    public int getTargetMaxSide() {
        return mRecommendedIconSize;
    }

    @Override
    public void onCropped(Bitmap contentBitmap) {
        if (mInstance == null) return;
        // The new file icon wins over any static icon picked before
        mPendingStaticIcon = null;
        mInstanceIcon.setImageDrawable(new RoundedIconDrawable(new BitmapDrawable(getResources(), contentBitmap)));
        Log.i("bitmap", "w="+contentBitmap.getWidth() +" h="+contentBitmap.getHeight());
        try {
            mInstance.encodeNewIcon(contentBitmap);
        }catch (IOException e) {
            Tools.showErrorRemote(e);
        }
    }

    @Override
    public void onFailed(Exception exception) {
        Tools.showErrorRemote(exception);
    }
}
