package org.libre.launcher.utils

import android.util.Base64
import org.libre.launcher.RustManifestParser
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException

object HashUtils {
    @JvmField
    val REQW_HASH = byteArrayOf(
        0x51, 0x5d, 0x5f, 0x1c, 0x56, 0x5c, 0x53, 0x5f, 0x5d, 0x50,
        0x5b, 0x5e, 0x57, 0x1c, 0x5f, 0x5d, 0x56, 0x5e, 0x4b, 0x5f,
        0x5d, 0x56, 0x5f, 0x53, 0x5c, 0x53, 0x55, 0x57, 0x40,
    )

    @JvmStatic
    @Throws(IOException::class)
    fun fileHash(messageDigest: MessageDigest, f: File): ByteArray {
        val buffer = ByteBuffer.allocateDirect(65535)
        FileInputStream(f).use { fis ->
            fis.channel.use { channel ->
                while (true) {
                    buffer.rewind()
                    if (channel.read(buffer) == -1) break
                    buffer.flip()
                    messageDigest.update(buffer)
                }
            }
        }
        return messageDigest.digest()
    }

    @JvmStatic
    fun longHash(source: String): String {
        if (RustManifestParser.isAvailable()) {
            return RustManifestParser.sha1UrlSafeBase64(source)
        }
        return try {
            val digest = MessageDigest.getInstance("SHA-1")
            val hashBytes = digest.digest(source.toByteArray(StandardCharsets.UTF_8))
            Base64.encodeToString(hashBytes, Base64.NO_PADDING or Base64.URL_SAFE or Base64.NO_WRAP)
        } catch (e: NoSuchAlgorithmException) {
            throw RuntimeException("SHA-1 digest missing!", e)
        }
    }

    @JvmStatic
    @Throws(IOException::class)
    fun compareSHA1(f: File, sourceSHA: String): Boolean = compareDigest(f, sourceSHA, "SHA-1")

    @JvmStatic
    @Throws(IOException::class)
    fun compareSHA512(f: File, sourceSHA: String): Boolean = compareDigest(f, sourceSHA, "SHA-512")

    @Throws(IOException::class)
    private fun compareDigest(f: File, sourceSHA: String, algo: String): Boolean {
        if (RustManifestParser.isAvailable()) {
            val res = RustManifestParser.compareFileHash(f.absolutePath, sourceSHA, algo)
            if (res >= 0) return res == 1
        }
        return try {
            val digest = MessageDigest.getInstance(algo)
            val wantedBytes = decodeHex(sourceSHA)
            fileHash(digest, f).contentEquals(wantedBytes)
        } catch (e: NoSuchAlgorithmException) {
            throw RuntimeException("$algo digest missing!", e)
        } catch (_: IllegalArgumentException) {
            throw IOException("Bad $algo hash: $sourceSHA for file ${f.name}")
        }
    }

    /** Computes the lowercase hex SHA-1 digest of a file. */
    @JvmStatic
    @Throws(IOException::class)
    fun sha1Hex(file: File): String {
        if (RustManifestParser.isAvailable()) {
            RustManifestParser.sha1Hex(file.absolutePath)?.let { return it }
        }
        return hashHex(file, "SHA-1")
    }

    /** Computes the lowercase hex SHA-512 digest of a file. */
    @JvmStatic
    @Throws(IOException::class)
    fun sha512Hex(file: File): String {
        if (RustManifestParser.isAvailable()) {
            RustManifestParser.sha512Hex(file.absolutePath)?.let { return it }
        }
        return hashHex(file, "SHA-512")
    }

    @Throws(IOException::class)
    private fun hashHex(file: File, algorithm: String): String {
        val digest = try {
            MessageDigest.getInstance(algorithm)
        } catch (e: NoSuchAlgorithmException) {
            throw IOException("Hash algorithm not available: $algorithm", e)
        }
        val buffer = ByteArray(8192)
        FileInputStream(file).use { inputStream ->
            while (true) {
                val read = inputStream.read(buffer)
                if (read == -1) break
                digest.update(buffer, 0, read)
            }
        }
        return encodeHex(digest.digest())
    }

    private fun decodeHex(hex: String): ByteArray {
        val len = hex.length
        if (len % 2 != 0) throw IllegalArgumentException("Odd hex length")
        val out = ByteArray(len / 2)
        var i = 0
        while (i < len) {
            val hi = hexDigit(hex[i])
            val lo = hexDigit(hex[i + 1])
            out[i / 2] = ((hi shl 4) or lo).toByte()
            i += 2
        }
        return out
    }

    private fun hexDigit(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> throw IllegalArgumentException("Invalid hex char: $c")
    }

    private fun encodeHex(bytes: ByteArray): String {
        val digits = "0123456789abcdef"
        val chars = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xff
            chars[i * 2] = digits[v ushr 4]
            chars[i * 2 + 1] = digits[v and 0x0f]
        }
        return String(chars)
    }
}
