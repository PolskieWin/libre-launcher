package org.libre.launcher

import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean

object RustDownloader {
    private const val TAG = "RustDownloader"
    private val available: Boolean = try {
        System.loadLibrary("libre_downloader")
        true
    } catch (t: Throwable) {
        Log.w(TAG, "liblibre_downloader.so unavailable, falling back to Java downloader", t)
        false
    }

    private val busy = AtomicBoolean(false)

    @JvmStatic
    fun isAvailable(): Boolean = available

    @JvmStatic
    fun tryAcquireBatch(): Boolean = available && busy.compareAndSet(false, true)

    @JvmStatic
    fun releaseBatch() {
        busy.set(false)
    }

    @JvmStatic
    fun normalizeUrl(raw: String): String {
        return if (raw.contains("/net/java/dev/jna/jna/") && raw.endsWith(".aar") && raw.contains("-mojang")) {
            raw.replace("-mojang", "")
        } else {
            raw
        }
    }

    @JvmStatic
    external fun downloadBatch(manifestJson: String, concurrency: Int = 24): Int

    @JvmStatic
    external fun getProgressBytes(): Long

    @JvmStatic
    external fun getCompletedFiles(): Int

    @JvmStatic
    external fun resetProgress()

    @JvmStatic
    external fun cancelBatch()
}
