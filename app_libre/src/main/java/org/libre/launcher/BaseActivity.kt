package org.libre.launcher

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import org.libre.launcher.prefs.LauncherPreferences.PREF_IGNORE_NOTCH
import org.libre.launcher.utils.LocaleUtils
import org.libre.launcher.utils.ThemeManager

abstract class BaseActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleUtils.setLocale(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        LocaleUtils.setLocale(this)
        ThemeManager.applyForcedOrientation(this)
        Tools.setInsetsMode(this, setFullscreen(), shouldIgnoreNotch())
        Tools.getDisplayMetrics(this)
    }

    /** @return Whether the activity should be set as a fullscreen one */
    open fun setFullscreen(): Boolean = true

    override fun startActivity(i: Intent) {
        super.startActivity(i)
    }

    override fun onResume() {
        super.onResume()
        Tools.checkStorageInteractive(this)
    }

    override fun onPostResume() {
        super.onPostResume()
        Tools.setInsetsMode(this, setFullscreen(), shouldIgnoreNotch())
        Tools.getDisplayMetrics(this)
    }

    @Deprecated("Deprecated in Java")
    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean) {
        super.onMultiWindowModeChanged(isInMultiWindowMode)
        onMultiWindowModeChangedInner()
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        onMultiWindowModeChangedInner()
    }

    private fun onMultiWindowModeChangedInner() {
        if (setFullscreen()) {
            Tools.setInsetsMode(this, true, shouldIgnoreNotch())
        }
    }

    /** @return Whether or not the notch should be ignored */
    protected open fun shouldIgnoreNotch(): Boolean = PREF_IGNORE_NOTCH
}
