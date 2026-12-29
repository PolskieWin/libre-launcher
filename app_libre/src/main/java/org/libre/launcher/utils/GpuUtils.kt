package org.libre.launcher.utils

import android.content.pm.PackageManager
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.opengl.GLES30
import android.os.Build
import android.os.Build.VERSION.SDK_INT
import android.util.Log
import com.google.gson.JsonParser
import org.libre.launcher.RustManifestParser

object GpuUtils {
    @JvmField
    var GLES_VERSION_PREFIX: String = "OpenGL ES "
    private var info: GLInfo? = null

    private fun getMajorGLVersion(versionString: String): Int {
        val trimmed = if (versionString.startsWith(GLES_VERSION_PREFIX)) {
            versionString.substring(GLES_VERSION_PREFIX.length)
        } else {
            versionString
        }
        val firstDot = trimmed.indexOf('.')
        return trimmed.substring(0, firstDot).trim().toInt()
    }

    private fun queryInfo(contextGLVersion: Int, forcedMsaa: Boolean): GLInfo {
        val vendor = GLES20.glGetString(GLES20.GL_VENDOR) ?: "<Unknown>"
        val renderer = GLES20.glGetString(GLES20.GL_RENDERER) ?: "<Unknown>"
        val versionString = GLES20.glGetString(GLES30.GL_VERSION) ?: ""
        if (RustManifestParser.isAvailable()) {
            try {
                val json = RustManifestParser.classifyGpuJson(vendor, renderer, versionString, contextGLVersion)
                val obj = JsonParser.parseString(json).asJsonObject
                val major = obj.get("gles_major_version").asInt
                return GLInfo(
                    vendor = vendor,
                    renderer = renderer,
                    glesMajorVersion = major,
                    forcedMsaa = forcedMsaa,
                    adrenoCached = null,
                    adreno500LowerCached = null,
                    armCached = null,
                )
            } catch (e: Exception) {
                Log.w("GLInfoUtils", "Rust GPU classification failed, using fallback", e)
            }
        }
        var version = 2
        try {
            version = getMajorGLVersion(versionString)
        } catch (e: Exception) {
            Log.w("GLInfoUtils", "Failed to parse GL version number, falling back to 2", e)
        }
        version = minOf(version, contextGLVersion)
        return GLInfo(vendor, renderer, version, forcedMsaa)
    }

    private fun initDummyInfo() {
        Log.e("GLInfoUtils", "An error happened during info query. Will use dummy info. This should be investigated.")
        info = GLInfo("<Unknown>", "<Unknown>", 2, false)
    }

    private fun tryCreateContext(eglDisplay: EGLDisplay, config: EGLConfig, majorVersion: Int): EGLContext? {
        val attrs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, majorVersion, EGL14.EGL_NONE)
        val context = EGL14.eglCreateContext(eglDisplay, config, EGL14.EGL_NO_CONTEXT, attrs, 0)
        if (context == null || EGL14.EGL_NO_CONTEXT == context) {
            Log.e("GLInfoUtils", "Failed to create a context with major version $majorVersion")
            return null
        }
        return context
    }

    private fun tryMakeCurrent(
        eglDisplay: EGLDisplay,
        config: EGLConfig,
        surface: EGLSurface,
        majorVersion: Int,
    ): EGLContext? {
        val context = tryCreateContext(eglDisplay, config, majorVersion) ?: return null
        if (!EGL14.eglMakeCurrent(eglDisplay, surface, surface, context)) {
            Log.i("GLInfoUtils", "Failed to make context GL version $majorVersion current")
            EGL14.eglDestroyContext(eglDisplay, context)
            return null
        }
        return context
    }

    private fun isMSAAConfig(eglDisplay: EGLDisplay, eglConfig: EGLConfig): Boolean {
        val sampleBuffers = intArrayOf(0)
        EGL14.eglGetConfigAttrib(eglDisplay, eglConfig, EGL14.EGL_SAMPLE_BUFFERS, sampleBuffers, 0)
        return sampleBuffers[0] != 0
    }

    private fun initAndQueryInfo(): Boolean {
        val eglVersion = IntArray(2)
        val eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (eglDisplay == EGL14.EGL_NO_DISPLAY || !EGL14.eglInitialize(eglDisplay, eglVersion, 0, eglVersion, 1)) {
            return false
        }
        val eglAttributes = intArrayOf(
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_DEPTH_SIZE, 24,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_NONE,
        )
        val config = arrayOfNulls<EGLConfig>(1)
        val numConfigs = intArrayOf(0)
        if (!EGL14.eglChooseConfig(eglDisplay, eglAttributes, 0, config, 0, 1, numConfigs, 0) || numConfigs[0] == 0) {
            EGL14.eglTerminate(eglDisplay)
            Log.e("GLInfoUtils", "Failed to choose an EGL config")
            return false
        }
        val selectedConfig = config[0] ?: run {
            EGL14.eglTerminate(eglDisplay)
            return false
        }
        val forcedMsaa = isMSAAConfig(eglDisplay, selectedConfig)

        val pbufferAttrs = intArrayOf(EGL14.EGL_WIDTH, 16, EGL14.EGL_HEIGHT, 16, EGL14.EGL_NONE)
        val surface = EGL14.eglCreatePbufferSurface(eglDisplay, selectedConfig, pbufferAttrs, 0)
        if (surface == null || surface == EGL14.EGL_NO_SURFACE) {
            Log.e("GLInfoUtils", "Failed to create pbuffer surface")
            EGL14.eglTerminate(eglDisplay)
            return false
        }

        var context: EGLContext? = null
        try {
            var contextGLVersion = 3
            context = tryMakeCurrent(eglDisplay, selectedConfig, surface, contextGLVersion)
            if (context == null) {
                contextGLVersion = 2
                context = tryMakeCurrent(eglDisplay, selectedConfig, surface, contextGLVersion)
            }
            if (context == null) {
                Log.e("GLInfoUtils", "Failed to create and make context current")
                return false
            }

            info = queryInfo(contextGLVersion, forcedMsaa)
            return true
        } finally {
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (context != null) {
                EGL14.eglDestroyContext(eglDisplay, context)
            }
            EGL14.eglDestroySurface(eglDisplay, surface)
            EGL14.eglTerminate(eglDisplay)
        }
    }

    @JvmStatic
    fun checkVulkanSupport(packageManager: PackageManager): Boolean {
        if (SDK_INT >= Build.VERSION_CODES.N) {
            return packageManager.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_LEVEL) &&
                packageManager.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_VERSION)
        }
        return false
    }

    @JvmStatic
    fun checkChromebook(packageManager: PackageManager): Boolean =
        packageManager.hasSystemFeature("org.chromium.arc") ||
            packageManager.hasSystemFeature("org.chromium.arc.device_management") ||
            (Build.MODEL != null && Build.MODEL.startsWith("sdk_gpc_"))

    @JvmStatic
    fun getGlInfo(): GLInfo {
        info?.let { return it }
        Log.i("GLInfoUtils", "Querying graphics device info...")
        val ok = try {
            initAndQueryInfo()
        } catch (e: Throwable) {
            Log.e("GLInfoUtils", "Throwable when trying to initialize GL info", e)
            false
        }
        if (!ok) initDummyInfo()
        return info!!
    }

    class GLInfo @JvmOverloads internal constructor(
        @JvmField val vendor: String,
        @JvmField val renderer: String,
        @JvmField val glesMajorVersion: Int,
        @JvmField val forcedMsaa: Boolean,
        private val adrenoCached: Boolean? = null,
        private val adreno500LowerCached: Boolean? = null,
        private val armCached: Boolean? = null,
    ) {
        @JvmField
        val adrenoModel: Int? = ADRENO_MODEL_REGEX.find(renderer)
            ?.groupValues
            ?.getOrNull(1)
            ?.toIntOrNull()

        fun isAdreno(): Boolean {
            if (adrenoCached != null) return adrenoCached
            val r = renderer.lowercase()
            val v = vendor.lowercase()
            return r.contains("adreno")
                || v.contains("qualcomm")
                || r.contains("turnip")
                || r.contains("freedreno")
        }

        fun isAdreno500Lower(): Boolean {
            if (adreno500LowerCached != null) return adreno500LowerCached
            if (!isAdreno()) return false
            val model = adrenoModel ?: return false
            return model < 600
        }

        fun isArm(): Boolean =
            armCached ?: ((renderer.contains("Mali", ignoreCase = true)
                || renderer.contains("Immortalis", ignoreCase = true))
                && vendor.contains("ARM", ignoreCase = true))

        companion object {
            private val ADRENO_MODEL_REGEX = Regex("""Adreno(?:\s*\(TM\))?\s*(\d{3,4})""", RegexOption.IGNORE_CASE)
        }
    }
}
