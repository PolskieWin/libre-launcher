package org.libre.launcher.game.renderer;

import static org.libre.launcher.game.renderer.def.Renderers.LIBRE_MOBILE_RENDERER;
import static org.libre.launcher.game.renderer.def.Renderers.FREEDRENO_RENDERER;
import static org.libre.launcher.game.renderer.def.Renderers.GL4ES_RENDERER;
import static org.libre.launcher.game.renderer.def.Renderers.LEGACYZINK_RENDERER;
import static org.libre.launcher.game.renderer.def.Renderers.LTW_RENDERER;
import static org.libre.launcher.game.renderer.def.Renderers.MESA_RENDERER;
import static org.libre.launcher.game.renderer.def.Renderers.MESA_RENDERER_EXT;
import static org.libre.launcher.game.renderer.def.Renderers.MOBILEGLUES_RENDERER;
import static org.libre.launcher.game.renderer.def.Renderers.SFPEW_RENDERER;
import static org.libre.launcher.game.renderer.def.Renderers.ZINK_RENDERER;

import android.content.Context;
import android.system.ErrnoException;
import android.system.Os;
import android.util.Log;

import org.libre.launcher.Logger;
import org.libre.launcher.Tools;
import org.libre.launcher.game.renderer.impl.GLESRenderSpec;
import org.libre.launcher.game.renderer.impl.MesaRenderSpec;
import org.libre.launcher.game.renderer.impl.PluginRenderSpec;
import org.libre.launcher.prefs.LauncherPreferences;
import org.libre.launcher.utils.plugins.PluginManager;

import java.io.File;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import org.libre.launcher.utils.GpuUtils;
import org.libre.launcher.vulkan.DriverManager;
import org.libre.launcher.vulkan.driver.AdrenoDriver;
import org.libre.launcher.vulkan.driver.BuiltinDriver;
import org.libre.launcher.vulkan.driver.Driver;
import git.artdeell.mojoexec.MojoExec;

/*
 How to add an extra renderer (guide 2026 mediafire works):

 1. Create RenderSpec for that renderer
 2. Add all requires locale strings and wire them up inside your freshly cooked RenderSpec
 3. Add the renderer tag onto the getKnownRenderer() mapping
 4. (Optional): Add the renderer tag into constant list in Renderers class
 5. Add the renderer tag onto the list of renderers to check for the compatibility (see RendererCache)
 6. ???
 7. PROFIT

*/

/**
 * Class for managing game renderers (OpenGL ES & Vulkan)
 */
public class GameRenderer {
    private final static String TAG = "Renderer";
    private RenderSpec currentRenderer;
    private Map<String, String> environment = new HashMap<>();
    private Context mEnvContext;

    private static native String nativeFindMissingEglSymbol(String libPath);

    private static final String[] FALLBACK_RENDERER_TAGS = new String[] {
            LTW_RENDERER,
            MOBILEGLUES_RENDERER,
            GL4ES_RENDERER
    };

    private static String getFallbackRendererTag() {
        if (LauncherPreferences.isStrippedMode()) {
            return LTW_RENDERER;
        }
        if (Tools.NATIVE_LIB_DIR != null && new File(Tools.NATIVE_LIB_DIR, "libltw.so").exists()) {
            return LTW_RENDERER;
        }
        if (Tools.NATIVE_LIB_DIR != null && new File(Tools.NATIVE_LIB_DIR, "libmobileglues.so").exists()) {
            return MOBILEGLUES_RENDERER;
        }
        return GL4ES_RENDERER;
    }

    /**
     * Verifies required EGL symbols exist in the given shared library before GLFW/SDL calls them.
     * Returns null when valid (or if guard native bridge unavailable), otherwise the missing symbol name.
     */
    public static String findMissingEglSymbol(String libPath) {
        if (libPath == null || libPath.isEmpty()) return null;
        try {
            return nativeFindMissingEglSymbol(libPath);
        } catch (UnsatisfiedLinkError e) {
            Log.w(TAG, "nativeFindMissingEglSymbol unavailable, skipping pre-check");
            return null;
        }
    }

    public GameRenderer(String currentRenderer) {
        if (LauncherPreferences.isStrippedMode()
                && org.libre.launcher.GpuRendererPicker.isRemovedGl4esTag(currentRenderer)) {
            Log.i(TAG, "Migrating removed GL4ES renderer '" + currentRenderer + "' to LTW");
            currentRenderer = LTW_RENDERER;
        }
        this.currentRenderer = getKnownRenderer(currentRenderer);
        if(this.currentRenderer == null) this.currentRenderer = getKnownRenderer(getFallbackRendererTag());
        if(this.currentRenderer == null) throw new IllegalStateException("Failed to create the current renderer!");
        // Setting it up here so SDL/GLFW can take it later
        try {
            MojoExec.setUseBigCoreAffinity(LauncherPreferences.PREF_BIG_CORE_AFFINITY);
        } catch (Throwable t) {
            Log.w(TAG, "Failed to set big core affinity", t);
        }
    }

    /**
     * Map renderer string to a known RenderSpec
     *
     * @param renderer renderer string
     * @return RenderSpec instance if found, null otherwise
     */
    public static RenderSpec getKnownRenderer(String renderer) {
        if (renderer == null) return null;
        switch (renderer) {
            case "libremobile":
            case LIBRE_MOBILE_RENDERER: return new org.libre.launcher.game.renderer.impl.LibreMobileRenderSpec();
            // For compatibility & v3.90 -> v4.00 migration
            case "opengles2_4":
            case "opengles2_5":
            case "gl4es":
            case "holy_gl4es":
            case GL4ES_RENDERER:
                if (LauncherPreferences.isStrippedMode()) {
                    return new GLESRenderSpec.LTWRenderSpec();
                }
                return new GLESRenderSpec.GL4ESRenderSpec();
            case "ltw":
            case LTW_RENDERER: return new GLESRenderSpec.LTWRenderSpec();
            case ZINK_RENDERER: return new MesaRenderSpec.ZinkRenderSpec();
            case FREEDRENO_RENDERER: return new MesaRenderSpec.FreedrenoRenderSpec();
            case MESA_RENDERER: return new MesaRenderSpec();
            case MESA_RENDERER_EXT: return new MesaRenderSpec.ExtMesaRenderSpec();
            case LEGACYZINK_RENDERER: return new MesaRenderSpec.LegacyZinkRenderSpec();
            case "mobileglues":
            case MOBILEGLUES_RENDERER: return new GLESRenderSpec.MgRenderSpec();
            case SFPEW_RENDERER: return new GLESRenderSpec.SFPEWRenderSpec();
            default:
                if (renderer != null && renderer.startsWith(PluginManager.RENDERER_TAG_PREFIX)) {
                    return new PluginRenderSpec(renderer.substring(PluginManager.RENDERER_TAG_PREFIX.length()));
                }
                Log.e(TAG, "Unknown renderer " + renderer);
                return null;
        }
    }

    /**
     * Set renderer library path
     *
     * @param mainPath       base library path
     * @param additionalPath additional library path to search libs at
     */
    public static void setRendererLibraryPath(String mainPath, String additionalPath) {
        if (additionalPath != null) mainPath = additionalPath + ":" + mainPath;
        MojoExec.setNativeLibraryDir(mainPath);
    }



    /**
     * Setup current selected renderer environment. Call before using {@link GameRenderer#maybeSetupRenderer()}
     *
     * @param context application context
     * @throws ErrnoException if underlying Os#setenv call threw an exception
     */
    public void setupEnvironment(Context context) throws ErrnoException {
        mEnvContext = context != null ? context.getApplicationContext() : null;
        if(environment == null) {
            Log.w(TAG, "Tried to call setupEnvironment in already initialized environment");
            return;
        }
        if (Tools.DIR_CACHE != null) {
            try {
                Os.setenv("TMPDIR", Tools.DIR_CACHE.getAbsolutePath(), true);
            } catch (Throwable ignored) {}
        }
        currentRenderer.setupEnvironment(context, environment);
        for(Map.Entry<String, String> e : environment.entrySet()) {
            Logger.appendToLog("Added renderer env: " + e.getKey() + '=' + e.getValue());
            Os.setenv(e.getKey(), e.getValue(), true);
        }
        environment.clear();
        environment = null;
    }

    /**
     * Get current selected renderer in this GameRenderer instance
     *
     * @return renderer
     */
    public RenderSpec getCurrentRenderer() {
        return currentRenderer;
    }

    /**
     * Set current selected renderer. Call this before {@link GameRenderer#setupEnvironment} or bad things may happen
     *
     * @param spec renderer
     */
    public void setCurrentRenderer(RenderSpec spec) {
        Log.i(TAG, "Replacing default renderer with the new: " + spec.name());
        currentRenderer = spec;
    }

    /**
     * Set current selected renderer. Call this before {@link GameRenderer#setupEnvironment} or bad things may happen
     *
     * @param renderer renderer string
     * @throws IllegalArgumentException if incorrect renderer string is given
     */
    public void setCurrentRenderer(String renderer) throws IllegalArgumentException {
        RenderSpec spec = getKnownRenderer(renderer);
        if(spec == null) throw new IllegalArgumentException("Invalid renderer string" + renderer + "!");
        this.setCurrentRenderer(spec);
    }

    private static void clearStaleRendererEnv() {
        String[] keys = new String[] {
                "LIBGL_EGL",
                "LIBGL_GLES",
                "LIBGL_DRIVERS_PATH",
                "MG_ANGLE_DIR",
                "LIBRE_CUSTOM_VULKAN_DRIVER",
                "vblank_mode",
                "LIBRE_UNCAPPED_FPS",
                "FORCE_VSYNC",
                "LIBRE_MOBILE_ACTIVE",
                "LIBRE_GRAPHICS_API",
                "LIBRE_VULKANMOD_ACTIVE",
                "LIBRE_VULKANMOD_ICD_BYPASS",
                "LIBREMOBILE_CAP_MASK",
                "LIBREMOBILE_GL_VERSION_OVERRIDE",
                "LIBREMOBILE_DISABLE_MULTIDRAW",
                "LIBREMOBILE_FSR1",
                "LIBREMOBILE_FSR1_SHARPNESS",
                "LIBREMOBILE_SCALE_PERCENT",
                "LIBREMOBILE_GLSL_PRECISION",
                "LIBREMOBILE_BACKEND",
                "LIBREMOBILE_FORCE_BACKEND",
                "LIBREGL_ACTIVE",
                "LIBREGL_STATE_CACHE",
                "LIBREGL_SHADER_OPT",
                "LIBREGL_CAP_MASK",
                "LIBREGL_GLSL_PRECISION",
                "LIBREGL_DISABLE_MULTIDRAW",
                "LIBREGL_SCALE_PERCENT",
                "LIBREGL_FSR1",
                "LIBREGL_FSR1_SHARPNESS",
                "LIBREGL_GL_VERSION",
                "LIBREGL_GPU_FAMILY",
                "LIBREGL_SHADER_CACHE_DIR",
                "MG_DIR_PATH",
                "MESA_LOADER_DRIVER_OVERRIDE",
                "MESA_GL_VERSION_OVERRIDE",
                "MESA_GLSL_VERSION_OVERRIDE",
                "MESA_GLSL_CACHE_DIR",
                "MESA_SHADER_CACHE_DIR",
                "MESA_DISK_CACHE_SINGLE_FILE",
                "MESA_DISK_CACHE_DISABLE",
                "MESA_SHADER_CACHE_DISABLE",
                "MESA_EXTENSION_OVERRIDE",
                "MESA_NO_ERROR",
                "MESA_VK_WSI_PRESENT_MODE",
                "LIBGL_NOERROR",
                "FD_MESA_DEBUG",
                "TU_DEBUG",
                "FD_DEV_FEATURES",
                "LTW_COHERENT_DYNAMIC_STORAGE",
                "mesa_glthread",
                "allow_higher_compat_version",
                "allow_glsl_extension_directive_midshader",
                "glsl_zero_init",
                "ZINK_DESCRIPTORS",
                "ZINK_DEBUG",
                "SFPEW_EGL",
                "POJAV_RENDERER"
        };
        for (String key : keys) {
            try {
                Os.unsetenv(key);
            } catch (Throwable ignored) {}
        }
    }

    /**
     * Set up the current renderer or fallback safely to LTW (or GL4ES on legacy GLES2 builds) if
     * symbol verification or EGL preparation fails.
     *
     * @return whether the renderer setup was successful
     */
    public boolean maybeSetupRenderer() {
        setRendererLibraryPath(Tools.NATIVE_LIB_DIR, currentRenderer.librarySearchPath());
        boolean ok = currentRenderer.setupRenderer();
        if (!ok) {
            java.util.Set<String> attemptedTags = new java.util.HashSet<>();
            attemptedTags.add(currentRenderer.tag());
            String failedName = currentRenderer.name();
            for (String fallbackTag : FALLBACK_RENDERER_TAGS) {
                if (attemptedTags.contains(fallbackTag)) {
                    continue;
                }
                RenderSpec fallback = getKnownRenderer(fallbackTag);
                if (fallback == null || attemptedTags.contains(fallback.tag())) {
                    continue;
                }
                if (mEnvContext != null && !fallback.compatibleDevice(mEnvContext)) {
                    continue;
                }
                String msg = "Failed to setup renderer " + failedName + ", falling back to " + fallback.tag();
                Log.e(TAG, msg);
                Logger.appendToLog("Error: " + msg);
                currentRenderer = fallback;
                clearStaleRendererEnv();
                if (mEnvContext != null) {
                    try {
                        Map<String, String> fbEnv = new HashMap<>();
                        fallback.setupEnvironment(mEnvContext, fbEnv);
                        for (Map.Entry<String, String> e : fbEnv.entrySet()) {
                            Os.setenv(e.getKey(), e.getValue(), true);
                        }
                    } catch (Throwable t) {
                        Log.w(TAG, "Failed to apply fallback renderer environment", t);
                    }
                }
                setRendererLibraryPath(Tools.NATIVE_LIB_DIR, fallback.librarySearchPath());
                if (fallback.setupRenderer()) {
                    return true;
                }
                attemptedTags.add(fallback.tag());
                failedName = fallback.name();
            }
            return false;
        }
        return true;
    }

    /**
     * Enable custom Vulkan driver (Turnip) usage
     */
    public void overrideVulkanDriver() {
        overrideVulkanDriver(null);
    }

    private static boolean isAdrenoOnlyDriver(Driver driver) {
        if (driver instanceof BuiltinDriver || driver instanceof AdrenoDriver) {
            return true;
        }
        String lib = driver.getMainLibrary();
        if (lib != null) {
            String lower = lib.toLowerCase(Locale.ROOT);
            if (lower.contains("freedreno") || lower.contains("turnip")
                    || lower.contains("adreno") || lower.contains("qgl")) {
                return true;
            }
        }
        String name = driver.getName();
        if (name != null) {
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.contains("freedreno") || lower.contains("turnip")
                    || lower.contains("adreno") || lower.contains("qgl")) {
                return true;
            }
        }
        return false;
    }

    public void clearCustomVulkanDriver() {
        MojoExec.configureCustomVulkanDriver(null, null);
        if (environment != null) {
            environment.remove("LIBRE_CUSTOM_VULKAN_DRIVER");
            environment.remove("TU_DEBUG");
            environment.remove("FD_DEV_FEATURES");
        }
        try {
            Os.unsetenv("LIBRE_CUSTOM_VULKAN_DRIVER");
        } catch (Throwable ignored) {}
    }

    public void overrideVulkanDriver(String driverHash) {
        boolean isAdreno = GpuUtils.getGlInfo().isAdreno();
        Driver driver = driverHash != null ? DriverManager.getDriver(driverHash) : DriverManager.getPreferredDriver();
        String mainLib = driver != null ? driver.getMainLibrary() : null;
        if (driver == null || mainLib == null || mainLib.isEmpty()
                || (!isAdreno && isAdrenoOnlyDriver(driver))) {
            Log.i(TAG, "Skipping custom Vulkan driver (isAdreno=" + isAdreno
                    + ", driver=" + (driver != null ? driver.getName() : "none")
                    + "); using system libvulkan.so");
            clearCustomVulkanDriver();
            return;
        }

        if (isAdreno && environment != null) {
            StringBuilder tuDebug = new StringBuilder();
            if(LauncherPreferences.PREF_FREEDRENO_SYSMEM) tuDebug.append("sysmem,");
            if(LauncherPreferences.PREF_TU_DEBUG_NOBIN) tuDebug.append("nobin,");
            if(tuDebug.length() > 0) {
                tuDebug.setLength(tuDebug.length() - 1);
                environment.put("TU_DEBUG", tuDebug.toString());
            }
            if(LauncherPreferences.PREF_UBWC_WORKAROUND) environment.put("FD_DEV_FEATURES", "enable_tp_ubwc_flag_hint=1");
        }

        File root = DriverManager.getDriverRoot(driver);
        if (isAdreno) {
            File config = new File(Tools.DIR_GAME_HOME, "qgl_config.txt");
            if(config.exists() && config.isFile()) MojoExec.setQglConfigPath(config.getAbsolutePath());
        }
        MojoExec.configureCustomVulkanDriver(mainLib, root == null ? null : root.getAbsolutePath());
        String customSpec = root != null ? new File(root, mainLib).getAbsolutePath() : mainLib;
        if (environment != null) {
            environment.put("LIBRE_CUSTOM_VULKAN_DRIVER", customSpec);
        }
        try {
            Os.setenv("LIBRE_CUSTOM_VULKAN_DRIVER", customSpec, true);
        } catch (Throwable ignored) {}
    }
}
