package org.libre.launcher.utils

import android.util.Log
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import org.libre.launcher.RustManifestParser

object GameOptionsUtils {
    private val gson = Gson()
    private val mapType = object : TypeToken<Map<String, String>>() {}.type

    @JvmStatic
    fun parseIntDefault(value: String?, defaultValue: Int): Int {
        if (value == null) return defaultValue
        return try {
            value.toInt()
        } catch (_: NumberFormatException) {
            defaultValue
        }
    }

    private fun fixDeathCloud() {
        val info = GpuUtils.getGlInfo()
        if (!info.isArm()) return
        val cloudRange = parseIntDefault(MCOptionUtils.get("cloudRange"), 128)
        if (cloudRange <= 64) return
        MCOptionUtils.set("cloudRange", "64")
    }

    private fun disableNarrator() {
        if (parseIntDefault(MCOptionUtils.get("narrator"), 0) == 0) return
        MCOptionUtils.set("narrator", "0")
    }

    private fun disableFullscreen() {
        val fullscreen = MCOptionUtils.get("fullscreen") ?: return
        if (fullscreen == "true" || fullscreen == "off") MCOptionUtils.set("fullscreen", "false")
        else if (fullscreen == "1") MCOptionUtils.set("fullscreen", "0")
    }

    private fun fixDebugScale() {
        var guiScale = MCOptionUtils.get("guiScale")
        if (guiScale == null || guiScale == "0" || guiScale == "1") {
            guiScale = "4"
            MCOptionUtils.set("guiScale", guiScale)
        }
        MCOptionUtils.set("debugGuiScale", guiScale)
        MCOptionUtils.set("debugScale", guiScale)
    }

    @JvmStatic
    fun fixOptions(isLtw: Boolean) {
        try {
            MCOptionUtils.load()
        } catch (e: Exception) {
            Log.e("Tools", "Failed to load config", e)
        }

        if (RustManifestParser.isAvailable()) {
            val isArm = if (isLtw) GpuUtils.getGlInfo().isArm() else false
            try {
                val fixedJson = RustManifestParser.fixMcOptionsJson(
                    gson.toJson(MCOptionUtils.snapshot()),
                    isLtw,
                    isArm,
                )
                val fixed = gson.fromJson<Map<String, String>>(fixedJson, mapType)
                if (fixed != null) {
                    MCOptionUtils.replaceAll(fixed)
                }
            } catch (e: Exception) {
                Log.w("Tools", "Rust fixMcOptionsJson failed, using fallback", e)
                applyFallback(isLtw)
            }
        } else {
            applyFallback(isLtw)
        }

        try {
            MCOptionUtils.save()
        } catch (e: Exception) {
            Log.e("Tools", "Failed to save config", e)
        }
    }

    private fun applyFallback(isLtw: Boolean) {
        if (isLtw) fixDeathCloud()
        disableFullscreen()
        disableNarrator()
        fixDebugScale()
    }
}
