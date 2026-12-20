package org.libre.launcher

import android.media.MediaCodec
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder

object RustReplayBuffer {
    private const val TAG = "RustReplayBuffer"
    const val TRACK_VIDEO = 0
    const val TRACK_AUDIO = 1
    const val FLAG_KEY_FRAME = MediaCodec.BUFFER_FLAG_KEY_FRAME

    private val available: Boolean = try {
        System.loadLibrary("libre_replay")
        true
    } catch (t: Throwable) {
        Log.w(TAG, "liblibre_replay.so unavailable, falling back to JVM ring buffer", t)
        false
    }

    class DrainedPacket(
        val trackType: Int,
        val flags: Int,
        val presentationTimeUs: Long,
        val offset: Int,
        val size: Int
    )

    @JvmStatic
    fun isAvailable(): Boolean = available

    @JvmStatic
    external fun init(durationSeconds: Int, maxBytes: Long): Boolean

    @JvmStatic
    external fun pushPacket(
        trackType: Int,
        data: ByteArray,
        offset: Int,
        size: Int,
        ptsUs: Long,
        flags: Int
    ): Boolean

    @JvmStatic
    external fun pushDirectBuffer(
        trackType: Int,
        buffer: ByteBuffer,
        offset: Int,
        size: Int,
        ptsUs: Long,
        flags: Int
    ): Boolean

    @JvmStatic
    external fun setDuration(durationSeconds: Int)

    @JvmStatic
    external fun clear()

    @JvmStatic
    external fun drainClip(): ByteArray?

    @JvmStatic
    external fun release()

    /**
     * Parses a flat little-endian blob produced by [drainClip] into zero-copy slices
     * pointing back into the same backing byte array.
     */
    @JvmStatic
    fun decodeDrainedBlob(blob: ByteArray): List<DrainedPacket> {
        if (blob.size < 4) return emptyList()
        val buf = ByteBuffer.wrap(blob).order(ByteOrder.LITTLE_ENDIAN)
        val count = buf.int
        if (count <= 0) return emptyList()
        val out = ArrayList<DrainedPacket>(count.coerceAtMost(100_000))
        for (i in 0 until count) {
            if (buf.remaining() < 17) break
            val track = buf.get().toInt() and 0xFF
            val flags = buf.int
            val ptsUs = buf.long
            val size = buf.int
            if (size < 0 || size > buf.remaining()) break
            val dataOffset = buf.position()
            buf.position(dataOffset + size)
            out.add(DrainedPacket(track, flags, ptsUs, dataOffset, size))
        }
        return out
    }
}
