package org.libre.launcher

import android.util.Log

object RustVerifier {
    private const val TAG = "RustVerifier"
    private val available: Boolean = try {
        System.loadLibrary("libre_extractor")
        true
    } catch (t: Throwable) {
        Log.w(TAG, "liblibre_extractor.so unavailable, falling back to Java hashing", t)
        false
    }

    @JvmStatic
    fun isAvailable(): Boolean = available

    @JvmStatic
    external fun verifyBatch(
        paths: Array<String>,
        expectedHashes: Array<String>,
        algorithms: Array<String>
    ): IntArray?
}
