package org.libre.launcher.utils

import org.libre.launcher.RustManifestParser
import java.io.File
import java.io.IOException

/**
 * Murmur2 hashing as required by the CurseForge fingerprint API (POST /v1/fingerprints).
 * Strips whitespace bytes (0x09, 0x0A, 0x0D, 0x20) before hashing with seed 1.
 */
object Murmur2 {
    private const val SEED = 1

    @JvmStatic
    @Throws(IOException::class)
    fun hashFile(file: File): Long {
        if (RustManifestParser.isAvailable()) {
            val nativeHash = RustManifestParser.murmur2File(file.absolutePath)
            if (nativeHash >= 0L) return nativeHash
        }
        val raw = file.readBytes()
        val filtered = stripWhitespace(raw)
        return hash32(filtered, SEED).toLong() and 0xFFFFFFFFL
    }

    private fun stripWhitespace(input: ByteArray): ByteArray {
        val tmp = ByteArray(input.size)
        var n = 0
        for (b in input) {
            if (b != 0x09.toByte() && b != 0x0A.toByte() && b != 0x0D.toByte() && b != 0x20.toByte()) {
                tmp[n++] = b
            }
        }
        return tmp.copyOf(n)
    }

    private fun hash32(data: ByteArray, seed: Int): Int {
        val m = 0x5bd1e995
        val r = 24
        var length = data.size
        var h = seed xor length
        var idx = 0

        while (length >= 4) {
            var k = (data[idx].toInt() and 0xFF) or
                ((data[idx + 1].toInt() and 0xFF) shl 8) or
                ((data[idx + 2].toInt() and 0xFF) shl 16) or
                ((data[idx + 3].toInt() and 0xFF) shl 24)
            k *= m
            k = k xor (k ushr r)
            k *= m
            h *= m
            h = h xor k
            idx += 4
            length -= 4
        }

        if (length == 3) h = h xor ((data[idx + 2].toInt() and 0xFF) shl 16)
        if (length >= 2) h = h xor ((data[idx + 1].toInt() and 0xFF) shl 8)
        if (length >= 1) {
            h = h xor (data[idx].toInt() and 0xFF)
            h *= m
        }

        h = h xor (h ushr 13)
        h *= m
        h = h xor (h ushr 15)
        return h
    }
}
