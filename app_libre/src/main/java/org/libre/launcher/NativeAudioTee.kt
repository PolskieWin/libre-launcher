package org.libre.launcher

import android.util.Log

object NativeAudioTee {
    private const val TAG = "NativeAudioTee"
    private val available: Boolean = try {
        System.loadLibrary("mojort")
        true
    } catch (t: Throwable) {
        Log.w(TAG, "libmojort.so unavailable for native audio tee", t)
        false
    }

    @JvmStatic
    fun isAvailable(): Boolean = available

    @JvmStatic
    external fun nativeInstallHook(): Boolean

    @JvmStatic
    external fun nativeSetCaptureEnabled(enabled: Boolean)

    @JvmStatic
    external fun nativeGetSampleRate(): Int

    @JvmStatic
    external fun nativeGetChannelCount(): Int

    @JvmStatic
    external fun nativeReadPcm(outBuf: ByteArray, maxBytes: Int, timeoutMs: Int): Int

    @JvmStatic
    external fun nativeHasReceivedAudio(): Boolean
}
