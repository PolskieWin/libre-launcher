package org.libre.launcher.prefs.screens;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;

import androidx.activity.result.ActivityResultLauncher;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.SwitchPreferenceCompat;

import org.libre.launcher.BuildConfig;
import org.libre.launcher.R;
import org.libre.launcher.Tools;

import org.libre.launcher.contracts.OpenDocumentWithExtension;
import org.libre.launcher.game.renderer.RendererCache;
import org.libre.launcher.game.renderer.def.Renderers;
import org.libre.launcher.game.renderer.extra.GLESProvider;
import org.libre.launcher.prefs.CustomSeekBarPreference;
import org.libre.launcher.prefs.LauncherPreferences;
import org.libre.launcher.utils.GpuUtils;
import org.libre.launcher.utils.plugins.PluginManager;
import org.libre.launcher.vulkan.DriverInstaller;
import org.libre.launcher.vulkan.DriverManager;
import org.libre.launcher.vulkan.driver.BuiltinDriver;
import org.libre.launcher.vulkan.driver.Driver;
import org.libre.launcher.vulkan.ui.DriverConfigDialog;

/**
 * Fragment for any settings video related
 */
public class LauncherPreferenceVideoFragment extends LauncherPreferenceFragment {

    private DriverConfigDialog mDialogScreen;
    private final ActivityResultLauncher<Object> mInstallDriver =
            registerForActivityResult(new OpenDocumentWithExtension("zip"), data -> {
                if(data != null) DriverInstaller.installDriverFromUri(getContext(), data, this::openDriverDialog);
            });
    private final ActivityResultLauncher<Object> mImportRenderer =
            registerForActivityResult(new OpenDocumentWithExtension(new String[]{"apk", "zip"}), uri -> {
                if (uri == null || getContext() == null) return;
                String filename = Tools.getFileName(getContext(), uri);
                if (filename != null && filename.toLowerCase().endsWith(".apk")) {
                    android.content.Intent installIntent = new android.content.Intent(android.content.Intent.ACTION_VIEW);
                    installIntent.setDataAndType(uri, "application/vnd.android.package-archive");
                    installIntent.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION | android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                    try {
                        startActivity(installIntent);
                    } catch (Exception e) {
                        Tools.showError(getContext(), e);
                    }
                } else {
                    DriverInstaller.installDriverFromUri(getContext(), uri, () -> {
                        RendererCache.releaseRendererCache();
                        updateRendererList();
                        updateDriversPref();
                    });
                }
            });
    @Override
    public void onCreatePreferences(Bundle b, String str) {
        addPreferencesFromResource(R.xml.pref_video);
        int resolution = (int) (LauncherPreferences.PREF_SCALE_FACTOR * 100);

        CustomSeekBarPreference resolutionSeekbar = requirePreference("resolutionRatio",
                CustomSeekBarPreference.class);
        resolutionSeekbar.setSuffix(" %");

        // #724 bug fix
        if (resolution < 50) {
            resolutionSeekbar.setValue(100);
        } else {
            resolutionSeekbar.setValue(resolution);
        }

        // Sustained performance is only available since Nougat
        SwitchPreferenceCompat sustainedPerfSwitch = requirePreference("sustainedPerformance",
                SwitchPreferenceCompat.class);
        sustainedPerfSwitch.setVisible(Build.VERSION.SDK_INT >= Build.VERSION_CODES.N);
        sustainedPerfSwitch.setChecked(LauncherPreferences.PREF_SUSTAINED_PERFORMANCE);

        requirePreference("alternate_surface", SwitchPreferenceCompat.class).setChecked(LauncherPreferences.PREF_USE_ALTERNATE_SURFACE);
        requirePreference("force_vsync", SwitchPreferenceCompat.class).setChecked(LauncherPreferences.PREF_FORCE_VSYNC);
        requirePreference("force_120hz", SwitchPreferenceCompat.class).setChecked(LauncherPreferences.PREF_FORCE_120HZ);
        requirePreference("perf_overlay", SwitchPreferenceCompat.class).setChecked(LauncherPreferences.PREF_PERF_OVERLAY);

        // Show the external/add-on ANGLE switch only if ANGLE libraries are actually present
        updateAngleVisibility();
        SwitchPreferenceCompat angleSwitch = requirePreference("use_angle", SwitchPreferenceCompat.class);
        angleSwitch.setChecked(LauncherPreferences.PREF_USE_ANGLE);

        // System ANGLE is only shipped by the OS on Android 15+ (API 35)
        SwitchPreferenceCompat systemAngleSwitch = requirePreference("use_system_angle", SwitchPreferenceCompat.class);
        systemAngleSwitch.setVisible(Build.VERSION.SDK_INT >= 35 && new GLESProvider.SystemAngleProvider().supported());
        systemAngleSwitch.setChecked(LauncherPreferences.PREF_USE_SYSTEM_ANGLE);
        // The two ANGLE sources are mutually exclusive
        angleSwitch.setOnPreferenceChangeListener((preference, newValue) -> {
            if(Boolean.TRUE.equals(newValue)) systemAngleSwitch.setChecked(false);
            return true;
        });
        systemAngleSwitch.setOnPreferenceChangeListener((preference, newValue) -> {
            if(Boolean.TRUE.equals(newValue)) angleSwitch.setChecked(false);
            return true;
        });

        ListPreference rendererListPreference = requirePreference("renderer",
                ListPreference.class);
        updateRendererList();
        rendererListPreference.setOnPreferenceChangeListener((preference, newValue) -> {
            if (Renderers.MOBILEGLUES_RENDERER.equals(newValue)
                    && org.libre.launcher.GpuRendererPicker.isMaliDevice()) {
                LauncherPreferences.PREF_ZINK_PREFER_SYSTEM_DRIVER = true;
                SwitchPreferenceCompat vkSwitch = findPreference("zinkPreferSystemDriver");
                if (vkSwitch != null) vkSwitch.setChecked(true);
                updateDriversPref();
                final android.content.Context appCtx = getContext() != null ? getContext().getApplicationContext() : null;
                new Thread(() -> org.libre.launcher.GpuRendererPicker.applyMobileGluesMaliSafety(appCtx),
                        "LibreMaliMgSafety").start();
            }
            return true;
        });

        Preference importRendererPref = findPreference("import_renderer");
        if (importRendererPref != null) {
            importRendererPref.setOnPreferenceClickListener(pref -> {
                mImportRenderer.launch(null);
                return true;
            });
        }


        Preference drivers = requirePreference("manageDrivers");
        drivers.setOnPreferenceClickListener(pref -> {
            openDriverDialog();
            return true;
        });
        SwitchPreferenceCompat customVk = requirePreference("zinkPreferSystemDriver", SwitchPreferenceCompat.class);
        boolean gplay = BuildConfig.BUILD_TYPE.equals("gplay");
        boolean isAdreno = GpuUtils.getGlInfo().isAdreno();
        boolean hasSupport = DriverManager.isSupportedByDevice();
        customVk.setVisible(hasSupport);
        customVk.setChecked(LauncherPreferences.PREF_ZINK_PREFER_SYSTEM_DRIVER);
        customVk.setOnPreferenceChangeListener((p, newValue) -> {
            LauncherPreferences.PREF_ZINK_PREFER_SYSTEM_DRIVER = Boolean.TRUE.equals(newValue);
            updateDriversPref();
            return true;
        });

        computeVisibility();
    }

    @Override
    public void onResume() {
        super.onResume();
        if (getContext() != null) {
            PluginManager.refresh(getContext());
            RendererCache.releaseRendererCache();
            updateRendererList();
            updateAngleVisibility();
        }
        Activity activity = getActivity();
        if(activity != null) {
            requirePreference("ignoreNotch").setVisible(LauncherPreferences.hasNotch(activity));
        }
        computeVisibility();
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences p, String s) {
        super.onSharedPreferenceChanged(p, s);
        computeVisibility();
    }

    private void computeVisibility(){
        requirePreference("force_vsync", SwitchPreferenceCompat.class)
                .setVisible(LauncherPreferences.PREF_USE_ALTERNATE_SURFACE);
        updateDriversPref();

        boolean isMobileGluesRenderer = Renderers.MOBILEGLUES_RENDERER.equals(LauncherPreferences.PREF_RENDERER);
        requirePreference("renderer_settings").setVisible(isMobileGluesRenderer);

        boolean isLibreMobileRenderer = Renderers.LIBRE_MOBILE_RENDERER.equals(LauncherPreferences.PREF_RENDERER);
        Preference libreMobileSettings = findPreference("libremobile_settings");
        if (libreMobileSettings != null) {
            libreMobileSettings.setVisible(isLibreMobileRenderer);
            if (isLibreMobileRenderer) {
                libreMobileSettings.setSummary(buildLibreMobileSummary());
            }
        }

        Preference importRenderer = findPreference("import_renderer");
        if (importRenderer != null) {
            importRenderer.setVisible(!LauncherPreferences.isStrippedMode());
        }
    }

    private String buildLibreMobileSummary() {
        java.util.List<String> parts = new java.util.ArrayList<>();
        if (LauncherPreferences.PREF_LM_GL_VERSION != null
                && !"auto".equalsIgnoreCase(LauncherPreferences.PREF_LM_GL_VERSION)) {
            parts.add("OpenGL " + LauncherPreferences.PREF_LM_GL_VERSION);
        }
        if (LauncherPreferences.PREF_LM_DISABLE_MULTIDRAW) {
            parts.add("No Multidraw");
        }
        if (LauncherPreferences.PREF_LM_FSR1) {
            float sharpness = Math.max(0f, Math.min(1f, LauncherPreferences.PREF_LM_FSR1_SHARPNESS / 100f));
            parts.add(String.format(java.util.Locale.ROOT, "FSR 1 (%.2f)", sharpness));
        }
        if (!LauncherPreferences.PREF_LM_GLSL_PRECISION) {
            parts.add("GLSL Patch Off");
        }
        if (!LauncherPreferences.PREF_LM_SINGLE_FILE_CACHE) {
            parts.add("Cache Off");
        }
        if (parts.isEmpty()) {
            return getString(R.string.mcl_setting_summary_libremobile_default);
        }
        return android.text.TextUtils.join(" · ", parts);
    }

    private void updateRendererList() {
        ListPreference rendererListPreference = findPreference("renderer");
        if (rendererListPreference != null && getContext() != null) {
            RendererCache list = RendererCache.getCompatibleRenderers(getContext());
            rendererListPreference.setEntries(list.rendererDisplayNames);
            rendererListPreference.setEntryValues(list.rendererIds.toArray(new String[0]));
            if (list.rendererIds.isEmpty()) {
                rendererListPreference.setEnabled(false);
                rendererListPreference.setSummaryProvider(null);
                rendererListPreference.setSummary("No compatible renderer found — import a renderer plugin");
            } else {
                rendererListPreference.setEnabled(true);
                rendererListPreference.setSummaryProvider(ListPreference.SimpleSummaryProvider.getInstance());
                if (LauncherPreferences.PREF_RENDERER == null || !list.rendererIds.contains(LauncherPreferences.PREF_RENDERER)) {
                    String fallbackId = list.rendererIds.get(0);
                    LauncherPreferences.PREF_RENDERER = fallbackId;
                    if (LauncherPreferences.DEFAULT_PREF != null) {
                        LauncherPreferences.DEFAULT_PREF.edit().putString("renderer", fallbackId).apply();
                    }
                    rendererListPreference.setValue(fallbackId);
                } else {
                    rendererListPreference.setValue(LauncherPreferences.PREF_RENDERER);
                }
            }
        }
    }

    private void openDriverDialog(){
        if(mDialogScreen == null) {
            mDialogScreen = new DriverConfigDialog();
            mDialogScreen.prepare(getContext(), mInstallDriver);
            mDialogScreen.onDismiss(this::updateDriversPref);
        }
        mDialogScreen.show();
    }
    private void updateAngleVisibility() {
        android.content.Context ctx = getContext();
        SwitchPreferenceCompat angleSwitch = findPreference("use_angle");
        if (ctx != null && angleSwitch != null) {
            angleSwitch.setVisible(new GLESProvider.ExternalAngleProvider(ctx).supported());
        }
    }

    private void updateDriversPref(){

        Preference preference = requirePreference("manageDrivers");
        boolean hasSupport = DriverManager.isSupportedByDevice();
        if (!hasSupport) {
            preference.setVisible(false);
            return;
        }
        Driver driver = DriverManager.getPreferredDriver();
        if (LauncherPreferences.PREF_ZINK_PREFER_SYSTEM_DRIVER) {
            preference.setSummary(getString(R.string.preference_vulkan_driver_system_title) + " (Active)");
        } else if (driver instanceof BuiltinDriver) {
            preference.setSummary(BuiltinDriver.deviceHasDriver() ? R.string.driver_default_name : R.string.driver_config_pref_subtitle);
        } else {
            preference.setSummary(driver.getName());
        }
        preference.setVisible(true);
    }
}
