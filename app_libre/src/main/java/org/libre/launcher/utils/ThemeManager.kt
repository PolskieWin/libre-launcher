package org.libre.launcher.utils

import android.app.Activity
import android.app.Application
import android.content.pm.ActivityInfo
import android.os.Build
import android.os.Bundle
import androidx.appcompat.app.AppCompatDelegate
import androidx.preference.PreferenceManager
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.utilities.Hct
import org.libre.launcher.R
import kotlin.math.roundToInt

/**
 * Applies the user's theme mode (system / light / dark) and color source.
 * Custom palettes use pre-generated theme overlays spaced every 10 degrees of HCT hue.
 */
object ThemeManager {
    const val PREF_THEME_MODE = "theme_mode"
    const val PREF_COLOR_SOURCE = "color_source"
    const val PREF_CUSTOM_COLOR = "theme_custom_color"
    const val PREF_FORCE_LANDSCAPE = "force_landscape"

    /** The launcher opens in landscape until the user turns this off. */
    const val DEFAULT_FORCE_LANDSCAPE = true

    const val SOURCE_DYNAMIC = "dynamic"
    const val SOURCE_DEFAULT = "default"
    const val SOURCE_AMETHYST = "amethyst"
    const val SOURCE_BASALT = "basalt"
    const val SOURCE_LAPIS = "lapis"
    const val SOURCE_CUSTOM = "custom"

    const val DEFAULT_CUSTOM_COLOR = 0xFFB87333.toInt()
    private const val HUE_STEP = 10

    /** Call once from Application#onCreate. */
    @JvmStatic
    fun init(application: Application) {
        val preferences = PreferenceManager.getDefaultSharedPreferences(application)
        applyThemeMode(preferences.getString(PREF_THEME_MODE, "system"))
        application.registerActivityLifecycleCallbacks(ColorCallbacks())
    }

    @JvmStatic
    fun applyThemeMode(mode: String?) {
        val nightMode = when (mode) {
            "light" -> AppCompatDelegate.MODE_NIGHT_NO
            "dark" -> AppCompatDelegate.MODE_NIGHT_YES
            else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
        AppCompatDelegate.setDefaultNightMode(nightMode)
    }

    @JvmStatic
    fun getHue(color: Int): Double = Hct.fromInt(color).hue

    @JvmStatic
    fun applyColors(activity: Activity) {
        val preferences = PreferenceManager.getDefaultSharedPreferences(activity)
        when (preferences.getString(PREF_COLOR_SOURCE, SOURCE_DYNAMIC)) {
            SOURCE_DYNAMIC -> {
                if (DynamicColors.isDynamicColorAvailable()) {
                    DynamicColors.applyToActivityIfAvailable(activity)
                }
            }
            SOURCE_AMETHYST -> activity.theme.applyStyle(R.style.ThemeOverlay_Libre_Amethyst, true)
            SOURCE_BASALT -> activity.theme.applyStyle(R.style.ThemeOverlay_Libre_Basalt, true)
            SOURCE_LAPIS -> activity.theme.applyStyle(R.style.ThemeOverlay_Libre_Lapis, true)
            SOURCE_CUSTOM -> {
                val color = preferences.getInt(PREF_CUSTOM_COLOR, DEFAULT_CUSTOM_COLOR)
                val overlay = getOverlayForColor(activity, color)
                if (overlay != 0) activity.theme.applyStyle(overlay, true)
            }
        }
    }

    @JvmStatic
    fun applyForcedOrientation(activity: Activity) {
        val force = PreferenceManager.getDefaultSharedPreferences(activity)
            .getBoolean(PREF_FORCE_LANDSCAPE, DEFAULT_FORCE_LANDSCAPE)
        if (force) activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }

    private fun getOverlayForColor(activity: Activity, color: Int): Int {
        val count = 360 / HUE_STEP
        val index = (getHue(color) / HUE_STEP).roundToInt() % count
        val overlays = activity.resources.obtainTypedArray(R.array.theme_hue_overlays)
        return try {
            overlays.getResourceId(index, 0)
        } finally {
            overlays.recycle()
        }
    }

    private class ColorCallbacks : Application.ActivityLifecycleCallbacks {
        override fun onActivityPreCreated(activity: Activity, savedInstanceState: Bundle?) {
            applyColors(activity)
            AnimationManager.applyToActivity(activity)
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                applyColors(activity)
                AnimationManager.applyToActivity(activity)
            }
        }

        override fun onActivityStarted(activity: Activity) {}
        override fun onActivityResumed(activity: Activity) {}
        override fun onActivityPaused(activity: Activity) {}
        override fun onActivityStopped(activity: Activity) {}
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
        override fun onActivityDestroyed(activity: Activity) {}
    }
}
