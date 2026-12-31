package org.libre.launcher.compat

import android.content.Context
import android.util.Log
import org.libre.launcher.Tools
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.zip.ZipFile

/**
 * Layer 2 pre-launch compatibility manifest resolver for LibreMobile.
 * Reads declarative RULE_V1 entries from the local cached OTA manifest (if valid)
 * or falls back to the bundled APK asset `compat/list.txt`.
 */
object LibreMobileCompatibilityManager {
    private const val TAG = "LibreMobileCompat"
    private const val ASSET_MANIFEST_PATH = "compat/list.txt"
    private const val OTA_MANIFEST_URL = "https://polskiewin.github.io/compat/list.txt"
    private const val MAX_MANIFEST_BYTES = 256 * 1024
    private const val MAX_MOD_META_BYTES = 512 * 1024
    private const val OTA_REFRESH_INTERVAL_MS = 24L * 60L * 60L * 1000L

    const val MASK_COMPUTE_EMULATION = 0x00000001L
    const val MASK_FBO_BLIT_FALLBACK = 0x00000002L
    const val MASK_LINE_SMOOTH       = 0x00000004L
    const val MASK_POLYGON_OFFSET    = 0x00000008L
    const val MASK_CORE_PROFILE_330  = 0x00000010L
    const val MASK_IGNORE_DSA        = 0x00000020L
    const val MASK_AUTO_GLSL_PRECISION = 0x00000040L
    const val MASK_DSA_EMULATION       = 0x00000080L
    const val MASK_SHADER_BINARY_CACHE = 0x00000100L
    const val MASK_INSTANCED_DRAW_FALLBACK = 0x00000200L
    const val MASK_TEXTURE_BUFFER_EMULATION = 0x00000400L

    // Strict allowlist of graphics/compatibility environment keys accepted from list.txt
    private val ALLOWED_ENV_PREFIXES = listOf(
        "LIBRE_",
        "LIBREGL_",
        "MESA_",
        "ZINK_",
        "TU_",
        "FD_",
        "RADV_",
        "PAN_",
        "GALLIUM_",
        "GL_",
        "VK_",
        "allow_",
        "mesa_",
        "glsl_"
    )
    private val ALLOWED_ENV_EXACT = setOf("vblank_mode")

    private val SAFE_ENV_KEY_REGEX = Regex("^[A-Za-z_][A-Za-z0-9_]*$")

    data class ResolvedContext(
        val capabilityMask: Long,
        val extraEnvVars: Map<String, String>,
        val matchedRuleCount: Int
    )

    @JvmStatic
    fun resolveInstance(
        context: Context,
        modsDir: File?,
        jvmArgs: List<String>? = null
    ): ResolvedContext {
        val manifestLines = loadManifestLines(context)
        if (manifestLines.isEmpty()) {
            return ResolvedContext(0L, emptyMap(), 0)
        }

        val installedJarNames = if (modsDir != null && modsDir.isDirectory) {
            modsDir.listFiles { _, name ->
                name.endsWith(".jar", ignoreCase = true)
            }?.map { it.name } ?: emptyList()
        } else {
            emptyList()
        }
        val installedModIds = if (modsDir != null && modsDir.isDirectory) {
            extractModIds(modsDir)
        } else {
            emptySet()
        }
        val sysProps = extractSystemProperties(jvmArgs)

        var activeMask = 0L
        val activeEnv = LinkedHashMap<String, String>()
        var matchedRules = 0

        for (rawLine in manifestLines) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            val tokens = trimmed.split("|")
            if (tokens.size < 4 || tokens[0].trim() != "RULE_V1") continue

            val matchType = tokens[1].trim()
            val pattern = tokens[2].trim()
            if (pattern.isEmpty()) continue
            val flags = tokens[3].split(",")
            val envs = if (tokens.size >= 5) tokens[4].split(";") else emptyList()

            val matches = when (matchType) {
                "MOD_ID" -> installedModIds.contains(pattern.lowercase(Locale.ROOT))
                "FILENAME" -> matchesAnyFilename(installedJarNames, pattern)
                "SYS_PROP" -> sysProps.contains(pattern)
                else -> false
            }

            if (matches) {
                matchedRules++
                for (flag in flags) {
                    activeMask = activeMask or parseFlag(flag.trim())
                }
                for (envPair in envs) {
                    val eqIdx = envPair.indexOf('=')
                    if (eqIdx <= 0) continue
                    val key = envPair.substring(0, eqIdx).trim()
                    val value = envPair.substring(eqIdx + 1).trim()
                    if (isSafeEnvKey(key)) {
                        activeEnv[key] = value
                    }
                }
            }
        }

        if (matchedRules > 0) {
            Log.i(
                TAG,
                "Resolved $matchedRules compatibility rule(s): mask=0x${activeMask.toString(16)}, envKeys=${activeEnv.keys}"
            )
        }
        return ResolvedContext(activeMask, activeEnv, matchedRules)
    }

    /**
     * Optional unauthenticated HTTPS refresh of the plain-text compatibility manifest.
     * Contains zero telemetry, cookies, or hardware identifiers; validates schema before caching.
     */
    @JvmStatic
    fun refreshManifestIfStale(context: Context) {
        val cacheFile = getCachedManifestFile(context) ?: return
        if (cacheFile.isFile) {
            val ageMs = System.currentTimeMillis() - cacheFile.lastModified()
            if (ageMs in 0 until OTA_REFRESH_INTERVAL_MS) return
        }

        var conn: HttpURLConnection? = null
        try {
            conn = (URL(OTA_MANIFEST_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5000
                readTimeout = 5000
                instanceFollowRedirects = true
                useCaches = false
                setRequestProperty("Accept", "text/plain")
            }
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return

            val bytes = conn.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(4096)
                var total = 0
                while (true) {
                    val read = input.read(buf)
                    if (read == -1) break
                    total += read
                    if (total > MAX_MANIFEST_BYTES) {
                        Log.w(TAG, "OTA manifest exceeded size cap, ignoring")
                        return
                    }
                    out.write(buf, 0, read)
                }
                out.toByteArray()
            }

            val text = bytes.toString(Charsets.UTF_8)
            val lines = text.lines()
            if (!isValidManifest(lines)) {
                Log.w(TAG, "OTA manifest failed schema validation, keeping bundled fallback")
                return
            }

            cacheFile.parentFile?.mkdirs()
            val tmpFile = File(cacheFile.parentFile, "list.txt.tmp")
            FileOutputStream(tmpFile).use { it.write(bytes) }
            if (!tmpFile.renameTo(cacheFile)) {
                cacheFile.delete()
                if (!tmpFile.renameTo(cacheFile)) {
                    tmpFile.delete()
                }
            }
        } catch (t: Throwable) {
            Log.d(TAG, "OTA manifest refresh skipped (offline or unavailable): ${t.message}")
        } finally {
            conn?.disconnect()
        }
    }

    private fun loadManifestLines(context: Context): List<String> {
        val cached = getCachedManifestFile(context)
        if (cached != null && cached.isFile && cached.length() in 1..MAX_MANIFEST_BYTES) {
            try {
                val lines = cached.readLines(Charsets.UTF_8)
                if (isValidManifest(lines)) return lines
            } catch (t: Throwable) {
                Log.w(TAG, "Failed reading cached compat manifest, falling back to asset", t)
            }
        }
        return try {
            context.assets.open(ASSET_MANIFEST_PATH).bufferedReader(Charsets.UTF_8).use { it.readLines() }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed reading bundled compat manifest asset", t)
            emptyList()
        }
    }

    private fun getCachedManifestFile(context: Context): File? {
        val baseDir = Tools.DIR_DATA?.let { File(it) } ?: context.filesDir ?: return null
        return File(File(baseDir, "compat"), "list.txt")
    }

    private fun isValidManifest(lines: List<String>): Boolean {
        var ruleCount = 0
        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            if (!trimmed.startsWith("RULE_V1|")) return false
            val parts = trimmed.split("|")
            if (parts.size < 4) return false
            ruleCount++
        }
        return ruleCount > 0
    }

    private fun isSafeEnvKey(key: String): Boolean {
        if (key.isEmpty() || !SAFE_ENV_KEY_REGEX.matches(key)) return false
        if (ALLOWED_ENV_EXACT.contains(key)) return true
        return ALLOWED_ENV_PREFIXES.any { key.startsWith(it) }
    }

    private fun matchesAnyFilename(jarNames: List<String>, pattern: String): Boolean {
        if (jarNames.isEmpty()) return false
        val regex = try {
            Regex(pattern, RegexOption.IGNORE_CASE)
        } catch (t: Throwable) {
            Log.w(TAG, "Ignoring invalid filename regex in compat manifest: $pattern")
            return false
        }
        return jarNames.any { regex.matches(it) }
    }

    private fun extractSystemProperties(jvmArgs: List<String>?): Set<String> {
        if (jvmArgs.isNullOrEmpty()) return emptySet()
        val props = HashSet<String>()
        for (arg in jvmArgs) {
            if (!arg.startsWith("-D") || arg.length <= 2) continue
            val body = arg.substring(2)
            props.add(body)
            val eqIdx = body.indexOf('=')
            if (eqIdx > 0) {
                props.add(body.substring(0, eqIdx))
            }
        }
        return props
    }

    private fun parseFlag(flag: String): Long = when (flag) {
        "EXT_COMPUTE_EMULATION" -> MASK_COMPUTE_EMULATION
        "FBO_BLIT_MULTISAMPLE_FALLBACK" -> MASK_FBO_BLIT_FALLBACK
        "IMMEDIATE_MODE_LINE_SMOOTH" -> MASK_LINE_SMOOTH
        "POLYGON_OFFSET_FIX" -> MASK_POLYGON_OFFSET
        "FORCE_CORE_PROFILE_330" -> MASK_CORE_PROFILE_330
        "IGNORE_UNSUPPORTED_DSA" -> MASK_IGNORE_DSA
        "AUTO_GLSL_PRECISION" -> MASK_AUTO_GLSL_PRECISION
        "DSA_EMULATION" -> MASK_DSA_EMULATION
        "SHADER_BINARY_CACHE" -> MASK_SHADER_BINARY_CACHE
        "INSTANCED_DRAW_FALLBACK" -> MASK_INSTANCED_DRAW_FALLBACK
        "TEXTURE_BUFFER_EMULATION" -> MASK_TEXTURE_BUFFER_EMULATION
        else -> 0L
    }

    private fun extractModIds(modsDir: File): Set<String> {
        val ids = HashSet<String>()
        if (org.libre.launcher.RustManifestParser.isAvailable()) {
            try {
                val json = org.libre.launcher.RustManifestParser.scanModIdsDir(modsDir.absolutePath)
                val arr = org.json.JSONArray(json)
                for (i in 0 until arr.length()) {
                    val id = arr.optString(i, "").trim()
                    if (id.isNotEmpty()) ids.add(id.lowercase(Locale.ROOT))
                }
                return ids
            } catch (_: Throwable) {
                // Fall back to Java scan below
            }
        }
        val jars = modsDir.listFiles { _, name ->
            name.endsWith(".jar", ignoreCase = true)
        } ?: return ids

        for (jar in jars) {
            try {
                ZipFile(jar).use { zip ->
                    zip.getEntry("fabric.mod.json")?.let { entry ->
                        readBoundedText(zip, entry)?.let { text ->
                            val id = JSONObject(text).optString("id", "").trim()
                            if (id.isNotEmpty()) ids.add(id.lowercase(Locale.ROOT))
                        }
                    }
                    zip.getEntry("quilt.mod.json")?.let { entry ->
                        readBoundedText(zip, entry)?.let { text ->
                            val id = JSONObject(text).optJSONObject("quilt_loader")?.optString("id", "")?.trim() ?: ""
                            if (id.isNotEmpty()) ids.add(id.lowercase(Locale.ROOT))
                        }
                    }
                    val tomlEntry = zip.getEntry("META-INF/neoforge.mods.toml")
                        ?: zip.getEntry("META-INF/mods.toml")
                    if (tomlEntry != null) {
                        readBoundedText(zip, tomlEntry)?.let { text ->
                            extractTomlModIds(text, ids)
                        }
                    }
                }
            } catch (_: Throwable) {
                // Ignore malformed or unreadable mod archives
            }
        }
        return ids
    }

    private fun readBoundedText(zip: ZipFile, entry: java.util.zip.ZipEntry): String? {
        if (entry.size > MAX_MOD_META_BYTES) return null
        zip.getInputStream(entry).use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(4096)
            var total = 0
            while (true) {
                val read = input.read(buf)
                if (read == -1) break
                total += read
                if (total > MAX_MOD_META_BYTES) return null
                out.write(buf, 0, read)
            }
            return out.toString("UTF-8")
        }
    }

    private fun extractTomlModIds(toml: String, outIds: MutableSet<String>) {
        var inMods = false
        var inDeps = false
        for (rawLine in toml.lines()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            if (line.startsWith("[")) {
                inMods = line.startsWith("[[mods]]") || line.startsWith("[mods]")
                inDeps = line.startsWith("[[dependencies") || line.startsWith("[dependencies")
                continue
            }
            if (!inMods || inDeps) continue
            val eqIdx = line.indexOf('=')
            if (eqIdx <= 0) continue
            val key = line.substring(0, eqIdx).trim()
            if (!key.equals("modId", ignoreCase = true)) continue
            var value = line.substring(eqIdx + 1).trim()
            val commentIdx = value.indexOf('#')
            if (commentIdx >= 0) value = value.substring(0, commentIdx).trim()
            if ((value.startsWith("\"") && value.endsWith("\"") && value.length >= 2) ||
                (value.startsWith("'") && value.endsWith("'") && value.length >= 2)
            ) {
                value = value.substring(1, value.length - 1)
            }
            if (value.isNotEmpty()) {
                outIds.add(value.lowercase(Locale.ROOT))
            }
        }
    }
}
