package org.libre.launcher.prefs

import android.content.Context
import android.util.AttributeSet
import androidx.preference.Preference
import com.kdt.mcgui.ProgressLayout
import org.libre.launcher.LibreApplication
import org.libre.launcher.R
import org.libre.launcher.Tools
import org.libre.launcher.downloader.Downloader
import java.io.IOException
import java.util.concurrent.Future

class ClearPartfileCachePreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : Preference(context, attrs) {

    private val mSizeCalcFuture: Future<*>

    init {
        setSummary(R.string.pref_clean_partfiles_subtitle_wait)
        mSizeCalcFuture = LibreApplication.sExecutorService.submit { calculateSizeBackground() }
    }

    private fun clearCacheBackground() {
        ProgressLayout.setProgress(ProgressLayout.DATA_MIGRATION, 0, R.string.clean_partfiles_wait)
        try {
            Downloader.clearCache()
            calculateSizeBackground()
        } catch (e: IOException) {
            Tools.showErrorRemote(e)
        }
        ProgressLayout.clearProgress(ProgressLayout.DATA_MIGRATION)
    }

    private fun calculateSizeBackground() {
        val size = Downloader.calculateCacheSizeMegabytes()
        if (size == -1.0) return
        Tools.runOnUiThread {
            summary = context.getString(R.string.pref_clean_partfiles_subtitle, size)
        }
    }

    override fun onDetached() {
        super.onDetached()
        mSizeCalcFuture.cancel(true)
    }

    override fun onClick() {
        if (!ProgressLayout.ensureNoOngoingTasks(context)) return
        LibreApplication.sExecutorService.execute { clearCacheBackground() }
    }
}
