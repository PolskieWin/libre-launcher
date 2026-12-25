package org.libre.launcher.utils

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import org.libre.launcher.RustManifestParser
import org.libre.launcher.Tools
import org.libre.launcher.instances.Instances
import org.libre.launcher.widgets.QuickInstanceWidgetProvider
import org.libre.launcher.widgets.TimePlayedSkinWidgetProvider
import java.io.File
import java.io.Serializable

object PlayTimeTracker {
    private const val TAG = "PlayTimeTracker"
    private const val FILE_NAME = "play_time.json"
    private val LOCK = Any()

    class PlayTimeData : Serializable {
        @JvmField var totalSeconds: Long = 0
        @JvmField var instanceSeconds: MutableMap<String, Long> = HashMap()
        @JvmField var lastPlayedInstanceKey: String? = null
        @JvmField var lastPlayedTimestamp: Long = 0
        @JvmField var lastSessionSeconds: Long = 0
    }

    private var sCachedData: PlayTimeData? = null
    private var sLastLoadedTime: Long = 0
    private var sSessionStartRealtime: Long = 0
    private var sCurrentInstanceKey: String? = null

    private fun ensureStorageInitialized(context: Context) {
        if (Tools.DIR_DATA == null) {
            try {
                Tools.initEarlyConstants(context)
            } catch (t: Throwable) {
                Log.w(TAG, "Failed early constant initialization", t)
            }
        }
    }

    private fun getStorageFile(context: Context): File {
        ensureStorageInitialized(context)
        var dir: File? = Tools.DIR_DATA?.let { File(it) }
        if (dir == null || !dir.exists()) {
            dir = context.filesDir
        }
        return File(dir, FILE_NAME)
    }

    @JvmStatic
    fun getData(context: Context): PlayTimeData {
        synchronized(LOCK) {
            val file = getStorageFile(context)
            if (file.exists() && file.canRead()) {
                val mtime = file.lastModified()
                if (sCachedData == null || mtime > sLastLoadedTime) {
                    try {
                        sCachedData = JSONUtils.readFromFile(file, PlayTimeData::class.java)
                        sLastLoadedTime = mtime
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to load play time file", e)
                    }
                }
            }
            val data = sCachedData ?: PlayTimeData().also { sCachedData = it }
            @Suppress("SENSELESS_COMPARISON")
            if (data.instanceSeconds == null) {
                data.instanceSeconds = HashMap()
            }
            return data
        }
    }

    private fun saveData(context: Context, data: PlayTimeData) {
        synchronized(LOCK) {
            sCachedData = data
            val file = getStorageFile(context)
            try {
                FileUtils.ensureParentDirectory(file)
                JSONUtils.writeToFile(file, data)
                sLastLoadedTime = file.lastModified()
            } catch (e: Exception) {
                Log.w(TAG, "Failed to save play time file", e)
            }
        }
    }

    @JvmStatic
    fun onGameResume(context: Context, instanceKey: String?) {
        sSessionStartRealtime = SystemClock.elapsedRealtime()
        sCurrentInstanceKey = instanceKey
    }

    @JvmStatic
    fun onGamePause(context: Context, instanceKey: String?) {
        flushCurrentSession(context, instanceKey)
        sSessionStartRealtime = 0
    }

    @JvmStatic
    fun flushCurrentSession(context: Context, instanceKey: String?) {
        if (sSessionStartRealtime > 0) {
            val now = SystemClock.elapsedRealtime()
            val elapsedSeconds = (now - sSessionStartRealtime) / 1000L
            sSessionStartRealtime = now
            if (elapsedSeconds > 0) {
                addPlayTime(context, instanceKey ?: sCurrentInstanceKey, elapsedSeconds)
            }
        }
    }

    @JvmStatic
    fun addPlayTime(context: Context, instanceKey: String?, seconds: Long) {
        if (seconds <= 0) return
        val data = getData(context)
        synchronized(LOCK) {
            data.totalSeconds += seconds
            if (!instanceKey.isNullOrEmpty()) {
                val current = data.instanceSeconds[instanceKey] ?: 0L
                data.instanceSeconds[instanceKey] = current + seconds
                data.lastPlayedInstanceKey = instanceKey
            }
            data.lastPlayedTimestamp = System.currentTimeMillis()
            data.lastSessionSeconds = seconds
            saveData(context, data)
        }
        notifyWidgets(context)
    }

    @JvmStatic
    fun getTotalSeconds(context: Context): Long = getData(context).totalSeconds

    @JvmStatic
    fun getInstanceSeconds(context: Context, instanceKey: String?): Long {
        if (instanceKey == null) return 0
        return getData(context).instanceSeconds[instanceKey] ?: 0
    }

    @JvmStatic
    fun formatDuration(totalSeconds: Long): String {
        if (RustManifestParser.isAvailable()) {
            return RustManifestParser.formatPlayDuration(totalSeconds)
        }
        if (totalSeconds < 60) return "0m"
        val minutes = totalSeconds / 60
        if (minutes < 60) return "${minutes}m"
        val hours = minutes / 60
        val remMinutes = minutes % 60
        return if (remMinutes == 0L) "${hours}h" else "${hours}h ${remMinutes}m"
    }

    @JvmStatic
    fun getFormattedTotalTime(context: Context): String = formatDuration(getTotalSeconds(context))

    @JvmStatic
    fun getFormattedInstanceTime(context: Context, instanceKey: String?): String =
        formatDuration(getInstanceSeconds(context, instanceKey))

    @JvmStatic
    fun getLastPlayedSummary(context: Context): String? {
        val data = getData(context)
        val key = data.lastPlayedInstanceKey
        if (key.isNullOrEmpty()) return null
        var name: String? = null
        try {
            val inst = Instances.loadInstance(key)
            if (inst != null && Tools.isValidString(inst.name)) {
                name = inst.name
            }
        } catch (_: Throwable) {
        }
        val displayName = if (name.isNullOrEmpty()) key else name
        return if (data.lastSessionSeconds > 0) {
            "$displayName • ${formatDuration(data.lastSessionSeconds)}"
        } else {
            displayName
        }
    }

    @JvmStatic
    fun notifyWidgets(context: Context) {
        try {
            val manager = AppWidgetManager.getInstance(context)

            val skinIds = manager.getAppWidgetIds(ComponentName(context, TimePlayedSkinWidgetProvider::class.java))
            if (skinIds != null && skinIds.isNotEmpty()) {
                val intent = Intent(context, TimePlayedSkinWidgetProvider::class.java).apply {
                    action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, skinIds)
                }
                context.sendBroadcast(intent)
            }

            val quickIds = manager.getAppWidgetIds(ComponentName(context, QuickInstanceWidgetProvider::class.java))
            if (quickIds != null && quickIds.isNotEmpty()) {
                val intent = Intent(context, QuickInstanceWidgetProvider::class.java).apply {
                    action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, quickIds)
                }
                context.sendBroadcast(intent)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Error notifying widgets", t)
        }
    }
}
