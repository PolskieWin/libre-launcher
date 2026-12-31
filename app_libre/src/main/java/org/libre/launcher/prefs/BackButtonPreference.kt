package org.libre.launcher.prefs

import android.content.Context
import android.util.AttributeSet
import androidx.preference.Preference
import org.libre.launcher.R
import org.libre.launcher.extra.ExtraConstants
import org.libre.launcher.extra.ExtraCore

class BackButtonPreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : Preference(context, attrs) {

    init {
        if (title == null) {
            setTitle(R.string.preference_back_title)
        }
        if (icon == null) {
            setIcon(R.drawable.ic_px_arrow_left)
        }
    }

    override fun onClick() {
        ExtraCore.setValue(ExtraConstants.BACK_PREFERENCE, "true")
    }
}
