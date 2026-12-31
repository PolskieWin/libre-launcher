package org.libre.launcher.instances;

import android.graphics.Bitmap;
import android.os.Build;
import android.util.Log;

import org.libre.launcher.Tools;
import org.libre.launcher.prefs.LauncherPreferences;
import org.libre.launcher.utils.JSONUtils;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

public class Instance extends DisplayInstance {
    public static final int ARGS_MODE_REPLACE = 0;
    public static final int ARGS_MODE_MERGE_DEFAULT_FIRST = 1;
    public static final int ARGS_MODE_MERGE_INSTANCE_FIRST = 2;
    public static final int ARGS_MODE_LAST = ARGS_MODE_MERGE_INSTANCE_FIRST;

    public static final String VERSION_LATEST_RELEASE = "latest_release";
    public static final String VERSION_LATEST_SNAPSHOT = "latest_snapshot";

    public InstanceInstaller installer;
    /** Id of the mod loader the instance was created with ("fabric", "legacy-fabric", "bta-babric"...), null when unknown */
    public String loader;
    public String renderer;
    public String driver;
    public String jvmArgs;
    public int argsMode;
    public String selectedRuntime;
    public String controlLayout;
    public boolean sharedData;
    public int customResolutionWidth;
    public int customResolutionHeight;

    protected Instance() {
    }

    @Override
    protected void sanitize() {
        super.sanitize();
        sanitizeArgs();
        if (LauncherPreferences.isStrippedMode()
                && org.libre.launcher.GpuRendererPicker.isRemovedGl4esTag(renderer)) {
            renderer = org.libre.launcher.game.renderer.def.Renderers.LTW_RENDERER;
        }
    }

    private void sanitizeArgs() {
        if(argsMode > ARGS_MODE_LAST) {
            argsMode = 0;
            jvmArgs = null;
        }
    }

    /**
     * Write the current contents of the instance to persistent storage.
     * @throws IOException in case of write errors
     */
    public void write() throws IOException {
        JSONUtils.writeToFile(Instances.metadataLocation(mInstanceRoot), this);
    }

    /**
     * Try to write the contents of the instance, ignore any exceptions
     */
    public void maybeWrite() {
        try {
            write();
        }catch (IOException e) {
            Log.e("Instance", "Failed to write",e);
        }
    }

    /**
     * Encode the Bitmap as the new profile icon with required encoding settings.
     * @param bitmap the target bitmap
     * @throws IOException in case of errors while storing the icon
     */
    public void encodeNewIcon(Bitmap bitmap) throws IOException {
        try(FileOutputStream fileOutputStream = new FileOutputStream(getInstanceIconLocation())) {
            bitmap.compress(
                    Build.VERSION.SDK_INT < Build.VERSION_CODES.R ?
                            // On Android < 30, there was no distinction between "lossy" and "lossless",
                            // and the type is picked by the quality parameter. We set the quality to 60.
                            // so it should be lossy,
                            Bitmap.CompressFormat.WEBP:
                            // On Android >= 30, we can explicitly specify that we want lossy compression
                            // with the visual quality of 60.
                            Bitmap.CompressFormat.WEBP_LOSSY,
                    60,
                    fileOutputStream
            );
        }
    }

    /**
     * Switch the instance to one of the static icons. The custom icon file takes priority over
     * the static icon, so it is deleted.
     * @param name the static icon name, see {@link InstanceIconProvider}
     * @throws IOException when the custom icon file can't be deleted
     */
    public void useStaticIcon(String name) throws IOException {
        File customIcon = getInstanceIconLocation();
        if(customIcon.exists() && !customIcon.delete()) {
            throw new IOException("Failed to delete the custom icon " + customIcon);
        }
        icon = name;
    }

    public boolean isSnapshot() {
        if(versionId == null) return false;
        if(VERSION_LATEST_SNAPSHOT.equals(versionId)) return true;
        String v = versionId.toLowerCase();
        return v.contains("snapshot") || v.contains("-pre") || v.contains("-rc") || v.matches(".*\\d{2}w\\d{2}[a-z].*") || v.startsWith("26w");
    }

    public String getLaunchRenderer() {
        if(Tools.isValidString(renderer)) {
            if (LauncherPreferences.isStrippedMode()
                    && org.libre.launcher.GpuRendererPicker.isRemovedGl4esTag(renderer)) {
                return org.libre.launcher.game.renderer.def.Renderers.LTW_RENDERER;
            }
            return renderer;
        }
        String globalRenderer = LauncherPreferences.PREF_RENDERER;
        if (!Tools.isValidString(globalRenderer)
                || (isSnapshot() && org.libre.launcher.GpuRendererPicker.isRemovedGl4esTag(globalRenderer))) {
            return org.libre.launcher.GpuRendererPicker.pickBestDefault();
        }
        if (LauncherPreferences.isStrippedMode()
                && org.libre.launcher.GpuRendererPicker.isRemovedGl4esTag(globalRenderer)) {
            return org.libre.launcher.game.renderer.def.Renderers.LTW_RENDERER;
        }
        return globalRenderer;
    }

    public String getLaunchDriver() {
        if(Tools.isValidString(driver)) {
            if("builtin".equals(driver)) return null;
            return driver;
        }
        return LauncherPreferences.PREF_VULKAN_DRIVER;
    }

    public String getLaunchArgs() {
        if(!Tools.isValidString(jvmArgs)) return LauncherPreferences.PREF_CUSTOM_JAVA_ARGS;
        switch (argsMode) {
            case ARGS_MODE_REPLACE:
                return jvmArgs;
            case ARGS_MODE_MERGE_DEFAULT_FIRST:
                return LauncherPreferences.PREF_CUSTOM_JAVA_ARGS + " " + jvmArgs;
            case ARGS_MODE_MERGE_INSTANCE_FIRST:
                return jvmArgs + " " + LauncherPreferences.PREF_CUSTOM_JAVA_ARGS;
            default:
                throw new RuntimeException("Unknown value for argsMode: "+argsMode);
        }
    }

    public String getLaunchControls() {
        if(!Tools.isValidString(controlLayout)) return LauncherPreferences.PREF_DEFAULTCTRL_PATH;
        return Tools.CTRLMAP_PATH + "/" + controlLayout;
    }

    public File getGameDirectory() {
        if(sharedData) return Instances.getSharedDataDirectory();
        return mInstanceRoot;
    }
}
