package org.libre.launcher.utils

import android.content.Context
import android.graphics.Color
import android.view.View
import androidx.annotation.AttrRes
import androidx.annotation.ColorInt
import com.google.android.material.color.MaterialColors

/**
 * Resolves Material 3 color roles from the current theme so custom views follow
 * light/dark mode and Material You dynamic colors.
 */
object ThemeColors {
    @JvmStatic
    @ColorInt
    fun get(context: Context, @AttrRes attr: Int): Int =
        MaterialColors.getColor(context, attr, Color.MAGENTA)

    @JvmStatic
    @ColorInt
    fun get(view: View, @AttrRes attr: Int): Int =
        MaterialColors.getColor(view, attr, Color.MAGENTA)

    @JvmStatic
    @ColorInt
    fun surface(context: Context): Int =
        get(context, com.google.android.material.R.attr.colorSurface)

    @JvmStatic
    @ColorInt
    fun surfaceContainer(context: Context): Int =
        get(context, com.google.android.material.R.attr.colorSurfaceContainer)

    @JvmStatic
    @ColorInt
    fun surfaceContainerHigh(context: Context): Int =
        get(context, com.google.android.material.R.attr.colorSurfaceContainerHigh)

    @JvmStatic
    @ColorInt
    fun primary(context: Context): Int =
        get(context, androidx.appcompat.R.attr.colorPrimary)

    @JvmStatic
    @ColorInt
    fun error(context: Context): Int =
        get(context, androidx.appcompat.R.attr.colorError)

    @JvmStatic
    @ColorInt
    fun onSurface(context: Context): Int =
        get(context, com.google.android.material.R.attr.colorOnSurface)
}
