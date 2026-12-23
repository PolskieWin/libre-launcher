package org.libre.launcher

import android.util.Log

/** Native converter for control layouts exported by other launchers (currently Zalith Launcher 2). */
object RustControlConverter {
    private const val TAG = "RustControlConverter"
    private val available: Boolean = try {
        System.loadLibrary("libre_extractor")
        true
    } catch (t: Throwable) {
        Log.w(TAG, "liblibre_extractor.so unavailable, Zalith layouts cannot be imported", t)
        false
    }

    @JvmStatic
    fun isAvailable(): Boolean = available

    /** Returns a v8 layout JSON, or `{"error": "..."}` when the input is not a valid Zalith layout. */
    @JvmStatic
    external fun convertZalith(layoutJson: String, screenW: Int, screenH: Int, density: Float, lang: String): String?
}
