package org.libre.launcher.prefs.screens;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import android.text.format.Formatter;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.preference.Preference;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;

import org.libre.launcher.LibreApplication;
import org.libre.launcher.R;
import org.libre.launcher.Tools;
import org.libre.launcher.game.renderer.GameRenderer;
import org.libre.launcher.game.renderer.RenderSpec;
import org.libre.launcher.game.renderer.RendererCache;
import org.libre.launcher.game.renderer.addon.GpuAddonManager;
import org.libre.launcher.game.renderer.extra.GLESProvider;
import org.libre.launcher.prefs.LauncherPreferences;
import org.libre.launcher.utils.GpuUtils;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Settings screen for installing, updating, importing, and removing downloadable
 * Mesa (Zink/Freedreno/Turnip) and ANGLE GPU add-ons.
 */
public class LauncherPreferenceGpuAddonsFragment extends LauncherPreferenceFragment {
    private final AtomicBoolean mOperationRunning = new AtomicBoolean(false);
    private final AtomicBoolean mCancelRequested = new AtomicBoolean(false);

    private GpuAddonManager.Manifest mManifest;
    private String mPendingImportAddonId;

    private AlertDialog mProgressDialog;
    private TextView mProgressStatus;
    private LinearProgressIndicator mProgressBar;
    private TextView mProgressDetail;

    private final ActivityResultLauncher<String[]> mImportZipLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
                String addonId = mPendingImportAddonId;
                mPendingImportAddonId = null;
                if (uri != null && addonId != null) {
                    startLocalImport(uri, addonId);
                }
            });

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        addPreferencesFromResource(R.xml.pref_gpu_addons);

        requirePreference("gpu_addons_mesa_install").setOnPreferenceClickListener(p -> {
            startManifestInstall(GpuAddonManager.MESA_ID);
            return true;
        });
        requirePreference("gpu_addons_mesa_import").setOnPreferenceClickListener(p -> {
            launchLocalImport(GpuAddonManager.MESA_ID);
            return true;
        });
        requirePreference("gpu_addons_mesa_remove").setOnPreferenceClickListener(p -> {
            confirmUninstall(GpuAddonManager.MESA_ID);
            return true;
        });

        requirePreference("gpu_addons_angle_install").setOnPreferenceClickListener(p -> {
            startManifestInstall(GpuAddonManager.ANGLE_ID);
            return true;
        });
        requirePreference("gpu_addons_angle_import").setOnPreferenceClickListener(p -> {
            launchLocalImport(GpuAddonManager.ANGLE_ID);
            return true;
        });
        requirePreference("gpu_addons_angle_remove").setOnPreferenceClickListener(p -> {
            confirmUninstall(GpuAddonManager.ANGLE_ID);
            return true;
        });

        requirePreference("gpu_addons_check_updates").setOnPreferenceClickListener(p -> {
            refreshManifestAsync(true);
            return true;
        });

        refreshUiState();
    }

    @Override
    public void onResume() {
        super.onResume();
        refreshUiState();
    }

    @Override
    public void onDestroyView() {
        mCancelRequested.set(true);
        dismissProgressDialog();
        super.onDestroyView();
    }

    private void launchLocalImport(String addonId) {
        if (mOperationRunning.get()) return;
        mPendingImportAddonId = addonId;
        mImportZipLauncher.launch(new String[] { "application/zip", "application/x-zip-compressed", "application/octet-stream" });
    }

    private void refreshUiState() {
        Context ctx = getContext();
        if (ctx == null || !isAdded()) return;

        Preference deviceInfoPref = requirePreference("gpu_addons_device_info");
        try {
            GpuUtils.GLInfo gl = GpuUtils.getGlInfo();
            boolean vulkan = GpuUtils.checkVulkanSupport(ctx.getPackageManager());
            String summary = gl.renderer + " · " + gl.vendor
                    + " · OpenGL ES " + gl.glesMajorVersion
                    + (vulkan ? " · Vulkan" : " · No Vulkan");
            deviceInfoPref.setSummary(summary);
        } catch (Throwable t) {
            deviceInfoPref.setSummary(R.string.gpu_addons_device_info_loading);
        }

        updateAddonSection(
                ctx,
                GpuAddonManager.MESA_ID,
                "gpu_addons_mesa_status",
                "gpu_addons_mesa_install",
                "gpu_addons_mesa_remove",
                R.string.gpu_addons_mesa_install_title,
                R.string.gpu_addons_mesa_update_title
        );

        updateAddonSection(
                ctx,
                GpuAddonManager.ANGLE_ID,
                "gpu_addons_angle_status",
                "gpu_addons_angle_install",
                "gpu_addons_angle_remove",
                R.string.gpu_addons_angle_install_title,
                R.string.gpu_addons_angle_update_title
        );
    }

    private void updateAddonSection(
            Context ctx,
            String addonId,
            String statusKey,
            String installKey,
            String removeKey,
            int installTitleRes,
            int updateTitleRes
    ) {
        boolean bundled = GpuAddonManager.MESA_ID.equals(addonId)
                ? GpuAddonManager.isBundledMesa(ctx)
                : GpuAddonManager.isBundledAngle(ctx);
        boolean addonInstalled = GpuAddonManager.isAddonInstalled(ctx, addonId);
        String installedVersion = addonInstalled ? GpuAddonManager.getInstalledVersion(ctx, addonId) : null;
        long installedBytes = addonInstalled ? GpuAddonManager.getInstalledSizeBytes(ctx, addonId) : 0L;
        GpuAddonManager.AddonInfo remote = mManifest != null ? mManifest.getAddon(addonId) : null;

        Preference statusPref = requirePreference(statusKey);
        Preference installPref = requirePreference(installKey);
        Preference removePref = requirePreference(removeKey);

        if (bundled) {
            statusPref.setSummary(R.string.gpu_addons_status_bundled);
            installPref.setTitle(installTitleRes);
            installPref.setSummary(R.string.gpu_addons_install_summary_bundled);
            installPref.setEnabled(false);
            removePref.setEnabled(false);
            removePref.setVisible(false);
            return;
        }

        if (addonInstalled) {
            String sizeText = Formatter.formatShortFileSize(ctx, installedBytes);
            String verText = installedVersion != null ? installedVersion : "unknown";
            if (GpuAddonManager.MESA_ID.equals(addonId) && GpuAddonManager.resolveTurnipDir(ctx) != null) {
                statusPref.setSummary(getString(R.string.gpu_addons_status_installed_with_turnip, verText, sizeText));
            } else {
                statusPref.setSummary(getString(R.string.gpu_addons_status_installed, verText, sizeText));
            }
            removePref.setEnabled(true);
            removePref.setVisible(true);
        } else {
            statusPref.setSummary(R.string.gpu_addons_status_not_installed);
            removePref.setEnabled(false);
            removePref.setVisible(false);
        }

        installPref.setEnabled(true);
        if (remote != null) {
            String remoteSize = remote.size > 0
                    ? Formatter.formatShortFileSize(ctx, remote.size)
                    : "?";
            boolean updateAvailable = addonInstalled
                    && remote.version != null
                    && !remote.version.isEmpty()
                    && !remote.version.equals(installedVersion);
            if (updateAvailable) {
                installPref.setTitle(updateTitleRes);
                installPref.setSummary(getString(R.string.gpu_addons_install_summary_update, remote.version, remoteSize));
            } else if (addonInstalled) {
                installPref.setTitle(updateTitleRes);
                installPref.setSummary(getString(R.string.gpu_addons_install_summary_uptodate, remote.version));
            } else {
                installPref.setTitle(installTitleRes);
                installPref.setSummary(getString(R.string.gpu_addons_install_summary_available, remote.version, remoteSize));
            }
        } else {
            installPref.setTitle(addonInstalled ? updateTitleRes : installTitleRes);
            installPref.setSummary(R.string.gpu_addons_install_summary_fetch);
        }
    }

    private void refreshManifestAsync(boolean showToast) {
        if (!mOperationRunning.compareAndSet(false, true)) return;
        final Context appCtx = getContext() != null ? getContext().getApplicationContext() : Tools.APP_CONTEXT;
        LibreApplication.sExecutorService.execute(() -> {
            try {
                GpuAddonManager.Manifest manifest = GpuAddonManager.fetchManifest();
                Tools.runOnUiThread(() -> {
                    mOperationRunning.set(false);
                    if (!isAdded()) return;
                    mManifest = manifest;
                    refreshUiState();
                    if (showToast && appCtx != null) {
                        Toast.makeText(appCtx, R.string.gpu_addons_manifest_up_to_date, Toast.LENGTH_SHORT).show();
                    }
                });
            } catch (Exception e) {
                Tools.runOnUiThread(() -> {
                    mOperationRunning.set(false);
                    if (!isAdded()) return;
                    String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                    if (showToast && getContext() != null) {
                        Toast.makeText(getContext(), getString(R.string.gpu_addons_manifest_error, msg), Toast.LENGTH_LONG).show();
                    }
                });
            }
        });
    }

    private void startManifestInstall(String addonId) {
        if (!mOperationRunning.compareAndSet(false, true)) return;
        final Context appCtx = getContext() != null ? getContext().getApplicationContext() : null;
        if (appCtx == null) {
            mOperationRunning.set(false);
            return;
        }
        mCancelRequested.set(false);
        showProgressDialog(true);
        updateProgressUi("fetching", 0L, 0L);

        LibreApplication.sExecutorService.execute(() -> {
            try {
                GpuAddonManager.Manifest manifest = mManifest;
                if (manifest == null || manifest.getAddon(addonId) == null) {
                    manifest = GpuAddonManager.fetchManifest();
                }
                final GpuAddonManager.Manifest finalManifest = manifest;
                GpuAddonManager.AddonInfo info = manifest.getAddon(addonId);
                if (info == null) {
                    throw new java.io.IOException("Add-on not found in manifest: " + addonId);
                }
                GpuAddonManager.installFromManifest(
                        appCtx,
                        info,
                        (stage, done, total) -> Tools.runOnUiThread(() -> updateProgressUi(stage, done, total)),
                        mCancelRequested
                );
                Tools.runOnUiThread(() -> {
                    mOperationRunning.set(false);
                    mManifest = finalManifest;
                    onAddonInstalled(appCtx, addonId);
                });
            } catch (GpuAddonManager.CancelledException ce) {
                Tools.runOnUiThread(() -> {
                    mOperationRunning.set(false);
                    dismissProgressDialog();
                    if (!isAdded()) return;
                    Toast.makeText(appCtx, R.string.gpu_addons_cancelled, Toast.LENGTH_SHORT).show();
                });
            } catch (Exception e) {
                Tools.runOnUiThread(() -> {
                    mOperationRunning.set(false);
                    dismissProgressDialog();
                    if (!isAdded()) return;
                    showRetryDialog(
                            e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName(),
                            () -> startManifestInstall(addonId)
                    );
                });
            }
        });
    }

    private void startLocalImport(Uri uri, String addonId) {
        if (!mOperationRunning.compareAndSet(false, true)) return;
        final Context appCtx = getContext() != null ? getContext().getApplicationContext() : null;
        if (appCtx == null) {
            mOperationRunning.set(false);
            return;
        }
        mCancelRequested.set(false);
        showProgressDialog(false);
        updateProgressUi("copying", 0L, 0L);

        LibreApplication.sExecutorService.execute(() -> {
            try {
                GpuAddonManager.installFromLocalZip(
                        appCtx,
                        uri,
                        addonId,
                        (stage, done, total) -> Tools.runOnUiThread(() -> updateProgressUi(stage, done, total))
                );
                Tools.runOnUiThread(() -> {
                    mOperationRunning.set(false);
                    onAddonInstalled(appCtx, addonId);
                });
            } catch (Exception e) {
                Tools.runOnUiThread(() -> {
                    mOperationRunning.set(false);
                    dismissProgressDialog();
                    if (!isAdded()) return;
                    showRetryDialog(
                            e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName(),
                            () -> launchLocalImport(addonId)
                    );
                });
            }
        });
    }

    private void confirmUninstall(String addonId) {
        if (mOperationRunning.get()) return;
        Context ctx = getContext();
        if (ctx == null) return;
        String label = getString(GpuAddonManager.MESA_ID.equals(addonId)
                ? R.string.gpu_addons_mesa_name
                : R.string.gpu_addons_angle_name);

        new MaterialAlertDialogBuilder(ctx)
                .setTitle(getString(R.string.gpu_addons_remove_confirm_title, label))
                .setMessage(getString(R.string.gpu_addons_remove_confirm_message, label))
                .setPositiveButton(R.string.gpu_addons_remove_action, (d, w) -> runUninstall(addonId))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void runUninstall(String addonId) {
        if (!mOperationRunning.compareAndSet(false, true)) return;
        final Context appCtx = getContext() != null ? getContext().getApplicationContext() : null;
        if (appCtx == null) {
            mOperationRunning.set(false);
            return;
        }
        LibreApplication.sExecutorService.execute(() -> {
            boolean removed = GpuAddonManager.uninstall(appCtx, addonId);
            Tools.runOnUiThread(() -> {
                mOperationRunning.set(false);
                onAddonRemoved(appCtx, addonId, removed);
            });
        });
    }

    private void onAddonInstalled(Context appCtx, String addonId) {
        RendererCache.releaseRendererCache();
        if (GpuAddonManager.MESA_ID.equals(addonId)) {
            if (LauncherPreferences.DEFAULT_PREF != null
                    && !LauncherPreferences.DEFAULT_PREF.contains("zinkPreferSystemDriver")) {
                LauncherPreferences.PREF_ZINK_PREFER_SYSTEM_DRIVER = !LauncherPreferences.hasVulkanDrivers();
            }
        }
        dismissProgressDialog();
        if (!isAdded()) return;
        refreshUiState();
        String label = getString(GpuAddonManager.MESA_ID.equals(addonId)
                ? R.string.gpu_addons_mesa_name
                : R.string.gpu_addons_angle_name);
        Toast.makeText(appCtx, getString(R.string.gpu_addons_install_success, label), Toast.LENGTH_SHORT).show();
    }

    private void onAddonRemoved(Context appCtx, String addonId, boolean removed) {
        RendererCache.releaseRendererCache();
        if (removed && GpuAddonManager.MESA_ID.equals(addonId)) {
            revalidateSelectedRenderer(appCtx);
        } else if (removed && GpuAddonManager.ANGLE_ID.equals(addonId)) {
            if (LauncherPreferences.PREF_USE_ANGLE
                    && !new GLESProvider.ExternalAngleProvider(appCtx).supported()) {
                LauncherPreferences.PREF_USE_ANGLE = false;
                if (LauncherPreferences.DEFAULT_PREF != null) {
                    LauncherPreferences.DEFAULT_PREF.edit().putBoolean("use_angle", false).apply();
                }
            }
        }
        if (!isAdded()) return;
        refreshUiState();
        String label = getString(GpuAddonManager.MESA_ID.equals(addonId)
                ? R.string.gpu_addons_mesa_name
                : R.string.gpu_addons_angle_name);
        Toast.makeText(
                appCtx,
                removed ? getString(R.string.gpu_addons_remove_success, label)
                        : getString(R.string.gpu_addons_remove_failed, label),
                Toast.LENGTH_SHORT
        ).show();
    }

    private void revalidateSelectedRenderer(Context appCtx) {
        String current = LauncherPreferences.PREF_RENDERER;
        RenderSpec spec = GameRenderer.getKnownRenderer(current);
        if (spec != null && spec.compatibleDevice(appCtx)) {
            return;
        }
        String fallback = org.libre.launcher.GpuRendererPicker.pickBestDefault(
                null, GpuUtils.checkVulkanSupport(appCtx.getPackageManager()));
        RenderSpec fallbackSpec = GameRenderer.getKnownRenderer(fallback);
        if (fallbackSpec == null || !fallbackSpec.compatibleDevice(appCtx)) {
            RendererCache cache = RendererCache.getCompatibleRenderers(appCtx);
            if (!cache.rendererIds.isEmpty()) {
                fallback = cache.rendererIds.get(0);
            }
        }
        if (fallback != null && !fallback.equals(current)) {
            LauncherPreferences.PREF_RENDERER = fallback;
            if (LauncherPreferences.DEFAULT_PREF != null) {
                LauncherPreferences.DEFAULT_PREF.edit().putString("renderer", fallback).apply();
            }
        }
    }

    private void showProgressDialog(boolean cancellable) {
        dismissProgressDialog();
        Context ctx = getContext();
        if (ctx == null || !isAdded()) return;
        View view = LayoutInflater.from(ctx).inflate(R.layout.dialog_gpu_addon_progress, null);
        mProgressStatus = view.findViewById(R.id.gpu_addon_progress_status);
        mProgressBar = view.findViewById(R.id.gpu_addon_progress_bar);
        mProgressDetail = view.findViewById(R.id.gpu_addon_progress_detail);

        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(ctx)
                .setTitle(R.string.gpu_addons_progress_title)
                .setView(view)
                .setCancelable(false);
        if (cancellable) {
            builder.setNegativeButton(R.string.gpu_addons_progress_cancel, (d, w) -> mCancelRequested.set(true));
        }
        mProgressDialog = builder.show();
    }

    private void updateProgressUi(String stage, long done, long total) {
        if (!isAdded() || mProgressDialog == null || !mProgressDialog.isShowing()) return;
        Context ctx = getContext();
        if (ctx == null) return;

        int statusRes;
        switch (stage == null ? "" : stage) {
            case "fetching":
                statusRes = R.string.gpu_addons_progress_fetching;
                break;
            case "downloading":
                statusRes = R.string.gpu_addons_progress_downloading;
                break;
            case "verifying":
                statusRes = R.string.gpu_addons_progress_verifying;
                break;
            case "extracting":
                statusRes = R.string.gpu_addons_progress_extracting;
                break;
            case "installing":
                statusRes = R.string.gpu_addons_progress_installing;
                break;
            default:
                statusRes = R.string.gpu_addons_progress_preparing;
                break;
        }
        if (mProgressStatus != null) {
            mProgressStatus.setText(statusRes);
        }
        if (mProgressBar != null) {
            if ("downloading".equals(stage) && total > 0L) {
                int pct = (int) Math.min(100L, Math.max(0L, (done * 100L) / total));
                mProgressBar.setIndeterminate(false);
                mProgressBar.setProgress(pct);
            } else {
                mProgressBar.setIndeterminate(true);
            }
        }
        if (mProgressDetail != null) {
            if ("downloading".equals(stage) && total > 0L) {
                mProgressDetail.setText(getString(
                        R.string.gpu_addons_progress_detail_bytes,
                        Formatter.formatShortFileSize(ctx, done),
                        Formatter.formatShortFileSize(ctx, total)
                ));
            } else if ("downloading".equals(stage) && done > 0L) {
                mProgressDetail.setText(Formatter.formatShortFileSize(ctx, done));
            } else {
                mProgressDetail.setText("");
            }
        }
    }

    private void showRetryDialog(String message, Runnable retryAction) {
        Context ctx = getContext();
        if (ctx == null || !isAdded()) return;
        new MaterialAlertDialogBuilder(ctx)
                .setTitle(R.string.gpu_addons_error_title)
                .setMessage(message)
                .setPositiveButton(R.string.gpu_addons_retry, (d, w) -> retryAction.run())
                .setNegativeButton(R.string.gpu_addons_close, null)
                .show();
    }

    private void dismissProgressDialog() {
        if (mProgressDialog != null) {
            try {
                if (mProgressDialog.isShowing()) {
                    mProgressDialog.dismiss();
                }
            } catch (IllegalArgumentException ignored) {}
            mProgressDialog = null;
        }
        mProgressStatus = null;
        mProgressBar = null;
        mProgressDetail = null;
    }
}
