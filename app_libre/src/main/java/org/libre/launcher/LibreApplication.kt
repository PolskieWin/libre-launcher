package org.libre.launcher

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.Intent.FLAG_ACTIVITY_NEW_TASK
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.util.Log
import androidx.core.app.ActivityCompat
import org.libre.launcher.prefs.LauncherPreferences
import org.libre.launcher.tasks.AsyncAssetManager
import org.libre.launcher.utils.FileUtils
import org.libre.launcher.utils.ThemeManager
import org.libre.launcher.utils.lifecycle.ContextExecutor
import java.io.File
import java.io.PrintStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

class LibreApplication : Application() {

    private fun isMgQueryProcess(): Boolean {
        val processName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            getProcessName()
        } else {
            try {
                File("/proc/self/cmdline").readText().trim('\u0000', ' ', '\n', '\r')
            } catch (_: Throwable) {
                ""
            }
        }
        return processName.endsWith(":mgquery")
    }

    private fun installFatalErrorHandler() {
        Thread.setDefaultUncaughtExceptionHandler { _, th ->
            val storagePermAllowed = (Build.VERSION.SDK_INT < 23 || Build.VERSION.SDK_INT >= 29 ||
                ActivityCompat.checkSelfPermission(
                    this,
                    android.Manifest.permission.WRITE_EXTERNAL_STORAGE
                ) == PackageManager.PERMISSION_GRANTED) && Tools.checkStorageRoot(this)
            val fallbackDir = Tools.DIR_DATA?.let { File(it) } ?: filesDir.parentFile ?: filesDir
            val crashDir = if (storagePermAllowed && !Tools.DIR_GAME_HOME.isNullOrEmpty()) {
                File(Tools.DIR_GAME_HOME)
            } else {
                fallbackDir
            }
            val crashFile = File(crashDir, "latestcrash.txt")
            try {
                FileUtils.ensureParentDirectory(crashFile)
                PrintStream(crashFile).use { crashStream ->
                    crashStream.append(getString(R.string.app_short_name)).append(" crash report\n")
                    val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US)
                    crashStream.append(" - Time: ").append(sdf.format(Date())).append('\n')
                    crashStream.append(" - Device: ").append(Build.PRODUCT).append(' ').append(Build.MODEL).append('\n')
                    crashStream.append(" - Android version: ").append(Build.VERSION.RELEASE).append('\n')
                    crashStream.append(" - Launcher version: ").append(BuildConfig.VERSION_NAME).append('\n')
                    crashStream.append(" - Build type: ").append(BuildConfig.BUILD_TYPE).append('\n')
                    crashStream.append(" - Crash stack trace:\n")
                    crashStream.append(Log.getStackTraceString(th))
                }
            } catch (throwable: Throwable) {
                Log.e(CRASH_REPORT_TAG, " - Exception attempt saving crash stack trace:", throwable)
                Log.e(CRASH_REPORT_TAG, " - The crash stack trace was:", th)
            }

            FatalErrorActivity.showError(this, crashFile.absolutePath, storagePermAllowed, th)
            Tools.fullyExit()
        }
    }

    override fun onCreate() {
        ContextExecutor.setApplication(this)
        if (BuildConfig.BUILD_TYPE != "gplay") installFatalErrorHandler()

        try {
            super.onCreate()
            Tools.initEarlyConstants(this)
            ThemeManager.init(this)
            val inMgQuery = isMgQueryProcess()
            if (!inMgQuery && Tools.checkStorageRoot(this)) {
                LauncherPreferences.loadPreferences(this)
            }
            Tools.DEVICE_ARCHITECTURE = Architecture.getDeviceArchitecture()
            if (Architecture.isx86Device() && Architecture.is32BitsDevice()) {
                val originalJniDir = applicationInfo.nativeLibraryDir
                applicationInfo.nativeLibraryDir =
                    originalJniDir.substring(0, originalJniDir.lastIndexOf('/')) + "/x86"
            }
            if (!inMgQuery) {
                AsyncAssetManager.unpackRuntime(assets)
            }
        } catch (throwable: Throwable) {
            val ferrorIntent = Intent(this, FatalErrorActivity::class.java).apply {
                putExtra("throwable", throwable)
                flags = FLAG_ACTIVITY_NEW_TASK
            }
            startActivity(ferrorIntent)
        }
    }

    override fun onTerminate() {
        super.onTerminate()
        ContextExecutor.clearApplication()
    }

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
    }

    companion object {
        const val CRASH_REPORT_TAG = "LibreCrashReport"

        @JvmField
        val sExecutorService: ExecutorService = ThreadPoolExecutor(
            4, 4, 500, TimeUnit.MILLISECONDS, LinkedBlockingQueue()
        )
    }
}
