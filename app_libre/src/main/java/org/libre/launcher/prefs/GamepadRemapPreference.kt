package org.libre.launcher.prefs

import android.content.Context
import android.util.AttributeSet
import android.widget.Toast
import androidx.preference.Preference
import fr.spse.gamepad_remapper.Remapper
import org.libre.launcher.R

class GamepadRemapPreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : Preference(context, attrs) {

    init {
        setOnPreferenceClickListener {
            Remapper.wipePreferences(context)
            Toast.makeText(context, R.string.preference_controller_map_wiped, Toast.LENGTH_SHORT).show()
            true
        }
    }
}
