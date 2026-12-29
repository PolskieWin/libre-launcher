package org.libre.launcher.game.renderer.impl;

import android.content.Context;
import android.util.Log;

import org.libre.launcher.R;
import org.libre.launcher.Tools;
import org.libre.launcher.compat.LibreMobileCompatibilityManager;
import org.libre.launcher.game.renderer.addon.GpuAddonManager;
import org.libre.launcher.game.renderer.def.Renderers;
import org.libre.launcher.prefs.LauncherPreferences;
import org.libre.launcher.utils.GpuUtils;
import org.libre.launcher.vulkan.DriverManager;
import org.libre.launcher.vulkan.driver.AdrenoDriver;
import org.libre.launcher.vulkan.driver.BuiltinDriver;
import org.libre.launcher.vulkan.driver.Driver;
import git.artdeell.mojoexec.MojoExec;

import org.json.JSONArray;
import org.json.JSONObject;
import org.libre.launcher.RustManifestParser;

import java.io.File;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * LibreMobile - High-Performance Adreno / Snapdragon (Turnip / Vulkan) Mobile GPU Renderer
 * Optimized for Qualcomm Snapdragon (Adreno) Turnip/Vulkan acceleration, with Mali/Immortalis and Xclipse fallbacks.
 */
public class LibreMobileRenderSpec extends MesaRenderSpec {

    static {
        try {
            System.loadLibrary("mojort");
        } catch (Throwable t) {
            Log.w("LibreMobile", "Failed to load mojort", t);
        }
    }

    public static native boolean nativeIsFlagshipAdreno();
    public static native boolean nativeSetupSnapdragon();
    public static native boolean nativeSetupMobile(boolean isAdreno, boolean isMali, boolean isXclipse);
    public static native void nativeSetCapabilityMask(long mask);
    public static native long nativeGetActiveCapabilities();
    public static native String nativeGetLibreGLStatsJson();

    private long mCapabilityMask = 0L;
    private Map<String, String> mCompatEnvVars = null;
    private boolean mNativeVulkanMode = false;
    private boolean mHasVulkanMod = false;

    public void setCompatibilityContext(long capabilityMask, Map<String, String> extraEnvVars) {
        this.mCapabilityMask = capabilityMask;
        this.mCompatEnvVars = extraEnvVars;
    }

    public void setNativeVulkanMode(boolean nativeVulkanMode) {
        this.mNativeVulkanMode = nativeVulkanMode;
    }

    public void setHasVulkanMod(boolean hasVulkanMod) {
        this.mHasVulkanMod = hasVulkanMod;
    }

    private String getSelectedBackend() {
        String b = LauncherPreferences.PREF_LM_BACKEND;
        return (b == null || b.trim().isEmpty()) ? "auto" : b.trim().toLowerCase(java.util.Locale.ROOT);
    }

    private boolean isBackendForced() {
        String b = getSelectedBackend();
        return LauncherPreferences.PREF_LM_FORCE_BACKEND && !"auto".equals(b);
    }

    private boolean isDirectVulkanMode() {
        if (isBackendForced()) return false;
        return mHasVulkanMod
                || mNativeVulkanMode
                || (mCompatEnvVars != null
                    && ("vulkan".equalsIgnoreCase(mCompatEnvVars.get("LIBRE_GRAPHICS_API"))
                        || "1".equals(mCompatEnvVars.get("LIBRE_VULKANMOD_ACTIVE"))));
    }

    /**
     * Reads Minecraft 26.2+ {@code preferredGraphicsBackend} from {@code <gameDir>/options.txt}.
     * Returns true only when explicitly set to {@code vulkan}.
     */
    public static boolean isPreferredVulkanBackend(File gameDir) {
        if (gameDir == null) return false;
        return RustManifestParser.isPreferredVulkanBackend(gameDir.getAbsolutePath());
    }

    @Override
    public String name() {
        return "LibreMobile";
    }

    @Override
    public int displayName() {
        return R.string.mcl_setting_renderer_libre_mobile;
    }

    @Override
    public String tag() {
        return Renderers.LIBRE_MOBILE_RENDERER;
    }

    @Override
    public void setupEnvironment(Context context, Map<String, String> envMap) {
        super.setupEnvironment(context, envMap);

        GpuUtils.GLInfo glInfo = GpuUtils.getGlInfo();
        boolean isAdreno = glInfo.isAdreno();
        boolean isMali = glInfo.isArm() || org.libre.launcher.GpuRendererPicker.isMaliDevice(glInfo.renderer);
        boolean isXclipse = glInfo.renderer != null && (glInfo.renderer.contains("Xclipse") || glInfo.renderer.contains("AMD"));
        boolean nativeVulkan = isDirectVulkanMode();

        String shaderCachePath = "";
        if (!nativeVulkan && Tools.DIR_CACHE != null) {
            File shaderDir = new File(Tools.DIR_CACHE, "libre_shaders");
            if (!shaderDir.exists()) shaderDir.mkdirs();
            shaderCachePath = shaderDir.getAbsolutePath();
        }

        try {
            JSONObject compatJson = new JSONObject();
            if (mCompatEnvVars != null) {
                for (Map.Entry<String, String> entry : mCompatEnvVars.entrySet()) {
                    if (entry.getKey() != null && entry.getValue() != null) {
                        compatJson.put(entry.getKey(), entry.getValue());
                    }
                }
            }

            String glVersionOverride = LauncherPreferences.PREF_LM_GL_VERSION;
            JSONObject req = new JSONObject();
            req.put("isAdreno", isAdreno);
            req.put("isMali", isMali);
            req.put("isXclipse", isXclipse);
            req.put("forceVsync", LauncherPreferences.PREF_FORCE_VSYNC);
            req.put("glslPrecision", LauncherPreferences.PREF_LM_GLSL_PRECISION);
            req.put("singleFileCache", LauncherPreferences.PREF_LM_SINGLE_FILE_CACHE);
            req.put("disableMultidraw", LauncherPreferences.PREF_LM_DISABLE_MULTIDRAW);
            req.put("glVersionOverride", glVersionOverride == null ? "" : glVersionOverride);
            req.put("scalePercent", Math.round(LauncherPreferences.PREF_SCALE_FACTOR * 100f));
            req.put("fsr1Enabled", LauncherPreferences.PREF_LM_FSR1);
            req.put("fsr1SharpnessPct", LauncherPreferences.PREF_LM_FSR1_SHARPNESS);
            req.put("capabilityMask", mCapabilityMask);
            req.put("maskAutoGlslPrecision", LibreMobileCompatibilityManager.MASK_AUTO_GLSL_PRECISION);
            req.put("maskFboBlitFallback", LibreMobileCompatibilityManager.MASK_FBO_BLIT_FALLBACK);
            req.put("nativeVulkanMode", mNativeVulkanMode);
            req.put("hasVulkanMod", mHasVulkanMod);
            req.put("freedrenoSysmem", LauncherPreferences.PREF_FREEDRENO_SYSMEM);
            req.put("tuDebugNobin", LauncherPreferences.PREF_TU_DEBUG_NOBIN);
            req.put("ubwcWorkaround", LauncherPreferences.PREF_UBWC_WORKAROUND);
            String selectedBackend = getSelectedBackend();
            String effectiveBackend = selectedBackend;
            if (!hasMesa() && hasMobileGlues() && !nativeVulkan) {
                effectiveBackend = "mobileglues";
            }
            req.put("backend", effectiveBackend);
            req.put("forceBackend", LauncherPreferences.PREF_LM_FORCE_BACKEND);
            if (Tools.DIR_DATA != null) {
                req.put("mgDirPath", Tools.DIR_DATA + "/MobileGlues");
            }
            if (!shaderCachePath.isEmpty()) {
                req.put("shaderCacheDir", shaderCachePath);
            }
            req.put("compatEnv", compatJson);

            if ("mobileglues".equals(effectiveBackend) && isMali) {
                org.libre.launcher.GpuRendererPicker.applyMobileGluesMaliSafety(context);
            }

            String rawPlan = RustManifestParser.planLibreMobileEnvJson(req.toString());
            JSONObject plan = new JSONObject(rawPlan);
            JSONArray removeArr = plan.optJSONArray("remove");
            if (removeArr != null) {
                for (int i = 0; i < removeArr.length(); i++) {
                    envMap.remove(removeArr.getString(i));
                }
            }
            JSONObject setObj = plan.optJSONObject("set");
            if (setObj != null) {
                Iterator<String> keys = setObj.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    envMap.put(key, setObj.getString(key));
                }
            }
            if ("mobileglues".equals(effectiveBackend)
                    && !GpuAddonManager.isBundledAngle(context)
                    && GpuAddonManager.isAddonAngle(context)) {
                File angleDir = GpuAddonManager.getAngleAddonDir(context);
                if (angleDir != null) {
                    envMap.put("MG_ANGLE_DIR", angleDir.getAbsolutePath());
                }
            }
        } catch (Throwable t) {
            Log.w("LibreMobile", "Failed to plan LibreMobile environment in Rust", t);
        }
    }

    private long getEffectiveCapabilityMask() {
        long mask = mCapabilityMask;
        long precisionBit = LibreMobileCompatibilityManager.MASK_AUTO_GLSL_PRECISION;
        if (LauncherPreferences.PREF_LM_GLSL_PRECISION) {
            mask |= precisionBit;
        } else {
            mask &= ~precisionBit;
        }
        return mask;
    }

    private boolean hasMobileGlues() {
        return Tools.NATIVE_LIB_DIR != null
                && new File(Tools.NATIVE_LIB_DIR, "libmobileglues.so").exists();
    }

    @Override
    public boolean compatibleDevice(Context context) {
        return (hasMesa() || hasMobileGlues())
                && GpuUtils.checkVulkanSupport(context.getPackageManager());
    }

    @Override
    public boolean setupRenderer() {
        GpuUtils.GLInfo glInfo = GpuUtils.getGlInfo();
        boolean isAdreno = glInfo.isAdreno();
        boolean isMali = glInfo.isArm() || org.libre.launcher.GpuRendererPicker.isMaliDevice(glInfo.renderer);
        boolean isXclipse = glInfo.renderer != null && (glInfo.renderer.contains("Xclipse") || glInfo.renderer.contains("AMD"));

        boolean isFlagship = false;
        try {
            isFlagship = nativeIsFlagshipAdreno();
        } catch (Throwable ignored) {}

        // Auto-select newest compatible Turnip driver on supported Adreno SoCs only (manual selection stays unrestricted on SDK 28+)
        if (isAdreno && isFlagship && !LauncherPreferences.PREF_ZINK_PREFER_SYSTEM_DRIVER && DriverManager.isSupportedByDevice()
                && DriverManager.getPreferredDriver() instanceof BuiltinDriver) {
            try {
                List<Driver> drivers = DriverManager.getDrivers();
                JSONArray candidates = new JSONArray();
                for (int i = 0; i < drivers.size(); i++) {
                    Driver d = drivers.get(i);
                    JSONObject item = new JSONObject();
                    item.put("index", i);
                    item.put("name", d.getName() == null ? "" : d.getName());
                    item.put("isBuiltin", d instanceof BuiltinDriver);
                    if (d instanceof AdrenoDriver) {
                        AdrenoDriver ad = (AdrenoDriver) d;
                        item.put("desc", ad.description == null ? "" : ad.description);
                        item.put("version", ad.driverVersion == null ? "" : ad.driverVersion);
                        item.put("minApi", ad.minApi);
                    } else {
                        item.put("desc", "");
                        item.put("version", "");
                        item.put("minApi", 0);
                    }
                    candidates.put(item);
                }
                int bestIndex = RustManifestParser.selectBestTurnipDriver(
                        candidates.toString(), android.os.Build.VERSION.SDK_INT);
                if (bestIndex >= 0 && bestIndex < drivers.size()) {
                    Driver bestTurnip = drivers.get(bestIndex);
                    File root = DriverManager.getDriverRoot(bestTurnip);
                    String mainLib = bestTurnip.getMainLibrary();
                    MojoExec.configureCustomVulkanDriver(mainLib, root == null ? null : root.getAbsolutePath());
                    String customSpec = root != null ? new File(root, mainLib).getAbsolutePath() : mainLib;
                    try {
                        android.system.Os.setenv("LIBRE_CUSTOM_VULKAN_DRIVER", customSpec, true);
                    } catch (Throwable ignored) {}
                }
            } catch (Throwable t) {
                Log.w("LibreMobile", "Failed to auto-select Turnip driver", t);
            }
        }

        try {
            nativeSetCapabilityMask(getEffectiveCapabilityMask());
            nativeSetupMobile(isAdreno, isMali, isXclipse);
        } catch (Throwable t) {
            Log.w("LibreMobile", "Could not apply native mobile tweaks", t);
        }
        String selectedBackend = getSelectedBackend();
        boolean forced = isBackendForced();
        boolean directVulkan = !forced && isDirectVulkanMode();
        boolean usingAngle = LauncherPreferences.PREF_USE_ANGLE || LauncherPreferences.PREF_USE_SYSTEM_ANGLE;
        boolean usingZink = "zink".equals(selectedBackend)
                || ("auto".equals(selectedBackend) && hasMesa());
        if (System.getenv("LIBRE_CUSTOM_VULKAN_DRIVER") != null
                && (directVulkan || usingZink || usingAngle)) {
            MojoExec.preloadVulkan();
        }
        if (directVulkan) {
            Log.i("LibreMobile", "Direct Vulkan / VulkanMod passthrough active: skipping libEGL_mesa.so preload");
            return true;
        }
        if ("mobileglues".equals(selectedBackend)) {
            if (Tools.NATIVE_LIB_DIR != null && new File(Tools.NATIVE_LIB_DIR, "libmobileglues.so").exists()) {
                Log.i("LibreMobile", "Loading MobileGlues backend (forced=" + forced + ")");
                return MojoExec.prepareEgl("libmobileglues.so", false, true, 3);
            }
            Log.w("LibreMobile", "libmobileglues.so missing, falling back to Mesa");
        }
        if ("libregl".equals(selectedBackend)) {
            if (hasMesa()) {
                Log.i("LibreMobile", "Loading LibreGL backend on Mesa EGL (forced=" + forced + ")");
                return super.setupRenderer();
            }
            if (hasMobileGlues()) {
                Log.w("LibreMobile", "libEGL_mesa.so missing, falling back LibreGL to libmobileglues.so");
                return MojoExec.prepareEgl("libmobileglues.so", false, true, 3);
            }
        }
        if (!hasMesa() && hasMobileGlues()) {
            Log.w("LibreMobile", "libEGL_mesa.so missing, falling back LibreMobile (" + selectedBackend + ") to libmobileglues.so");
            return MojoExec.prepareEgl("libmobileglues.so", false, true, 3);
        }
        return super.setupRenderer();
    }
}
