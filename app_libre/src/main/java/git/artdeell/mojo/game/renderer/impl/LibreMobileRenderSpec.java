package git.artdeell.mojo.game.renderer.impl;

import android.content.Context;
import android.util.Log;

import git.artdeell.mojo.R;
import git.artdeell.mojo.Tools;
import git.artdeell.mojo.prefs.LauncherPreferences;
import git.artdeell.mojo.game.renderer.def.Renderers;
import git.artdeell.mojo.utils.GpuUtils;
import git.artdeell.mojo.vulkan.DriverManager;
import git.artdeell.mojo.vulkan.driver.AdrenoDriver;
import git.artdeell.mojo.vulkan.driver.BuiltinDriver;
import git.artdeell.mojo.vulkan.driver.Driver;
import git.artdeell.mojoexec.MojoExec;

import java.io.File;
import java.util.List;
import java.util.Locale;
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

    private boolean isDirectVulkanMode() {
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
        File optionsFile = new File(gameDir, "options.txt");
        if (!optionsFile.isFile()) return false;
        try (java.io.BufferedReader br = new java.io.BufferedReader(
                new java.io.InputStreamReader(new java.io.FileInputStream(optionsFile), java.nio.charset.StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (!line.startsWith("preferredGraphicsBackend:")) continue;
                String val = line.substring("preferredGraphicsBackend:".length()).trim();
                if (val.length() >= 2 && val.startsWith("\"") && val.endsWith("\"")) {
                    val = val.substring(1, val.length() - 1).trim();
                }
                return "vulkan".equalsIgnoreCase(val);
            }
        } catch (Throwable t) {
            Log.w("LibreMobile", "Failed to read options.txt preferredGraphicsBackend", t);
        }
        return false;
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
        boolean forceVsync = LauncherPreferences.PREF_FORCE_VSYNC;

        boolean nativeVulkan = isDirectVulkanMode();

        boolean glslPrecision = LauncherPreferences.PREF_LM_GLSL_PRECISION;
        boolean singleFileCache = LauncherPreferences.PREF_LM_SINGLE_FILE_CACHE;
        boolean disableMultidraw = LauncherPreferences.PREF_LM_DISABLE_MULTIDRAW;
        String glVersionOverride = LauncherPreferences.PREF_LM_GL_VERSION;
        if (glVersionOverride == null || glVersionOverride.trim().isEmpty()) {
            glVersionOverride = "auto";
        } else {
            glVersionOverride = glVersionOverride.trim();
        }
        int scalePercent = Math.round(LauncherPreferences.PREF_SCALE_FACTOR * 100f);
        float fsr1Sharpness = Math.max(0f, Math.min(1f, LauncherPreferences.PREF_LM_FSR1_SHARPNESS / 100f));
        boolean fsr1Active = LauncherPreferences.PREF_LM_FSR1 && scalePercent < 95 && !nativeVulkan;

        long effectiveCapMask = getEffectiveCapabilityMask();

        envMap.put("LIBRE_MOBILE_ACTIVE", "1");
        envMap.put("LIBREMOBILE_CAP_MASK", "0x" + Long.toHexString(effectiveCapMask));
        envMap.put("LIBREMOBILE_GLSL_PRECISION", glslPrecision ? "1" : "0");
        envMap.put("LIBREMOBILE_DISABLE_MULTIDRAW", disableMultidraw ? "1" : "0");
        envMap.put("LIBREMOBILE_SCALE_PERCENT", String.valueOf(scalePercent));
        envMap.put("LIBREMOBILE_FSR1", fsr1Active ? "1" : "0");
        envMap.put("LIBREMOBILE_FSR1_SHARPNESS", String.format(Locale.ROOT, "%.2f", fsr1Sharpness));
        envMap.put("LIBREMOBILE_GL_VERSION_OVERRIDE", nativeVulkan ? "auto" : glVersionOverride);

        if (!nativeVulkan) {
            applyCacheEnv(envMap, singleFileCache);
        }
        envMap.put("vblank_mode", forceVsync ? "1" : "0");
        envMap.put("LIBRE_UNCAPPED_FPS", forceVsync ? "0" : "1");
        envMap.put("FORCE_VSYNC", forceVsync ? "1" : "0");

        if (nativeVulkan) {
            // Native Vulkan backend (VulkanMod or MC 26.2+): talk directly to Vulkan driver without Zink/Mesa overrides
            envMap.put("LIBRE_GRAPHICS_API", "vulkan");
            envMap.put("LIBRE_VULKANMOD_ICD_BYPASS", "1");
            if (mHasVulkanMod) {
                envMap.put("LIBRE_VULKANMOD_ACTIVE", "1");
            }
            stripMesaAndZinkEnv(envMap);
        } else {
            // Universal Core 4.6 profile over Zink with 26.4 snapshots support
            envMap.remove("LIBRE_GRAPHICS_API");
            envMap.remove("LIBRE_VULKANMOD_ACTIVE");
            envMap.remove("LIBRE_VULKANMOD_ICD_BYPASS");
            envMap.put("MESA_LOADER_DRIVER_OVERRIDE", "zink");
            envMap.put("MESA_GLSL_VERSION_OVERRIDE", "460");
            envMap.put("MESA_GL_VERSION_OVERRIDE", "4.6");

            // Universal Mobile Enhancements (single-file shader cache, uncapped present; keep glthread off by default for Sodium/Zink safety)
            envMap.put("mesa_glthread", "false");
            if ((mCapabilityMask & git.artdeell.mojo.compat.LibreMobileCompatibilityManager.MASK_FBO_BLIT_FALLBACK) == 0L) {
                envMap.put("MESA_NO_ERROR", "1");
                envMap.put("LIBGL_NOERROR", "1");
            } else {
                envMap.remove("MESA_NO_ERROR");
                envMap.remove("LIBGL_NOERROR");
            }
            envMap.put("ZINK_DESCRIPTORS", "auto");
            envMap.put("allow_higher_compat_version", "true");
            envMap.put("allow_glsl_extension_directive_midshader", "true");
            envMap.put("glsl_zero_init", "false");
            String mdiOverride = disableMultidraw ? "-GL_ARB_multi_draw_indirect" : "+GL_ARB_multi_draw_indirect";
            envMap.put("MESA_EXTENSION_OVERRIDE", "+GL_EXT_texture_filter_anisotropic +GL_ARB_buffer_storage +GL_ARB_clip_control +GL_ARB_shader_draw_parameters +GL_ARB_direct_state_access +GL_ARB_vertex_attrib_binding +GL_ARB_multi_bind +GL_ARB_gpu_shader5 +GL_EXT_clip_cull_distance +GL_ARB_shader_storage_buffer_object +GL_ARB_compute_shader +GL_ARB_explicit_uniform_location " + mdiOverride + " +GL_ARB_texture_query_levels +GL_ARB_conservative_depth +GL_ARB_shader_image_load_store +GL_ARB_shading_language_include +GL_ARB_polygon_offset_clamp +GL_ARB_texture_storage +GL_ARB_arrays_of_arrays +GL_ARB_clear_texture");
        }

        String presentMode = forceVsync ? "fifo" : "mailbox";

        if (isAdreno) {
            StringBuilder tu = new StringBuilder();
            if (LauncherPreferences.PREF_FREEDRENO_SYSMEM) tu.append("sysmem,");
            if (LauncherPreferences.PREF_TU_DEBUG_NOBIN) tu.append("nobin,");
            if (tu.length() > 0) {
                tu.setLength(tu.length() - 1);
                envMap.put("TU_DEBUG", tu.toString());
            } else {
                envMap.remove("TU_DEBUG");
            }
            if (!nativeVulkan) {
                envMap.put("MESA_VK_WSI_PRESENT_MODE", presentMode);
            } else {
                envMap.remove("MESA_VK_WSI_PRESENT_MODE");
            }
            envMap.remove("FD_DEV_FEATURES");
        } else if (isMali) {
            envMap.remove("FD_DEV_FEATURES");
            envMap.remove("TU_DEBUG");
            if (!nativeVulkan) {
                envMap.put("MESA_VK_WSI_PRESENT_MODE", presentMode);
                envMap.put("ZINK_DEBUG", "compact");
            } else {
                envMap.remove("MESA_VK_WSI_PRESENT_MODE");
                envMap.remove("ZINK_DEBUG");
            }
        } else if (isXclipse) {
            envMap.remove("FD_DEV_FEATURES");
            envMap.remove("TU_DEBUG");
            envMap.remove("ZINK_DEBUG");
            envMap.remove("RADV_DEBUG");
            if (!nativeVulkan) {
                envMap.put("MESA_VK_WSI_PRESENT_MODE", presentMode);
            } else {
                envMap.remove("MESA_VK_WSI_PRESENT_MODE");
            }
        } else {
            envMap.remove("FD_DEV_FEATURES");
            envMap.remove("TU_DEBUG");
            if (!nativeVulkan) {
                envMap.put("MESA_VK_WSI_PRESENT_MODE", presentMode);
            } else {
                envMap.remove("MESA_VK_WSI_PRESENT_MODE");
            }
        }

        // 512M (1024M on Xclipse IMR) Single-File Persistent Shader Cache (compat/list.txt overrides for DH/Voxy)
        if (!nativeVulkan) {
            File cacheDir = Tools.DIR_CACHE;
            if (cacheDir != null) {
                File shaderDir = new File(cacheDir, "libre_shaders");
                if (!shaderDir.exists()) shaderDir.mkdirs();
                String cacheSize = isXclipse ? "1024M" : "512M";
                envMap.put("MESA_GLSL_CACHE_DIR", shaderDir.getAbsolutePath());
                envMap.put("MESA_SHADER_CACHE_DIR", shaderDir.getAbsolutePath());
                envMap.put("MESA_SHADER_CACHE_MAX_SIZE", cacheSize);
                envMap.put("MESA_GLSL_CACHE_MAX_SIZE", cacheSize);
            }
        }

        // Apply Layer 2 compat manifest env overrides last so they are not clobbered by defaults
        if (mCompatEnvVars != null && !mCompatEnvVars.isEmpty()) {
            envMap.putAll(mCompatEnvVars);
        }

        if (nativeVulkan) {
            stripMesaAndZinkEnv(envMap);
        }

        // Re-apply explicit user settings so compat/list.txt cannot silently override them
        if (!nativeVulkan) {
            String glslVer = glslVersionForOverride(glVersionOverride);
            if (glslVer != null) {
                envMap.put("MESA_GL_VERSION_OVERRIDE", glVersionOverride);
                envMap.put("MESA_GLSL_VERSION_OVERRIDE", glslVer);
                envMap.put("LIBREMOBILE_GL_VERSION_OVERRIDE", glVersionOverride);
            }
            if (disableMultidraw) {
                String existing = envMap.get("MESA_EXTENSION_OVERRIDE");
                if (existing == null || existing.isEmpty()) {
                    envMap.put("MESA_EXTENSION_OVERRIDE", "-GL_ARB_multi_draw_indirect");
                } else if (existing.contains("+GL_ARB_multi_draw_indirect")) {
                    envMap.put("MESA_EXTENSION_OVERRIDE",
                            existing.replace("+GL_ARB_multi_draw_indirect", "-GL_ARB_multi_draw_indirect"));
                } else if (!existing.contains("-GL_ARB_multi_draw_indirect")) {
                    envMap.put("MESA_EXTENSION_OVERRIDE", existing + " -GL_ARB_multi_draw_indirect");
                }
            }
        }
        if (!nativeVulkan && !singleFileCache) {
            applyCacheEnv(envMap, false);
        }
        envMap.put("LIBREMOBILE_CAP_MASK", "0x" + Long.toHexString(effectiveCapMask));
        envMap.put("LIBREMOBILE_GLSL_PRECISION", glslPrecision ? "1" : "0");
    }

    private static void stripMesaAndZinkEnv(Map<String, String> envMap) {
        String[] keys = new String[] {
                "MESA_LOADER_DRIVER_OVERRIDE",
                "MESA_GLSL_VERSION_OVERRIDE",
                "MESA_GL_VERSION_OVERRIDE",
                "MESA_EXTENSION_OVERRIDE",
                "MESA_NO_ERROR",
                "MESA_DISK_CACHE_SINGLE_FILE",
                "MESA_DISK_CACHE_DISABLE",
                "MESA_SHADER_CACHE_DISABLE",
                "MESA_SHADER_CACHE_DIR",
                "MESA_SHADER_CACHE_MAX_SIZE",
                "MESA_GLSL_CACHE_DIR",
                "MESA_GLSL_CACHE_MAX_SIZE",
                "MESA_VK_WSI_PRESENT_MODE",
                "ZINK_DESCRIPTORS",
                "ZINK_DEBUG",
                "LIBGL_NOERROR",
                "mesa_glthread",
                "allow_higher_compat_version",
                "allow_glsl_extension_directive_midshader",
                "glsl_zero_init"
        };
        for (String key : keys) {
            envMap.remove(key);
        }
    }

    private long getEffectiveCapabilityMask() {
        long mask = mCapabilityMask;
        long precisionBit = git.artdeell.mojo.compat.LibreMobileCompatibilityManager.MASK_AUTO_GLSL_PRECISION;
        if (LauncherPreferences.PREF_LM_GLSL_PRECISION) {
            mask |= precisionBit;
        } else {
            mask &= ~precisionBit;
        }
        return mask;
    }

    private static void applyCacheEnv(Map<String, String> envMap, boolean enabled) {
        if (enabled) {
            envMap.put("MESA_DISK_CACHE_SINGLE_FILE", "1");
            envMap.put("MESA_SHADER_CACHE_DISABLE", "false");
            envMap.remove("MESA_DISK_CACHE_DISABLE");
        } else {
            envMap.put("MESA_DISK_CACHE_SINGLE_FILE", "0");
            envMap.put("MESA_DISK_CACHE_DISABLE", "1");
            envMap.put("MESA_SHADER_CACHE_DISABLE", "true");
        }
    }

    private static String glslVersionForOverride(String glVersion) {
        if (glVersion == null) return null;
        switch (glVersion) {
            case "4.6": return "460";
            case "4.5": return "450";
            case "4.3": return "430";
            case "4.1": return "410";
            case "3.3": return "330";
            case "3.2": return "320";
            default: return null;
        }
    }

    @Override
    public boolean compatibleDevice(Context context) {
        return hasMesa() && GpuUtils.checkVulkanSupport(context.getPackageManager());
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
                Driver bestTurnip = null;
                String bestVersion = null;
                for (Driver d : drivers) {
                    if (d instanceof BuiltinDriver) continue;
                    String dName = d.getName() != null ? d.getName().toLowerCase() : "";
                    String dDesc = "";
                    String dVersion = "";
                    if (d instanceof AdrenoDriver) {
                        AdrenoDriver ad = (AdrenoDriver) d;
                        if (ad.minApi > 0 && android.os.Build.VERSION.SDK_INT < ad.minApi) {
                            continue;
                        }
                        if (ad.description != null) {
                            dDesc = ad.description.toLowerCase();
                        }
                        if (ad.driverVersion != null) {
                            dVersion = ad.driverVersion;
                        }
                    }
                    if (dName.contains("turnip") || dDesc.contains("turnip") || dName.contains("flagship")) {
                        if (bestTurnip == null || compareDriverVersions(dVersion, bestVersion) > 0) {
                            bestTurnip = d;
                            bestVersion = dVersion;
                        }
                    }
                }
                if (bestTurnip != null) {
                    DriverManager.setPreferredDriver(bestTurnip);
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
        if (System.getenv("LIBRE_CUSTOM_VULKAN_DRIVER") != null) {
            MojoExec.preloadVulkan();
        }
        if (isDirectVulkanMode()) {
            Log.i("LibreMobile", "Direct Vulkan / VulkanMod passthrough active: skipping libEGL_mesa.so preload");
            return true;
        }
        return super.setupRenderer();
    }

    private static int compareDriverVersions(String a, String b) {
        if (a == null) a = "";
        if (b == null) b = "";
        String[] pa = a.split("[^0-9]+");
        String[] pb = b.split("[^0-9]+");
        int ia = 0, ib = 0;
        while (ia < pa.length || ib < pb.length) {
            while (ia < pa.length && pa[ia].isEmpty()) ia++;
            while (ib < pb.length && pb[ib].isEmpty()) ib++;
            if (ia >= pa.length && ib >= pb.length) break;
            int na = ia < pa.length ? parseSafeInt(pa[ia++]) : 0;
            int nb = ib < pb.length ? parseSafeInt(pb[ib++]) : 0;
            if (na != nb) return Integer.compare(na, nb);
        }
        return a.compareToIgnoreCase(b);
    }

    private static int parseSafeInt(String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }
}
