package org.libre.launcher

import android.content.Context
import android.os.Build
import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.libre.launcher.Tools
import org.libre.launcher.game.renderer.def.Renderers
import org.libre.launcher.game.renderer.impl.MesaRenderSpec
import org.libre.launcher.mobileglues.settings.DirectMgStorage
import org.libre.launcher.mobileglues.settings.MGConfig
import org.libre.launcher.mobileglues.settings.MGConfigCodec
import org.libre.launcher.mobileglues.settings.NoErrorConfig
import org.libre.launcher.prefs.LauncherPreferences
import org.libre.launcher.utils.GpuUtils
import java.io.File

/**
 * Automatic GPU vendor/model renderer selector and migration helper (v4.00).
 * Runs on first boot when no renderer was manually chosen so MediaTek/Mali,
 * Exynos/Xclipse, and PowerVR devices default to LTW instead of stalling.
 */
object GpuRendererPicker {
    private const val TAG = "GpuRendererPicker"
    private const val PREF_MALI_MG_SAFETY_APPLIED = "v400_mali_mg_safety_applied"

    const val RENDERER_LTW = Renderers.LTW_RENDERER
    const val RENDERER_LIBREMOBILE = Renderers.LIBRE_MOBILE_RENDERER
    const val RENDERER_MOBILEGLUES = Renderers.MOBILEGLUES_RENDERER

    private fun resolveGpuString(glRenderer: String?): String {
        if (!glRenderer.isNullOrBlank()) return glRenderer
        return try {
            GpuUtils.getGlInfo().renderer ?: ""
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to query GL_RENDERER, falling back to SoC/hardware", t)
            ""
        }
    }

    @JvmStatic
    @JvmOverloads
    fun isMaliDevice(glRenderer: String? = null): Boolean {
        val gpu = resolveGpuString(glRenderer).lowercase()
        val hw = (Build.HARDWARE ?: "").lowercase()
        val soc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (Build.SOC_MODEL ?: "").lowercase()
        } else ""
        if (gpu.contains("adreno")) return false
        return gpu.contains("mali")
            || gpu.contains("immortalis")
            || hw.startsWith("mt")
            || soc.startsWith("mt")
    }

    @JvmStatic
    fun isRemovedGl4esTag(tag: String?): Boolean {
        if (tag == null) return false
        return when (tag.lowercase()) {
            Renderers.GL4ES_RENDERER,
            "opengles2_4",
            "opengles2_5",
            "gl4es",
            "holy_gl4es" -> true
            else -> false
        }
    }

    @JvmStatic
    @JvmOverloads
    fun pickBestDefault(glRenderer: String? = null, hasVulkan: Boolean? = null): String {
        val gpu = resolveGpuString(glRenderer).lowercase()
        val hw = (Build.HARDWARE ?: "").lowercase()
        val soc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (Build.SOC_MODEL ?: "").lowercase()
        } else ""

        val nativeDir = Tools.NATIVE_LIB_DIR
        val hasMesa = if (Tools.APP_CONTEXT != null) {
            MesaRenderSpec.hasMesaInstalled(Tools.APP_CONTEXT)
        } else {
            nativeDir != null && File(nativeDir, "libEGL_mesa.so").exists()
        }
        val hasMobileGlues = nativeDir != null && File(nativeDir, "libmobileglues.so").exists()
        val hasLtw = nativeDir != null && File(nativeDir, "libltw.so").exists()
        val hasGl4es = nativeDir != null && File(nativeDir, "libgl4es_114.so").exists()
        val vulkanSupported = hasVulkan
            ?: Tools.APP_CONTEXT?.packageManager?.let { GpuUtils.checkVulkanSupport(it) }
            ?: false
        val isAdreno500Lower = try {
            GpuUtils.getGlInfo().isAdreno500Lower()
        } catch (_: Throwable) {
            false
        }

        // 1. MediaTek / Mali, Exynos / Xclipse, PowerVR -> LTW (avoids ~8 FPS Mali bug)
        if (gpu.contains("mali") || gpu.contains("immortalis") || gpu.contains("powervr")
            || gpu.contains("xclipse") || hw.startsWith("mt") || soc.startsWith("mt")
        ) {
            return if (hasLtw) RENDERER_LTW else if (hasMobileGlues) RENDERER_MOBILEGLUES else RENDERER_LTW
        }

        // 2. Snapdragon / Adreno -> LibreMobile (Turnip Vulkan) when Vulkan + (Mesa or MobileGlues) exist
        if (gpu.contains("adreno") || hw.contains("qcom")
            || soc.startsWith("sm") || soc.startsWith("sdm") || soc.startsWith("qcs")
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && !isAdreno500Lower
                && vulkanSupported && (hasMesa || hasMobileGlues)
            ) {
                return RENDERER_LIBREMOBILE
            }
            if (hasLtw) {
                return RENDERER_LTW
            }
            if (hasMobileGlues) {
                return RENDERER_MOBILEGLUES
            }
            return if (!LauncherPreferences.isStrippedMode() && hasGl4es) {
                Renderers.GL4ES_RENDERER
            } else {
                RENDERER_LTW
            }
        }

        // 3. Safe universal default for unknown GPUs
        return if (hasLtw) RENDERER_LTW else if (hasMobileGlues) RENDERER_MOBILEGLUES else RENDERER_LTW
    }

    /**
     * MobileGlues Mali Safety: when a Mali user manually picks MobileGlues, auto-enable
     * "Ignore shader/program error" (enableNoError = 2) and default Vulkan backend to
     * System Vulkan Driver so Minecraft 26.3+ does not stall.
     */
    @JvmStatic
    fun applyMobileGluesMaliSafety(context: Context?) {
        if (!isMaliDevice()) return
        val prefs = LauncherPreferences.DEFAULT_PREF
        if (prefs != null && prefs.getBoolean(PREF_MALI_MG_SAFETY_APPLIED, false)) {
            return
        }

        LauncherPreferences.PREF_ZINK_PREFER_SYSTEM_DRIVER = true
        prefs?.edit()?.putBoolean("zinkPreferSystemDriver", true)?.apply()

        val dataDir = Tools.DIR_DATA ?: context?.filesDir?.parent ?: return
        val mgDir = File(dataDir, "MobileGlues")
        val storage = DirectMgStorage(mgDir)
        try {
            val root: JsonObject = if (storage.configExists()) {
                JsonParser.parseString(storage.readConfig()).asJsonObject.apply {
                    val currentNoError = get("enableNoError")?.takeIf { it.isJsonPrimitive }
                        ?.let { runCatching { it.asInt }.getOrNull() }
                    if (currentNoError == null || currentNoError <= NoErrorConfig.DoNotIgnore.wire) {
                        addProperty("enableNoError", NoErrorConfig.IgnoreShaderProgram.wire)
                    }
                    if (!has("enableExtTimerQuery")) {
                        addProperty("enableExtTimerQuery", 0)
                    }
                }
            } else {
                MGConfigCodec.encode(
                    MGConfig.Default.copy(
                        noError = NoErrorConfig.IgnoreShaderProgram,
                        extTimerQuery = false
                    ),
                    null
                )
            }
            storage.writeConfig(Gson().toJson(root))
            prefs?.edit()?.putBoolean(PREF_MALI_MG_SAFETY_APPLIED, true)?.apply()
            Log.i(TAG, "Applied MobileGlues Mali safety defaults (IgnoreShaderProgram + System Vulkan)")
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to persist MobileGlues Mali safety config", t)
        }
    }
}
