package org.libre.launcher.prefs;

import static android.os.Build.VERSION.SDK_INT;
import static android.os.Build.VERSION_CODES.P;

import static org.libre.launcher.Architecture.is32BitsDevice;

import android.app.Activity;
import android.content.*;
import android.graphics.Rect;
import android.os.Build;
import android.util.DisplayMetrics;
import android.util.Log;

import org.libre.launcher.*;

import org.libre.launcher.Tools;
import org.libre.launcher.multirt.MultiRTUtils;
import org.libre.launcher.utils.GpuUtils;
import org.libre.launcher.utils.JREUtils;

import java.io.File;
import java.io.IOException;
import java.util.LinkedHashMap;

import org.libre.launcher.R;

public class LauncherPreferences {
    public static final String PREF_KEY_CURRENT_INSTANCE = "currentInstance";
    public static final String PREF_KEY_SKIP_NOTIFICATION_CHECK = "skipNotificationPermissionCheck";

    public static final String PREF_KEY_LM_FORCE_BACKEND = "libremobile_force_backend";
    public static final String PREF_KEY_LM_BACKEND = "libremobile_backend";
    public static final String PREF_KEY_LM_GL_VERSION = "libremobile_gl_version";
    public static final String PREF_KEY_LM_DISABLE_MULTIDRAW = "libremobile_disable_multidraw";
    public static final String PREF_KEY_LM_FSR1 = "libremobile_fsr1";
    public static final String PREF_KEY_LM_FSR1_SHARPNESS = "libremobile_fsr1_sharpness";
    public static final String PREF_KEY_LM_GLSL_PRECISION = "libremobile_glsl_precision";
    public static final String PREF_KEY_LM_SINGLE_FILE_CACHE = "libremobile_single_file_cache";

    public static SharedPreferences DEFAULT_PREF;
    public static String PREF_RENDERER = org.libre.launcher.game.renderer.def.Renderers.LTW_RENDERER;

    public static boolean isStrippedMode() {
        return BuildConfig.STRIPPED_MODE;
    }

    public static boolean PREF_IGNORE_NOTCH = false;
	public static float PREF_BUTTONSIZE = 100f;
	public static float PREF_MOUSESCALE = 1f;
	public static int PREF_LONGPRESS_TRIGGER = 300;
	public static String PREF_DEFAULTCTRL_PATH = null;
	public static String PREF_CUSTOM_JAVA_ARGS;
    public static boolean PREF_FORCE_ENGLISH = false;
    public static final String PREF_VERSION_REPOS = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json";
    public static boolean PREF_DISABLE_GESTURES = false;
    public static boolean PREF_DISABLE_SWAP_HAND = false;
    public static float PREF_MOUSESPEED = 1f;
    public static int PREF_RAM_ALLOCATION;
    public static String PREF_DEFAULT_RUNTIME;
    public static boolean PREF_SUSTAINED_PERFORMANCE = false;
    public static boolean PREF_VIRTUAL_MOUSE_START = false;
    public static boolean PREF_USE_ALTERNATE_SURFACE = true;
    public static boolean PREF_JAVA_SANDBOX = true;
    public static float PREF_SCALE_FACTOR = 1f;

    public static boolean PREF_ENABLE_GYRO = false;
    public static float PREF_GYRO_SENSITIVITY = 1f;
    public static int PREF_GYRO_SAMPLE_RATE = 16;
    public static boolean PREF_GYRO_SMOOTHING = true;
    public static boolean PREF_GYRO_INVERT_X = false;
    public static boolean PREF_GYRO_INVERT_Y = false;

    public static boolean PREF_FORCE_VSYNC = false;
    public static boolean PREF_FORCE_120HZ = true;
    public static boolean PREF_PERF_OVERLAY = false;

    public static boolean PREF_USE_ANGLE = false;
    public static boolean PREF_USE_SYSTEM_ANGLE = false;

    public static boolean PREF_BUTTON_ALL_CAPS = true;
    public static boolean PREF_DUMP_SHADERS = false;
    public static float PREF_DEADZONE_SCALE = 1f;
    public static boolean PREF_BIG_CORE_AFFINITY = true;
    public static boolean PREF_ZINK_PREFER_SYSTEM_DRIVER = false;
    public static boolean PREF_VERIFY_MANIFEST = true;
    public static String PREF_DOWNLOAD_SOURCE = "default";
    public static boolean PREF_SKIP_NOTIFICATION_PERMISSION_CHECK = false;
    public static boolean PREF_RAPID_START = true;
    public static boolean PREF_VERIFY_FILES = true;

    public static boolean PREF_FREEDRENO_SYSMEM = false;
    public static boolean PREF_TU_DEBUG_NOBIN = false;
    public static boolean PREF_KEYBOARD_AUTOPANNING = true;
    public static boolean PREF_MIGRATION_NOTICE = true;
    public static boolean PREF_ALSOFT_FORCE_OPENSL = false;
    public static boolean PREF_SHOW_MEMORY_WARNING_DIALOG = true;
    public static short PREF_BUTTON_TRANSPARENCY = 100;
    public static boolean PREF_UBWC_WORKAROUND = false;
    public static boolean PREF_DISABLE_BLOCKLIST = false;
    public static String PREF_VULKAN_DRIVER = null;

    public static boolean PREF_LM_FORCE_BACKEND = false;
    public static String PREF_LM_BACKEND = "auto";
    public static String PREF_LM_GL_VERSION = "auto";
    public static boolean PREF_LM_DISABLE_MULTIDRAW = false;
    public static boolean PREF_LM_FSR1 = false;
    public static int PREF_LM_FSR1_SHARPNESS = 25;
    public static boolean PREF_LM_GLSL_PRECISION = true;
    public static boolean PREF_LM_SINGLE_FILE_CACHE = true;

    /** Experimental: when true, CurseForge is left out of content searches and Modrinth is used alone,
     *  since its API can be noticeably slower than Modrinth's. */
    public static boolean PREF_DISABLE_CURSEFORGE_API = false;
    /** Experimental: user-supplied CurseForge API key, used instead of the bundled one when non-empty. */
    public static String PREF_CURSEFORGE_API_KEY_OVERRIDE = "";

    public static void loadPreferences(Context ctx) {
        if (DEFAULT_PREF == null) {
            DEFAULT_PREF = androidx.preference.PreferenceManager.getDefaultSharedPreferences(ctx);
        }
        //Required for CTRLDEF_FILE and MultiRT
        Tools.initStorageConstants(ctx);
        boolean isDevicePowerful = isDevicePowerful(ctx);

        PREF_DISABLE_CURSEFORGE_API = DEFAULT_PREF.getBoolean("disableCurseforgeApi", false);
        PREF_CURSEFORGE_API_KEY_OVERRIDE = DEFAULT_PREF.getString("curseforgeApiKeyOverride", "");
        boolean hasVulkan = GpuUtils.checkVulkanSupport(ctx.getPackageManager());
        if (!DEFAULT_PREF.contains("renderer")) {
            String autoRenderer = org.libre.launcher.GpuRendererPicker.pickBestDefault(null, hasVulkan);
            boolean hasGl4es = Tools.NATIVE_LIB_DIR != null
                    && new File(Tools.NATIVE_LIB_DIR, "libgl4es_114.so").exists();
            if (!isStrippedMode() && hasGl4es
                    && org.libre.launcher.game.renderer.def.Renderers.LTW_RENDERER.equals(autoRenderer)
                    && GpuUtils.getGlInfo().glesMajorVersion < 3) {
                autoRenderer = org.libre.launcher.game.renderer.def.Renderers.GL4ES_RENDERER;
            }
            PREF_RENDERER = autoRenderer;
            DEFAULT_PREF.edit().putString("renderer", PREF_RENDERER).apply();
        } else {
            PREF_RENDERER = DEFAULT_PREF.getString("renderer",
                    org.libre.launcher.GpuRendererPicker.pickBestDefault(null, hasVulkan));
        }
        if (isStrippedMode()) {
            if (org.libre.launcher.GpuRendererPicker.isRemovedGl4esTag(PREF_RENDERER)) {
                PREF_RENDERER = org.libre.launcher.game.renderer.def.Renderers.LTW_RENDERER;
                DEFAULT_PREF.edit().putString("renderer", PREF_RENDERER).apply();
            } else if (!org.libre.launcher.game.renderer.def.Renderers.LIBRE_MOBILE_RENDERER.equals(PREF_RENDERER)
                    && !org.libre.launcher.game.renderer.def.Renderers.LTW_RENDERER.equals(PREF_RENDERER)
                    && !org.libre.launcher.game.renderer.def.Renderers.MOBILEGLUES_RENDERER.equals(PREF_RENDERER)) {
                PREF_RENDERER = org.libre.launcher.GpuRendererPicker.pickBestDefault(null, hasVulkan);
                DEFAULT_PREF.edit().putString("renderer", PREF_RENDERER).apply();
            }
            migrateGl4esProfilesToLtw();
        }
        org.libre.launcher.game.renderer.RenderSpec selectedSpec =
                org.libre.launcher.game.renderer.GameRenderer.getKnownRenderer(PREF_RENDERER);
        if (selectedSpec == null || !selectedSpec.compatibleDevice(ctx)) {
            String fallback = org.libre.launcher.GpuRendererPicker.pickBestDefault(null, hasVulkan);
            org.libre.launcher.game.renderer.RenderSpec fallbackSpec =
                    org.libre.launcher.game.renderer.GameRenderer.getKnownRenderer(fallback);
            if (fallbackSpec == null || !fallbackSpec.compatibleDevice(ctx)) {
                org.libre.launcher.game.renderer.RendererCache compatible =
                        org.libre.launcher.game.renderer.RendererCache.getCompatibleRenderers(ctx);
                if (!compatible.rendererIds.isEmpty()) {
                    fallback = compatible.rendererIds.get(0);
                }
            }
            if (fallback != null && !fallback.equals(PREF_RENDERER)) {
                PREF_RENDERER = fallback;
                DEFAULT_PREF.edit().putString("renderer", PREF_RENDERER).apply();
            }
        }
        PREF_BUTTONSIZE = DEFAULT_PREF.getInt("buttonscale", 100);
        PREF_MOUSESCALE = DEFAULT_PREF.getInt("mousescale", 100)/100f;
        PREF_MOUSESPEED = ((float)DEFAULT_PREF.getInt("mousespeed",100))/100f;
        PREF_IGNORE_NOTCH = DEFAULT_PREF.getBoolean("ignoreNotch", false);
		PREF_LONGPRESS_TRIGGER = DEFAULT_PREF.getInt("timeLongPressTrigger", 300);
		PREF_DEFAULTCTRL_PATH = DEFAULT_PREF.getString("defaultCtrl", Tools.CTRLDEF_FILE);
        PREF_FORCE_ENGLISH = DEFAULT_PREF.getBoolean("force_english", false);
        PREF_DISABLE_GESTURES = DEFAULT_PREF.getBoolean("disableGestures",false);
        PREF_DISABLE_SWAP_HAND = DEFAULT_PREF.getBoolean("disableDoubleTap", false);
        PREF_RAM_ALLOCATION = DEFAULT_PREF.getInt("allocation", findBestRAMAllocation(ctx));
        PREF_CUSTOM_JAVA_ARGS = DEFAULT_PREF.getString("javaArgs", "");
        PREF_SUSTAINED_PERFORMANCE = DEFAULT_PREF.getBoolean("sustainedPerformance", isDevicePowerful);
        PREF_VIRTUAL_MOUSE_START = DEFAULT_PREF.getBoolean("mouse_start", false);
        PREF_USE_ALTERNATE_SURFACE = DEFAULT_PREF.getBoolean("alternate_surface", isDevicePowerful);
        PREF_JAVA_SANDBOX = DEFAULT_PREF.getBoolean("java_sandbox", true);
        PREF_SCALE_FACTOR = DEFAULT_PREF.getInt("resolutionRatio", findBestResolution(ctx, isDevicePowerful))/100f;
        PREF_ENABLE_GYRO = DEFAULT_PREF.getBoolean("enableGyro", false);
        PREF_GYRO_SENSITIVITY = ((float)DEFAULT_PREF.getInt("gyroSensitivity", 100))/100f;
        PREF_GYRO_SAMPLE_RATE = DEFAULT_PREF.getInt("gyroSampleRate", 16);
        PREF_GYRO_SMOOTHING = DEFAULT_PREF.getBoolean("gyroSmoothing", true);
        PREF_GYRO_INVERT_X = DEFAULT_PREF.getBoolean("gyroInvertX", false);
        PREF_GYRO_INVERT_Y = DEFAULT_PREF.getBoolean("gyroInvertY", false);
        PREF_FORCE_VSYNC = DEFAULT_PREF.getBoolean("force_vsync", isDevicePowerful);
        PREF_FORCE_120HZ = DEFAULT_PREF.getBoolean("force_120hz", true);
        PREF_PERF_OVERLAY = DEFAULT_PREF.getBoolean("perf_overlay", false);
        PREF_USE_ANGLE = DEFAULT_PREF.getBoolean("use_angle", false);
        PREF_USE_SYSTEM_ANGLE = DEFAULT_PREF.getBoolean("use_system_angle", false);
        PREF_BUTTON_ALL_CAPS = DEFAULT_PREF.getBoolean("buttonAllCaps", true);
        PREF_DUMP_SHADERS = DEFAULT_PREF.getBoolean("dump_shaders", false);
        PREF_DEADZONE_SCALE = ((float) DEFAULT_PREF.getInt("gamepad_deadzone_scale", 100))/100f;
        PREF_BIG_CORE_AFFINITY = DEFAULT_PREF.getBoolean("bigCoreAffinity", true);
        PREF_ZINK_PREFER_SYSTEM_DRIVER = DEFAULT_PREF.getBoolean("zinkPreferSystemDriver", !hasVulkanDrivers());
        PREF_DOWNLOAD_SOURCE = DEFAULT_PREF.getString("downloadSource", "default");
        PREF_VERIFY_MANIFEST = DEFAULT_PREF.getBoolean("verifyManifest", true);
        PREF_SKIP_NOTIFICATION_PERMISSION_CHECK = DEFAULT_PREF.getBoolean(PREF_KEY_SKIP_NOTIFICATION_CHECK, false);
        PREF_VERIFY_FILES = DEFAULT_PREF.getBoolean("checkGameFiles", true);
        PREF_RAPID_START = DEFAULT_PREF.getBoolean("fastStartupCheck", true);
        PREF_FREEDRENO_SYSMEM = DEFAULT_PREF.getBoolean("freedrenoSysmem", false);
        PREF_TU_DEBUG_NOBIN = DEFAULT_PREF.getBoolean("tuDebugNobin", false);
        PREF_KEYBOARD_AUTOPANNING = DEFAULT_PREF.getBoolean("keyboardAutoPanning", true);
        PREF_MIGRATION_NOTICE = DEFAULT_PREF.getBoolean("migrationNotice", true);
        PREF_ALSOFT_FORCE_OPENSL = DEFAULT_PREF.getBoolean("alsoftForceOpenSL", false);
        PREF_SHOW_MEMORY_WARNING_DIALOG = DEFAULT_PREF.getBoolean("showMemoryWarning", true);
        PREF_BUTTON_TRANSPARENCY = (short) DEFAULT_PREF.getInt("buttonTransparency", 100);
        PREF_UBWC_WORKAROUND = DEFAULT_PREF.getBoolean("ubwcWorkaround", false);
        PREF_DISABLE_BLOCKLIST = false;
        PREF_VULKAN_DRIVER = DEFAULT_PREF.getString("customVulkanDriver", null);

        PREF_LM_FORCE_BACKEND = DEFAULT_PREF.getBoolean(PREF_KEY_LM_FORCE_BACKEND, false);
        String lmBackend = DEFAULT_PREF.getString(PREF_KEY_LM_BACKEND, "auto");
        PREF_LM_BACKEND = (lmBackend == null || lmBackend.trim().isEmpty()) ? "auto" : lmBackend.trim();
        String lmGlVersion = DEFAULT_PREF.getString(PREF_KEY_LM_GL_VERSION, "auto");
        PREF_LM_GL_VERSION = (lmGlVersion == null || lmGlVersion.trim().isEmpty()) ? "auto" : lmGlVersion.trim();
        PREF_LM_DISABLE_MULTIDRAW = DEFAULT_PREF.getBoolean(PREF_KEY_LM_DISABLE_MULTIDRAW, false);
        PREF_LM_FSR1 = DEFAULT_PREF.getBoolean(PREF_KEY_LM_FSR1, false);
        PREF_LM_FSR1_SHARPNESS = Math.max(0, Math.min(100, DEFAULT_PREF.getInt(PREF_KEY_LM_FSR1_SHARPNESS, 25)));
        PREF_LM_GLSL_PRECISION = DEFAULT_PREF.getBoolean(PREF_KEY_LM_GLSL_PRECISION, true);
        PREF_LM_SINGLE_FILE_CACHE = DEFAULT_PREF.getBoolean(PREF_KEY_LM_SINGLE_FILE_CACHE, true);

        String argLwjglLibname = "-Dorg.lwjgl.opengl.libname=";
        for (String arg : JREUtils.parseJavaArguments(PREF_CUSTOM_JAVA_ARGS)) {
            if (arg.startsWith(argLwjglLibname)) {
                // purge arg
                DEFAULT_PREF.edit().putString("javaArgs",
                    PREF_CUSTOM_JAVA_ARGS.replace(arg, "")).apply();
            }
        }
        if(DEFAULT_PREF.contains("defaultRuntime")) {
            PREF_DEFAULT_RUNTIME = DEFAULT_PREF.getString("defaultRuntime","");
        }else{
            if(MultiRTUtils.getRuntimes().isEmpty()) {
                PREF_DEFAULT_RUNTIME = "";
                return;
            }
            PREF_DEFAULT_RUNTIME = MultiRTUtils.getRuntimes().get(0).name;
            LauncherPreferences.DEFAULT_PREF.edit().putString("defaultRuntime",LauncherPreferences.PREF_DEFAULT_RUNTIME).apply();
        }
    }

    private static void migrateGl4esProfilesToLtw() {
        if (DEFAULT_PREF == null || DEFAULT_PREF.getBoolean("v400_gl4es_profile_migrated", false)) return;
        try {
            java.util.List<org.libre.launcher.instances.Instance> all = org.libre.launcher.instances.Instances.loadAllInstances();
            for (org.libre.launcher.instances.Instance inst : all) {
                if (org.libre.launcher.GpuRendererPicker.isRemovedGl4esTag(inst.renderer)) {
                    inst.renderer = org.libre.launcher.game.renderer.def.Renderers.LTW_RENDERER;
                    inst.maybeWrite();
                    Log.i("LauncherPreferences", "Migrated instance '" + inst.name + "' renderer from GL4ES to LTW");
                }
            }
            DEFAULT_PREF.edit().putBoolean("v400_gl4es_profile_migrated", true).apply();
        } catch (Throwable t) {
            Log.w("LauncherPreferences", "Failed to migrate GL4ES profiles to LTW", t);
        }
    }

    /**
     * This functions aims at finding the best default RAM amount,
     * according to the RAM amount of the physical device.
     * Put not enough RAM ? Minecraft will lag and crash.
     * Put too much RAM ?
     * The GC will lag, android won't be able to breathe properly.
     * @param ctx Context needed to get the total memory of the device.
     * @return The best default value found.
     */
    private static int findBestRAMAllocation(Context ctx){
        int deviceRam = Tools.getTotalDeviceMemory(ctx);
        if (deviceRam < 1024) return 296;
        if (deviceRam < 1536) return 448;
        if (deviceRam < 2048) return 656;
        // Limit the max for 32 bits devices more harshly
        if (is32BitsDevice()) return 696;

        if (deviceRam < 3064) return 936;
        if (deviceRam < 4096) return 1144;
        if (deviceRam < 6144) return 1536;
        return 2048; //Default RAM allocation for 64 bits
    }

    /// Find a correct resolution for the device
    ///
    /// Some devices are shipped with a ridiculously high resolution, which can cause performance issues
    /// This function will try to find a resolution that is good enough for the device
    private static int findBestResolution(Context context, boolean isDevicePowerful) {
        DisplayMetrics metrics = context.getResources().getDisplayMetrics();
        int minSide = Math.min(metrics.widthPixels, metrics.heightPixels);
        int targetSide = isDevicePowerful ? 1080 : 720;
        if (minSide <= targetSide) return 100; // No need to scale down

        float ratio = (100f * targetSide / minSide);
        // The value must match the seekbar values
        int increment = context.getResources().getInteger(R.integer.resolution_seekbar_increment);
        return (int) (Math.ceil(ratio / increment) * increment);
    }

    /// Check if the device is considered powerful.
    /// Powerful devices will have some energy saving tweaks enabled by default
    private static boolean isDevicePowerful(Context context) {
        if (SDK_INT < Build.VERSION_CODES.Q) return false;
        if (Tools.getTotalDeviceMemory(context) <= 4096) return false;
        DisplayMetrics metrics = context.getResources().getDisplayMetrics();
        if (Math.min(metrics.widthPixels, metrics.heightPixels) < 1080) return false;
        if (Runtime.getRuntime().availableProcessors() <= 4) return false;
        if (hasAllCoreSameFreq()) return false;
        return true;
    }

    private static boolean hasAllCoreSameFreq() {
        int coreCount = Runtime.getRuntime().availableProcessors();
        try {
            String freq0 = Tools.read("/sys/devices/system/cpu/cpu0/cpufreq/cpuinfo_max_freq");
            String freqX = Tools.read("/sys/devices/system/cpu/cpu" + (coreCount - 1) + "/cpufreq/cpuinfo_max_freq");
            if(freq0.equals(freqX)) return true;
        } catch (IOException e) {
            Log.e("LauncherPreferences", "Failed to read CPU frequencies", e);
        }
        return false;
    }

    /** Check if the device has a display cutout */
    public static boolean hasNotch(Activity activity) {
        if (Build.VERSION.SDK_INT < P) return false;
        try {
            final Rect cutout;
            if(SDK_INT >= Build.VERSION_CODES.S){
                cutout = activity.getWindowManager().getCurrentWindowMetrics().getWindowInsets().getDisplayCutout().getBoundingRects().get(0);
            } else {
                cutout = activity.getWindow().getDecorView().getRootWindowInsets().getDisplayCutout().getBoundingRects().get(0);
            }
            return cutout.width() != 0 || cutout.height() != 0;
        }catch (Exception e){
            Log.i("NOTCH DETECTION", "No notch detected, or the device if in split screen mode");
            return false;
        }
    }

    public static boolean hasVulkanDrivers() {
        return org.libre.launcher.vulkan.driver.BuiltinDriver.deviceHasDriver()
                || !org.libre.launcher.vulkan.DriverManager.getDriverPaths().isEmpty();
    }

    public static void resetLibreMobileDefaults() {
        PREF_LM_FORCE_BACKEND = false;
        PREF_LM_BACKEND = "auto";
        PREF_LM_GL_VERSION = "auto";
        PREF_LM_DISABLE_MULTIDRAW = false;
        PREF_LM_FSR1 = false;
        PREF_LM_FSR1_SHARPNESS = 25;
        PREF_LM_GLSL_PRECISION = true;
        PREF_LM_SINGLE_FILE_CACHE = true;
        if (DEFAULT_PREF != null) {
            DEFAULT_PREF.edit()
                    .putBoolean(PREF_KEY_LM_FORCE_BACKEND, PREF_LM_FORCE_BACKEND)
                    .putString(PREF_KEY_LM_BACKEND, PREF_LM_BACKEND)
                    .putString(PREF_KEY_LM_GL_VERSION, PREF_LM_GL_VERSION)
                    .putBoolean(PREF_KEY_LM_DISABLE_MULTIDRAW, PREF_LM_DISABLE_MULTIDRAW)
                    .putBoolean(PREF_KEY_LM_FSR1, PREF_LM_FSR1)
                    .putInt(PREF_KEY_LM_FSR1_SHARPNESS, PREF_LM_FSR1_SHARPNESS)
                    .putBoolean(PREF_KEY_LM_GLSL_PRECISION, PREF_LM_GLSL_PRECISION)
                    .putBoolean(PREF_KEY_LM_SINGLE_FILE_CACHE, PREF_LM_SINGLE_FILE_CACHE)
                    .apply();
        }
    }

    /**
     * Resolves the CurseForge API key to use: the one the user entered in the experimental
     * settings if they've set one, otherwise the bundled default. Callers that can skip
     * CurseForge entirely should check PREF_DISABLE_CURSEFORGE_API before resolving a key.
     */
    public static String resolveCurseforgeApiKey(Context ctx) {
        if (PREF_CURSEFORGE_API_KEY_OVERRIDE != null) {
            String override = PREF_CURSEFORGE_API_KEY_OVERRIDE.trim();
            if (!override.isEmpty() && !"DUMMY".equalsIgnoreCase(override)) {
                return override;
            }
        }
        if (ctx == null) return "";
        String bundled = ctx.getString(R.string.curseforge_api_key);
        if (bundled == null) return "";
        bundled = bundled.trim();
        return (bundled.isEmpty() || "DUMMY".equalsIgnoreCase(bundled)) ? "" : bundled;
    }

    public static boolean isCurseforgeAvailable() {
        return !PREF_DISABLE_CURSEFORGE_API && !resolveCurseforgeApiKey(Tools.APP_CONTEXT).isEmpty();
    }
}
