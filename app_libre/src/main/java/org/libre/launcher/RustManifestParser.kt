package org.libre.launcher

import android.util.Log
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.IOException

object RustManifestParser {
    private const val TAG = "RustManifestParser"
    private val available: Boolean = try {
        System.loadLibrary("libre_extractor")
        true
    } catch (t: Throwable) {
        Log.w(TAG, "liblibre_extractor.so unavailable, falling back to Java Gson parser", t)
        false
    }

    @JvmStatic
    fun isAvailable(): Boolean = available

    @JvmStatic
    external fun parseMrpackFromZip(zipPath: String): String?

    @JvmStatic
    external fun parseMrpackJson(rawJson: String): String?

    @JvmStatic
    external fun parseCurseforgeFromZip(zipPath: String): String?

    @JvmStatic
    external fun parseCurseforgeJson(rawJson: String): String?

    @JvmStatic
    external fun parseVersionJson(pathOrJson: String): String?

    @JvmStatic
    external fun scanModsDir(modsDirPath: String): String?

    @JvmStatic
    external fun resolveVersionJson(versionsDir: String, versionName: String, skipInheriting: Boolean): String?

    @JvmStatic
    external fun shouldSkipArg(arg: String): Boolean

    @JvmStatic
    external fun tokenizeLineJson(line: String): String?

    @JvmStatic
    external fun ensureForgeNeoForgeArgsJson(argsJson: String, versionId: String, targetJava: Int): String?

    @JvmStatic
    external fun detectMrpackDependenciesJson(versionsDir: String, versionId: String): String?

    @JvmStatic
    external fun curseforgeCheckRequiredFields(metadataJson: String): String?

    @JvmStatic
    external fun curseforgeGetSha1(metadataJson: String): String?

    @JvmStatic
    external fun curseforgeVerifyManifest(manifestJson: String): Boolean

    @JvmStatic
    external fun curseforgeEdgeUrl(fileId: Long, fileName: String): String?

    @JvmStatic
    external fun joinLoaders(loadersJson: String): String?

    @JvmStatic
    external fun resolveMrpackLoaderJson(depsJson: String): String?

    @JvmStatic
    external fun sha1Hex(path: String): String?

    @JvmStatic
    external fun extractModMetaJson(jarPath: String): String?

    @JvmStatic
    external fun parseAniIndexJson(aniBytes: ByteArray): String

    @JvmStatic
    external fun extractFirstAniFrame(aniBytes: ByteArray): ByteArray?

    @JvmStatic
    external fun markdownToHtml(markdown: String): String

    @JvmStatic
    external fun lookupSocName(raw: String): String

    @JvmStatic
    external fun parseModrinthModDetailsJson(
        rawArrayJson: String,
        filterMcVersion: String,
        filterLoader: String,
    ): String

    @JvmStatic
    external fun parseCurseforgeModDetailsJson(
        rawArrayJson: String,
        filterMcVersion: String,
        filterLoader: String,
    ): String

    @JvmStatic
    external fun buildMrpackExportPlanJson(
        packName: String,
        packVersion: String,
        packSummary: String,
        dependenciesJson: String,
        jarsJson: String,
        versionFilesJson: String,
        projectsJson: String,
    ): String

    @JvmStatic
    external fun isPreferredVulkanBackend(gameDirPath: String): Boolean

    @JvmStatic
    external fun planLibreMobileEnvJson(requestJson: String): String

    @JvmStatic
    external fun selectBestTurnipDriver(candidatesJson: String, sdkInt: Int): Int

    @JvmStatic
    external fun mcVersionForNeoforge(neoVersion: String): String

    @JvmStatic
    external fun parseComparableVersion(raw: String): String

    @JvmStatic
    external fun planJreSelectionJson(requestJson: String): String

    @JvmStatic
    external fun sanitizeWorldName(name: String): String

    @JvmStatic
    external fun extractWorldZipJson(zipPath: String, savesDir: String, fallbackName: String): String

    @JvmStatic
    external fun zipWorld(worldDir: String, zipPath: String): String

    @JvmStatic
    external fun folderSize(dirPath: String): Long

    @JvmStatic
    external fun setupFakeProcFiles(
        fakeProcDir: String,
        soc: String,
        kernelVer: String,
        cpus: Int,
        nowSec: Long,
        uptimeSec: Long,
    ): Boolean

    @JvmStatic
    external fun murmur2File(path: String): Long

    @JvmStatic
    external fun sha512Hex(path: String): String?

    @JvmStatic
    external fun compareFileHash(path: String, expectedHex: String, algo: String): Int

    @JvmStatic
    external fun sha1UrlSafeBase64(input: String): String

    @JvmStatic
    external fun parseOptionsTxtJson(path: String): String?

    @JvmStatic
    external fun saveOptionsTxtJson(path: String, entriesJson: String): Boolean

    @JvmStatic
    external fun computeMcScale(guiScaleRaw: String, windowW: Int, windowH: Int): Int

    @JvmStatic
    external fun fixMcOptionsJson(entriesJson: String, isLtw: Boolean, isArmGpu: Boolean): String

    @JvmStatic
    external fun formatCompactCount(count: Long): String

    @JvmStatic
    external fun formatPlayDuration(totalSeconds: Long): String

    @JvmStatic
    external fun classifyGpuJson(
        vendor: String,
        renderer: String,
        versionStr: String,
        contextGlVersion: Int,
    ): String

    @JvmStatic
    external fun isIsoDateBefore(
        releaseTime: String,
        year: Int,
        monthZeroBased: Int,
        day: Int,
    ): Boolean

    @JvmStatic
    external fun sanitizeHomeTilesJson(tilesJson: String, columns: Int): String?

    @JvmStatic
    external fun parseHomeLayoutJson(rawJson: String): String?

    @JvmStatic
    external fun exportHomeLayoutJson(tilesJson: String, sidebarJson: String): String

    @JvmStatic
    external fun scanModIdsDir(modsDirPath: String): String

    @JvmStatic
    external fun extractModIconBytes(jarPath: String): ByteArray?

    @JvmStatic
    external fun batchSha1Dir(dirPath: String, ext: String): String

    @JvmStatic
    external fun sha256Hex(path: String): String?

    @JvmStatic
    external fun extractNatives(
        archivePath: String,
        destDir: String,
        prefix: String,
        suffix: String,
        blacklistJson: String,
        excludesJson: String,
    ): Int

    @JvmStatic
    external fun loadInstancesBatch(instancesDirPath: String): String

    @JvmStatic
    external fun exportLibrepack(instanceRoot: String, gameDir: String, outputPath: String): String

    @JvmStatic
    external fun scanRuntimesJson(runtimesDir: String): String

    @JvmStatic
    external fun readRuntimeJson(runtimesDir: String, name: String): String

    @JvmStatic
    external fun scanVulkanDriversJson(packagesDir: String): String

    @JvmStatic
    external fun readZipEntryText(zipPath: String, entryName: String): String?

    @JvmStatic
    external fun detectBtaHeuristicsJson(jarPath: String): String

    @JvmStatic
    external fun parseForgelikeMavenXmlJson(xml: String): String

    @JvmStatic
    external fun parseFabricLoaderVersionsJson(rawJson: String): String

    @JvmStatic
    external fun extractWikiCapeHashesJson(pagesJson: String): String

    @JvmStatic
    external fun deletePathFast(path: String): Boolean

    @JvmStatic
    external fun escapeFileName(name: String): String

    @JvmStatic
    @Throws(IOException::class)
    private fun unwrapObject(raw: String?, contextLabel: String): JsonObject? {
        if (raw.isNullOrEmpty()) return null
        val obj = try {
            JsonParser.parseString(raw).asJsonObject
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to parse compact JSON for $contextLabel", t)
            return null
        }
        val err = obj.get("error")?.takeIf { it.isJsonPrimitive }?.asString
        if (err == "unsafe_path") {
            throw IOException("Blocked unsafe path in $contextLabel")
        }
        return if (err != null) null else obj
    }

    @JvmStatic
    @Throws(IOException::class)
    fun parseMrpack(zipPath: String): JsonObject? {
        if (!available) return null
        return unwrapObject(parseMrpackFromZip(zipPath), "modrinth.index.json")
    }

    @JvmStatic
    @Throws(IOException::class)
    fun parseCurseforge(zipPath: String): JsonObject? {
        if (!available) return null
        return unwrapObject(parseCurseforgeFromZip(zipPath), "manifest.json")
    }

    @JvmStatic
    @Throws(IOException::class)
    fun parseVersionSummary(pathOrJson: String): JsonObject? {
        if (!available) return null
        return unwrapObject(parseVersionJson(pathOrJson), "version.json")
    }

    @JvmStatic
    @Throws(IOException::class)
    fun scanMods(modsDirPath: String): JsonObject? {
        if (!available) return null
        return unwrapObject(scanModsDir(modsDirPath), "mods scan")
    }

    @JvmStatic
    fun resolveVersion(versionsDir: String, versionName: String, skipInheriting: Boolean): String? {
        if (!available) return null
        return resolveVersionJson(versionsDir, versionName, skipInheriting)
    }

    @JvmStatic
    fun getStringOrNull(obj: JsonObject?, key: String): String? {
        val el = obj?.get(key) ?: return null
        return if (el.isJsonPrimitive && !el.isJsonNull) el.asString else null
    }

    @JvmStatic
    fun getArrayOrNull(obj: JsonObject?, key: String): JsonArray? {
        val el = obj?.get(key) ?: return null
        return if (el.isJsonArray) el.asJsonArray else null
    }
}
