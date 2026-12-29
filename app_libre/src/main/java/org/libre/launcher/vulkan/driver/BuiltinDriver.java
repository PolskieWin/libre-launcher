package org.libre.launcher.vulkan.driver;

import java.io.File;

import org.libre.launcher.Tools;
import org.libre.launcher.game.renderer.addon.GpuAddonManager;
import org.libre.launcher.utils.GpuUtils;

public final class BuiltinDriver implements Driver {
    public static final String DRIVER_LIB = "libvulkan_freedreno.so";
    @Override
    public String getName() {
        return "Built-in";
    }

    @Override
    public String getMainLibrary() {
        return deviceHasDriver() ? DRIVER_LIB : null;
    }

    @Override
    public String getHash() {
        return null;
    }

    /**
     * Returns the directory containing the built-in/add-on Turnip driver when it resides
     * outside {@code NATIVE_LIB_DIR}, or {@code null} if bundled in {@code NATIVE_LIB_DIR}
     * or unavailable.
     */
    public static File getDriverRoot() {
        if (Tools.NATIVE_LIB_DIR != null) {
            File bundled = new File(Tools.NATIVE_LIB_DIR, DRIVER_LIB);
            if (bundled.isFile() && bundled.canRead()) {
                return null;
            }
        }
        return GpuAddonManager.resolveTurnipDir(Tools.APP_CONTEXT);
    }

    public static boolean deviceHasDriver(){
        if (!GpuUtils.getGlInfo().isAdreno()) return false;
        if (Tools.NATIVE_LIB_DIR != null) {
            File bundled = new File(Tools.NATIVE_LIB_DIR, DRIVER_LIB);
            if (bundled.isFile() && bundled.canRead()) {
                return true;
            }
        }
        return GpuAddonManager.resolveTurnipDir(Tools.APP_CONTEXT) != null;
    }
}
