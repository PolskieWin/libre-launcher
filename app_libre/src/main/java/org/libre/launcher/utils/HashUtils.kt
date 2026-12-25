package org.libre.launcher.utils

import android.util.Base64
import org.apache.commons.codec.DecoderException
import org.apache.commons.codec.binary.Hex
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
            val wantedBytes = Hex.decodeHex(sourceSHA.toCharArray())
            fileHash(digest, f).contentEquals(wantedBytes)
        } catch (e: NoSuchAlgorithmException) {
            throw RuntimeException("$algo digest missing!", e)
        } catch (_: DecoderException) {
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
        return Hex.encodeHexString(digest.digest())
    }
}
