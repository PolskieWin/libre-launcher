package org.libre.launcher.modding.modpacks.api;

import android.widget.Toast;

import com.kdt.mcgui.ProgressLayout;

import org.libre.launcher.R;

import org.libre.launcher.Tools;
import org.libre.launcher.extra.ExtraConstants;
import org.libre.launcher.extra.ExtraCore;
import org.libre.launcher.instances.InstanceInstaller;
import org.libre.launcher.instances.Instances;
import org.libre.launcher.instances.Instance;
import org.libre.launcher.utils.lifecycle.ContextExecutor;
import org.libre.launcher.modding.modpacks.api.modloader.LoaderInstaller;
import org.libre.launcher.modding.modpacks.imagecache.ModIconCache;
import org.libre.launcher.modding.modpacks.models.ModDetail;
import org.libre.launcher.progresskeeper.DownloaderProgressWrapper;
import org.libre.launcher.utils.DownloadUtils;
import org.libre.launcher.utils.FileUtils;

import java.io.File;
import java.io.IOException;
import java.util.Locale;

public class ModpackInstaller {

    public static LoaderInstaller installModpack(String modpackName, String title, File modpackFile, String icon, InstallFunction installFunction) throws IOException {
        // Build a new minecraft instance, folder first
        LoaderInstaller loaderInstaller;
        String safeModpackName = FileUtils.escapeFileName(modpackName != null ? modpackName : "modpack");
        Instance instance = Instances.createInstance(i-> i.name = title, safeModpackName.substring(0, Math.min(16, safeModpackName.length())));
        try {
            // Install the modpack
            loaderInstaller = installFunction.installModpack(modpackFile, instance.getGameDirectory());

            if(loaderInstaller == null) throw new IOException("Unknown modpack mod loader information");

            if(loaderInstaller.requiresGuiInstallation()) {
                InstanceInstaller instanceInstaller = loaderInstaller.createInstaller();
                if(instanceInstaller == null) throw new IOException("Failed to prepare data for instance installation");
                instance.installer = instanceInstaller;
            } else {
                String versionId = loaderInstaller.installHeadlessly();
                if(versionId == null) throw new IOException("Unknown mod loader version");
                instance.versionId = versionId;
            }
            instance.write();
            ModIconCache.writeInstanceImage(instance, icon);

            Instances.setSelectedInstance(instance);
            ExtraCore.setValue(ExtraConstants.REFRESH_VERSION_SPINNER, true);
            if(loaderInstaller.requiresGuiInstallation()) {
                instance.installer.start();
            }
            else ContextExecutor.executeActivity(activity -> Toast.makeText(activity, R.string.modpack_install_toast_success, Toast.LENGTH_SHORT).show());
        } catch (Exception e) {
            Instances.removeInstance(instance);
            if (e instanceof IOException) throw (IOException) e;
            throw new IOException("Failed to install modpack: " + e.getMessage(), e);
        } finally {
            modpackFile.delete();
            ProgressLayout.clearProgress(ProgressLayout.INSTALL_MODPACK);
        }

        return loaderInstaller;
    }

    public static LoaderInstaller downloadModpack(ModDetail modDetail, int selectedVersion, InstallFunction installFunction) throws IOException {
        String versionUrl = modDetail.versionUrls[selectedVersion];
        String versionHash = modDetail.versionHashes[selectedVersion];
        String modpackName = FileUtils.escapeFileName(modDetail.title.toLowerCase(Locale.ROOT) + " " + modDetail.versionNames[selectedVersion]);
        String name = modDetail.title;
        String icon = modDetail.getIconCacheTag();

        if (versionHash != null) {
            modpackName += "_" + versionHash;
        }

        if (modpackName.length() > 255){
            modpackName = modpackName.substring(0,255);
        }

        File modpackFile = new File(Tools.DIR_CACHE, modpackName + ".cf");

        byte[] downloadBuffer = new byte[8192];
        try {
            DownloadUtils.ensureSha1(modpackFile, versionHash, () -> {
                DownloadUtils.downloadFileMonitored(versionUrl, modpackFile, downloadBuffer,
                        new DownloaderProgressWrapper(R.string.modpack_download_downloading_metadata,
                                ProgressLayout.INSTALL_MODPACK
                        )
                );
            });
        } catch (IOException e) {
            modpackFile.delete();
            throw e;
        }

        return installModpack(modpackName, name, modpackFile, icon, installFunction);
    }

    public interface InstallFunction {
        LoaderInstaller installModpack(File modpackFile, File instanceDestination) throws IOException;
    }
}
