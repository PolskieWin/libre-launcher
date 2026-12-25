package org.libre.launcher.home

import android.content.Context
import androidx.preference.PreferenceManager

/** The look of the tiles, edited in Launcher appearance. */
object HomeTileStyle {
    /** Opacity of the tile background in percent, 0 to 100. */
    const val PREF_OPACITY = "home_tile_opacity"

    /** Shows a blurred copy of the wallpaper behind the tile background. */
    const val PREF_BLUR = "home_tile_blur"

    /** Lets the home screen scroll so there is no end to the tiles that can be added. */
    const val PREF_INFINITE = "home_tiles_infinite"

    @JvmStatic
    fun isInfinite(context: Context): Boolean =
        PreferenceManager.getDefaultSharedPreferences(context).getBoolean(PREF_INFINITE, false)

    @JvmStatic
    fun getOpacity(context: Context): Int =
        PreferenceManager.getDefaultSharedPreferences(context).getInt(PREF_OPACITY, 100).coerceIn(0, 100)

    @JvmStatic
    fun isFrosted(context: Context): Boolean =
        PreferenceManager.getDefaultSharedPreferences(context).getBoolean(PREF_BLUR, false)
}
