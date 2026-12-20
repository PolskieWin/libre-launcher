package org.libre.launcher

import android.util.Log

object RustExtractor {
    private const val TAG = "RustExtractor"
    private val available: Boolean = try {
        System.loadLibrary("libre_extractor")
        true
    } catch (t: Throwable) {
        Log.w(TAG, "liblibre_extractor.so unavailable, falling back to Java ZipFile", t)
        false
    }

    @JvmStatic
    fun isAvailable(): Boolean = available

    @JvmStatic
    external fun extractZip(zipPath: String, destDir: String): Int

    @JvmStatic
    external fun extractSubdir(zipPath: String, prefix: String, destDir: String): Int
}
