package org.libre.launcher.widgets

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import androidx.preference.PreferenceManager
import com.google.android.material.color.utilities.Hct
import org.libre.launcher.R
import org.libre.launcher.utils.ThemeManager

/** Resolves Material 3 tonal widget palettes synchronized with the active launcher theme. */
internal object WidgetTheme {

    data class Palette(
        val cardBg: Int,
        val cardStroke: Int,
        val pillBg: Int,
        val avatarBg: Int,
        val btnBg: Int,
        val btnFg: Int,
        val textPrimary: Int,
        val textSecondary: Int,
        val accent: Int,
    )

    fun resolve(context: Context): Palette {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val source = prefs.getString(ThemeManager.PREF_COLOR_SOURCE, ThemeManager.SOURCE_DYNAMIC)
            ?: ThemeManager.SOURCE_DYNAMIC
        val mode = prefs.getString(ThemeManager.PREF_THEME_MODE, "system") ?: "system"
        val isDark = when (mode) {
            "dark" -> true
            "light" -> false
            else -> (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
        }

        return when (source) {
            ThemeManager.SOURCE_DYNAMIC -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    Palette(
                        cardBg = ContextCompat.getColor(context, R.color.widget_card_bg),
                        cardStroke = ContextCompat.getColor(context, R.color.widget_card_stroke),
                        pillBg = ContextCompat.getColor(context, R.color.widget_pill_bg),
                        avatarBg = ContextCompat.getColor(context, R.color.widget_avatar_bg),
                        btnBg = ContextCompat.getColor(context, R.color.widget_btn_bg),
                        btnFg = ContextCompat.getColor(context, R.color.widget_btn_icon),
                        textPrimary = ContextCompat.getColor(context, R.color.widget_text_primary),
                        textSecondary = ContextCompat.getColor(context, R.color.widget_text_secondary),
                        accent = ContextCompat.getColor(context, R.color.widget_accent),
                    )
                } else {
                    copper(isDark)
                }
            }
            ThemeManager.SOURCE_AMETHYST -> amethyst(isDark)
            ThemeManager.SOURCE_BASALT -> basalt(isDark)
            ThemeManager.SOURCE_LAPIS -> lapis(isDark)
            ThemeManager.SOURCE_CUSTOM -> custom(
                prefs.getInt(ThemeManager.PREF_CUSTOM_COLOR, ThemeManager.DEFAULT_CUSTOM_COLOR),
                isDark,
            )
            else -> copper(isDark)
        }
    }

    private fun copper(isDark: Boolean): Palette = if (isDark) {
        Palette(
            cardBg = 0xFF1F1711.toInt(),
            cardStroke = 0xFF4A3525.toInt(),
            pillBg = 0xFF33251B.toInt(),
            avatarBg = 0xFF2E2219.toInt(),
            btnBg = 0xFFFFB870.toInt(),
            btnFg = 0xFF4A2800.toInt(),
            textPrimary = 0xFFF7E4D5.toInt(),
            textSecondary = 0xFFC5B1A3.toInt(),
            accent = 0xFFFFB870.toInt(),
        )
    } else {
        Palette(
            cardBg = 0xFFFFF1E9.toInt(),
            cardStroke = 0xFFD8C4B6.toInt(),
            pillBg = 0xFFF4DFD0.toInt(),
            avatarBg = 0xFFF4DFD0.toInt(),
            btnBg = 0xFF855426.toInt(),
            btnFg = 0xFFFFF7F4.toInt(),
            textPrimary = 0xFF3C3026.toInt(),
            textSecondary = 0xFF6B5C51.toInt(),
            accent = 0xFF855426.toInt(),
        )
    }

    private fun amethyst(isDark: Boolean): Palette = if (isDark) {
        Palette(
            cardBg = 0xFF1D1624.toInt(),
            cardStroke = 0xFF49395E.toInt(),
            pillBg = 0xFF2F243C.toInt(),
            avatarBg = 0xFF2D223A.toInt(),
            btnBg = 0xFFD7B8FF.toInt(),
            btnFg = 0xFF421B73.toInt(),
            textPrimary = 0xFFEFE3FF.toInt(),
            textSecondary = 0xFFC7B6DC.toInt(),
            accent = 0xFFD7B8FF.toInt(),
        )
    } else {
        Palette(
            cardBg = 0xFFF8F0FF.toInt(),
            cardStroke = 0xFFD3C3E6.toInt(),
            pillBg = 0xFFEEDDFD.toInt(),
            avatarBg = 0xFFE8D5FF.toInt(),
            btnBg = 0xFF6F42A8.toInt(),
            btnFg = 0xFFFDF7FF.toInt(),
            textPrimary = 0xFF2C2038.toInt(),
            textSecondary = 0xFF625372.toInt(),
            accent = 0xFF6F42A8.toInt(),
        )
    }

    private fun basalt(isDark: Boolean): Palette = if (isDark) {
        Palette(
            cardBg = 0xFF171A1E.toInt(),
            cardStroke = 0xFF3A424B.toInt(),
            pillBg = 0xFF262B30.toInt(),
            avatarBg = 0xFF24292E.toInt(),
            btnBg = 0xFFBCC7D4.toInt(),
            btnFg = 0xFF212830.toInt(),
            textPrimary = 0xFFE3EBF3.toInt(),
            textSecondary = 0xFFAAB4BF.toInt(),
            accent = 0xFFE0A986.toInt(),
        )
    } else {
        Palette(
            cardBg = 0xFFF2F5F8.toInt(),
            cardStroke = 0xFFC9D2DB.toInt(),
            pillBg = 0xFFE0E4E8.toInt(),
            avatarBg = 0xFFD7DFE7.toInt(),
            btnBg = 0xFF464E56.toInt(),
            btnFg = 0xFFF7F9FB.toInt(),
            textPrimary = 0xFF1C2228.toInt(),
            textSecondary = 0xFF545D66.toInt(),
            accent = 0xFF8A5A3C.toInt(),
        )
    }

    private fun lapis(isDark: Boolean): Palette = if (isDark) {
        Palette(
            cardBg = 0xFF121824.toInt(),
            cardStroke = 0xFF324368.toInt(),
            pillBg = 0xFF202B40.toInt(),
            avatarBg = 0xFF1E293D.toInt(),
            btnBg = 0xFFA9C4FF.toInt(),
            btnFg = 0xFF072B73.toInt(),
            textPrimary = 0xFFDCE7FF.toInt(),
            textSecondary = 0xFFAAB7D6.toInt(),
            accent = 0xFFA9C4FF.toInt(),
        )
    } else {
        Palette(
            cardBg = 0xFFF2F6FF.toInt(),
            cardStroke = 0xFFC4D1ED.toInt(),
            pillBg = 0xFFDCE4F9.toInt(),
            avatarBg = 0xFFD7E3FF.toInt(),
            btnBg = 0xFF2554B8.toInt(),
            btnFg = 0xFFF7FAFF.toInt(),
            textPrimary = 0xFF14213D.toInt(),
            textSecondary = 0xFF4E5E82.toInt(),
            accent = 0xFF2554B8.toInt(),
        )
    }

    private fun custom(seedColor: Int, isDark: Boolean): Palette {
        val hue = Hct.fromInt(seedColor).hue
        return if (isDark) {
            Palette(
                cardBg = Hct.from(hue, 14.0, 12.0).toInt(),
                cardStroke = Hct.from(hue, 18.0, 28.0).toInt(),
                pillBg = Hct.from(hue, 16.0, 20.0).toInt(),
                avatarBg = Hct.from(hue, 20.0, 19.0).toInt(),
                btnBg = Hct.from(hue, 48.0, 80.0).toInt(),
                btnFg = Hct.from(hue, 48.0, 20.0).toInt(),
                textPrimary = Hct.from(hue, 14.0, 92.0).toInt(),
                textSecondary = Hct.from(hue, 16.0, 72.0).toInt(),
                accent = Hct.from(hue, 48.0, 80.0).toInt(),
            )
        } else {
            Palette(
                cardBg = Hct.from(hue, 16.0, 95.0).toInt(),
                cardStroke = Hct.from(hue, 16.0, 82.0).toInt(),
                pillBg = Hct.from(hue, 18.0, 89.0).toInt(),
                avatarBg = Hct.from(hue, 20.0, 88.0).toInt(),
                btnBg = Hct.from(hue, 48.0, 38.0).toInt(),
                btnFg = Hct.from(hue, 24.0, 98.0).toInt(),
                textPrimary = Hct.from(hue, 16.0, 18.0).toInt(),
                textSecondary = Hct.from(hue, 14.0, 38.0).toInt(),
                accent = Hct.from(hue, 48.0, 38.0).toInt(),
            )
        }
    }

    fun applyChrome(views: RemoteViews, palette: Palette) {
        views.setInt(R.id.widget_card_bg_fill, "setColorFilter", palette.cardBg)
        views.setInt(R.id.widget_card_bg_stroke, "setColorFilter", palette.cardStroke)
    }

    /** Produces a rounded bitmap with nearest-neighbor scaling for crisp pixel-art skins/icons. */
    fun roundedBitmap(source: Bitmap, targetSizePx: Int, radiusPx: Float, pixelArt: Boolean): Bitmap {
        val out = Bitmap.createBitmap(targetSizePx, targetSizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            isFilterBitmap = !pixelArt
            shader = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                val matrix = Matrix()
                matrix.setScale(
                    targetSizePx.toFloat() / source.width.coerceAtLeast(1),
                    targetSizePx.toFloat() / source.height.coerceAtLeast(1),
                )
                setLocalMatrix(matrix)
            }
        }
        val rect = RectF(0f, 0f, targetSizePx.toFloat(), targetSizePx.toFloat())
        canvas.drawRoundRect(rect, radiusPx, radiusPx, paint)
        return out
    }
}
