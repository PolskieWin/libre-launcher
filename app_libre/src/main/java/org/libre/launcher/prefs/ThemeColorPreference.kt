package org.libre.launcher.prefs

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.text.Editable
import android.text.TextWatcher
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.SeekBar
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import com.google.android.material.color.utilities.Hct
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.libre.launcher.R
import org.libre.launcher.utils.M3ExpressiveSlider
import org.libre.launcher.utils.ThemeManager
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Preference that lets the user pick any color to build the launcher theme from.
 * Works on every Android version, unlike wallpaper based dynamic color.
 */
class ThemeColorPreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : Preference(context, attrs) {

    init {
        widgetLayoutResource = R.layout.preference_color_widget
    }

    private fun getColor(): Int = getPersistedInt(ThemeManager.DEFAULT_CUSTOM_COLOR)

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        val swatch = holder.findViewById(R.id.theme_color_swatch)
        swatch?.backgroundTintList = ColorStateList.valueOf(getColor())
    }

    override fun getSummary(): CharSequence = String.format(Locale.ROOT, "#%06X", getColor() and 0xFFFFFF)

    override fun onClick() {
        showDialog()
    }

    private fun save(color: Int) {
        persistInt(color or 0xFF000000.toInt())
        notifyChanged()
    }

    private fun showDialog() {
        val ctx = context
        val content = LayoutInflater.from(ctx).inflate(R.layout.dialog_theme_color, null)
        val previewPrimary = content.findViewById<View>(R.id.theme_color_preview_primary)
        val previewContainer = content.findViewById<View>(R.id.theme_color_preview_container)
        val previewTertiary = content.findViewById<View>(R.id.theme_color_preview_tertiary)
        val hueBar = content.findViewById<SeekBar>(R.id.theme_color_hue)
        val hexEdit = content.findViewById<EditText>(R.id.theme_color_hex)

        val density = ctx.resources.displayMetrics.density
        val rainbow = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, HUE_COLORS).apply {
            cornerRadius = 8f * density
            setSize(-1, (16f * density).toInt())
        }
        hueBar.background = InsetDrawable(
            rainbow,
            (10f * density).toInt(),
            (12f * density).toInt(),
            (10f * density).toInt(),
            (12f * density).toInt()
        )
        M3ExpressiveSlider.apply(hueBar, true)

        val dark = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

        val primaryBg = createRoundedDrawable(density).also { previewPrimary.background = it }
        val containerBg = createRoundedDrawable(density).also { previewContainer.background = it }
        val tertiaryBg = createRoundedDrawable(density).also { previewTertiary.background = it }

        var selected = getColor() or 0xFF000000.toInt()
        var updating = false

        fun refreshPreview() {
            try {
                val hue = ThemeManager.getHue(selected)
                primaryBg.setColor(Hct.from(hue, 36.0, if (dark) 80.0 else 40.0).toInt())
                containerBg.setColor(Hct.from(hue, 36.0, if (dark) 30.0 else 90.0).toInt())
                tertiaryBg.setColor(Hct.from((hue + 60.0) % 360.0, 24.0, if (dark) 80.0 else 40.0).toInt())
            } catch (_: Throwable) {
                primaryBg.setColor(selected)
            }
        }

        val hsv = FloatArray(3)
        Color.colorToHSV(selected, hsv)
        hueBar.progress = hsv[0].roundToInt().coerceIn(0, 359)
        hexEdit.setText(String.format(Locale.ROOT, "#%06X", selected and 0xFFFFFF))
        refreshPreview()

        hueBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                selected = hueToColor(progress)
                updating = true
                hexEdit.setText(String.format(Locale.ROOT, "#%06X", selected and 0xFFFFFF))
                updating = false
                refreshPreview()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {}
            override fun onStopTrackingTouch(seekBar: SeekBar) {}
        })

        hexEdit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}

            override fun afterTextChanged(s: Editable?) {
                if (updating || s == null) return
                val text = s.toString().replace("#", "")
                if (text.length != 6) return
                try {
                    val color = Color.parseColor("#$text") or 0xFF000000.toInt()
                    selected = color
                    val parsed = FloatArray(3)
                    Color.colorToHSV(color, parsed)
                    hueBar.progress = parsed[0].roundToInt().coerceIn(0, 359)
                    refreshPreview()
                } catch (_: IllegalArgumentException) {
                }
            }
        })

        MaterialAlertDialogBuilder(ctx)
            .setTitle(title)
            .setView(content)
            .setPositiveButton(android.R.string.ok) { _, _ -> save(selected) }
            .setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.preference_theme_color_reset) { _, _ ->
                save(ThemeManager.DEFAULT_CUSTOM_COLOR)
            }
            .show()
    }

    companion object {
        private val HUE_COLORS = intArrayOf(
            0xFFFF0000.toInt(),
            0xFFFFFF00.toInt(),
            0xFF00FF00.toInt(),
            0xFF00FFFF.toInt(),
            0xFF0000FF.toInt(),
            0xFFFF00FF.toInt(),
            0xFFFF0000.toInt()
        )

        private fun hueToColor(hue: Int): Int = Color.HSVToColor(floatArrayOf(hue.toFloat(), 1f, 1f))

        private fun createRoundedDrawable(density: Float): GradientDrawable = GradientDrawable().apply {
            cornerRadius = 16f * density
        }
    }
}
