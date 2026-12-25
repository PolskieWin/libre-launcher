package org.libre.launcher.utils

import android.os.Build
import android.os.FileObserver
import android.util.Log
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import org.libre.launcher.CallbackBridge
import org.libre.launcher.RustManifestParser
import org.libre.launcher.Tools
import java.io.BufferedReader
import java.io.File
import java.io.FileReader
import java.io.IOException
import java.lang.ref.WeakReference

object MCOptionUtils {
    private val sParameterMap = HashMap<String, String>()
    private val sOptionListeners = ArrayList<WeakReference<MCOptionListener>>()
    private var sFileObserver: FileObserver? = null
    private var sOptionFolderPath: String? = null
    private val gson = Gson()
    private val mapType = object : TypeToken<Map<String, String>>() {}.type

    fun interface MCOptionListener {
        /** Called when an option is changed. */
        fun onOptionChanged()
    }

    @JvmStatic
    fun load() {
        load(sOptionFolderPath ?: Tools.DIR_GAME_NEW)
    }

    @JvmStatic
    fun load(folderPath: String) {
        val optionFile = File("$folderPath/options.txt")
        if (!optionFile.exists()) {
            try {
                optionFile.createNewFile()
            } catch (e: IOException) {
                e.printStackTrace()
            }
        }

        if (sFileObserver == null || sOptionFolderPath != folderPath) {
            sOptionFolderPath = folderPath
            setupFileObserver()
        }
        sOptionFolderPath = folderPath

        sParameterMap.clear()

        if (RustManifestParser.isAvailable()) {
            val parsedJson = RustManifestParser.parseOptionsTxtJson(optionFile.absolutePath)
            if (parsedJson != null) {
                try {
                    val map = gson.fromJson<Map<String, String>>(parsedJson, mapType)
                    if (map != null) {
                        sParameterMap.putAll(map)
                        return
                    }
                } catch (e: Exception) {
                    Log.w(Tools.APP_NAME, "Failed parsing Rust options.txt JSON", e)
                }
            }
        }

        try {
            BufferedReader(FileReader(optionFile)).use { reader ->
                var line = reader.readLine()
                while (line != null) {
                    val firstColonIndex = line.indexOf(':')
                    if (firstColonIndex < 0) {
                        Log.w(Tools.APP_NAME, "No colon on line \"$line\", skipping")
                    } else {
                        sParameterMap[line.substring(0, firstColonIndex)] = line.substring(firstColonIndex + 1)
                    }
                    line = reader.readLine()
                }
            }
        } catch (e: IOException) {
            Log.w(Tools.APP_NAME, "Could not load options.txt", e)
        }
    }

    @JvmStatic
    fun set(key: String, value: String) {
        sParameterMap[key] = value
    }

    @JvmStatic
    fun set(key: String, values: List<String>) {
        sParameterMap[key] = values.toString()
    }

    @JvmStatic
    fun get(key: String): String? = sParameterMap[key]

    @JvmStatic
    fun snapshot(): Map<String, String> = HashMap(sParameterMap)

    @JvmStatic
    fun replaceAll(entries: Map<String, String>) {
        sParameterMap.clear()
        sParameterMap.putAll(entries)
    }

    @JvmStatic
    fun getAsList(key: String): List<String> {
        var value = get(key) ?: return ArrayList()
        value = value.replace("[", "").replace("]", "")
        if (value.isEmpty()) return ArrayList()
        return value.split(",")
    }

    @JvmStatic
    fun save() {
        val folderPath = sOptionFolderPath ?: return
        val optionPath = "$folderPath/options.txt"
        val observer = sFileObserver
        try {
            observer?.stopWatching()
            if (RustManifestParser.isAvailable()) {
                val ok = RustManifestParser.saveOptionsTxtJson(optionPath, gson.toJson(sParameterMap))
                if (ok) return
            }
            val result = buildString {
                for ((key, value) in sParameterMap) {
                    append(key).append(':').append(value).append('\n')
                }
            }
            Tools.write(optionPath, result)
        } catch (e: IOException) {
            Log.w(Tools.APP_NAME, "Could not save options.txt", e)
        } finally {
            observer?.startWatching()
        }
    }

    @JvmStatic
    fun getMcScale(): Int {
        val str = get("guiScale")
        if (RustManifestParser.isAvailable()) {
            return RustManifestParser.computeMcScale(
                str ?: "",
                CallbackBridge.windowWidth,
                CallbackBridge.windowHeight,
            )
        }
        var guiScale = str?.toIntOrNull() ?: 0
        if (CallbackBridge.windowWidth <= 0 || CallbackBridge.windowHeight <= 0) {
            return if (guiScale > 0) guiScale else 4
        }
        val scale = minOf(CallbackBridge.windowWidth / 320, CallbackBridge.windowHeight / 240).coerceAtLeast(1)
        if (scale < guiScale || guiScale == 0) {
            guiScale = scale
        }
        return guiScale
    }

    private fun setupFileObserver() {
        val path = "$sOptionFolderPath/options.txt"
        val observer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            object : FileObserver(File(path), MODIFY) {
                override fun onEvent(event: Int, path: String?) {
                    load()
                    notifyListeners()
                }
            }
        } else {
            @Suppress("DEPRECATION")
            object : FileObserver(path, MODIFY) {
                override fun onEvent(event: Int, path: String?) {
                    load()
                    notifyListeners()
                }
            }
        }
        sFileObserver = observer
        observer.startWatching()
    }

    @JvmStatic
    fun notifyListeners() {
        for (weakRef in sOptionListeners) {
            weakRef.get()?.onOptionChanged()
        }
    }

    @JvmStatic
    fun addMCOptionListener(listener: MCOptionListener) {
        sOptionListeners.add(WeakReference(listener))
    }

    @JvmStatic
    fun removeMCOptionListener(listener: MCOptionListener) {
        val it = sOptionListeners.iterator()
        while (it.hasNext()) {
            val target = it.next().get() ?: continue
            if (target === listener) {
                it.remove()
                return
            }
        }
    }
}
