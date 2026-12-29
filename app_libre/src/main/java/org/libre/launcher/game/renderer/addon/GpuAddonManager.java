package org.libre.launcher.game.renderer.addon;

import android.content.Context;
import android.net.Uri;
import android.system.ErrnoException;
import android.system.Os;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;
import org.libre.launcher.Tools;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Manages downloadable GPU add-on libraries (Mesa Zink/Freedreno/Turnip and ANGLE)
 * stored under {@code <DIR_DATA>/gpu_addons/}.
 *
 * Safe to call from {@code :mgquery} or early startup where {@link Tools#DIR_DATA} may be null.
 */
public final class GpuAddonManager {
    private static final String TAG = "GpuAddonManager";

    public static final String MANIFEST_URL =
            "https://github.com/PolskieWin/libre-gpu-addons/releases/latest/download/manifest.json";

    public static final String MESA_ID = "mesa-zink-turnip";
    public static final String ANGLE_ID = "angle-vulkan";

    public static final String MESA_SUBDIR = "mesa";
    public static final String ANGLE_SUBDIR = "angle";
    public static final String TURNIP_LIB = "libvulkan_freedreno.so";

    public static final String[] MESA_REQUIRED_LIBS = new String[] {
            "libEGL_mesa.so",
            "libgallium_dri.so",
            "libdrm.so"
    };

    public static final String[] ANGLE_REQUIRED_LIBS = new String[] {
            "libEGL_angle.so",
            "libGLESv2_angle.so"
    };

    private static final String ADDONS_ROOT_NAME = "gpu_addons";
    private static final String TMP_DIR_NAME = "gpu_addons_tmp";
    private static final String META_FILENAME = "meta.json";

    private static final int CONNECT_TIMEOUT_MS = 15_000;
    private static final int READ_TIMEOUT_MS = 15_000;
    private static final int MAX_REDIRECTS = 5;
    private static final long MAX_MANIFEST_BYTES = 1024L * 1024L;
    private static final long MAX_DOWNLOAD_BYTES = 512L * 1024L * 1024L;
    private static final long MAX_EXTRACTED_BYTES = 1024L * 1024L * 1024L;
    private static final int MAX_ZIP_ENTRIES = 512;

    private static final Object INSTALL_LOCK = new Object();

    private GpuAddonManager() {}

    public interface ProgressCallback {
        void onProgress(String stage, long done, long total);
    }

    public static final class CancelledException extends IOException {
        public CancelledException() {
            super("Operation cancelled");
        }
    }

    public static final class AddonInfo {
        public final String id;
        public final String filename;
        public final String version;
        public final String commit;
        public final String abi;
        public final long size;
        public final String sha256;
        public final String url;
        public final String releaseTag;

        public AddonInfo(
                String id,
                String filename,
                String version,
                String commit,
                String abi,
                long size,
                String sha256,
                String url,
                String releaseTag
        ) {
            this.id = id;
            this.filename = filename;
            this.version = version;
            this.commit = commit;
            this.abi = abi;
            this.size = size;
            this.sha256 = sha256;
            this.url = url;
            this.releaseTag = releaseTag;
        }
    }

    public static final class Manifest {
        public final int schemaVersion;
        public final String releaseTag;
        public final Map<String, AddonInfo> addons;

        public Manifest(int schemaVersion, String releaseTag, Map<String, AddonInfo> addons) {
            this.schemaVersion = schemaVersion;
            this.releaseTag = releaseTag;
            this.addons = Collections.unmodifiableMap(addons);
        }

        public AddonInfo getAddon(String id) {
            return id == null ? null : addons.get(id);
        }
    }

    // ---- Directory & availability resolvers ----

    public static File getDataDir(Context context) {
        if (Tools.DIR_DATA != null && !Tools.DIR_DATA.isEmpty()) {
            return new File(Tools.DIR_DATA);
        }
        Context ctx = context != null ? context : Tools.APP_CONTEXT;
        if (ctx != null) {
            File filesDir = ctx.getFilesDir();
            if (filesDir != null) {
                File parent = filesDir.getParentFile();
                return parent != null ? parent : filesDir;
            }
        }
        return null;
    }

    private static File getNativeLibDir(Context context) {
        if (Tools.NATIVE_LIB_DIR != null && !Tools.NATIVE_LIB_DIR.isEmpty()) {
            return new File(Tools.NATIVE_LIB_DIR);
        }
        Context ctx = context != null ? context : Tools.APP_CONTEXT;
        if (ctx != null && ctx.getApplicationInfo() != null) {
            String dir = ctx.getApplicationInfo().nativeLibraryDir;
            if (dir != null && !dir.isEmpty()) {
                return new File(dir);
            }
        }
        return null;
    }

    private static File getCacheDir(Context context) {
        if (Tools.DIR_CACHE != null) {
            return Tools.DIR_CACHE;
        }
        Context ctx = context != null ? context : Tools.APP_CONTEXT;
        if (ctx != null && ctx.getCacheDir() != null) {
            return ctx.getCacheDir();
        }
        File dataDir = getDataDir(context);
        return dataDir != null ? new File(dataDir, "cache") : null;
    }

    private static File getAddonsRootDir(Context context) {
        File dataDir = getDataDir(context);
        return dataDir != null ? new File(dataDir, ADDONS_ROOT_NAME) : null;
    }

    public static File getMesaAddonDir(Context context) {
        File root = getAddonsRootDir(context);
        return root != null ? new File(root, MESA_SUBDIR) : null;
    }

    public static File getAngleAddonDir(Context context) {
        File root = getAddonsRootDir(context);
        return root != null ? new File(root, ANGLE_SUBDIR) : null;
    }

    public static File getAddonDir(Context context, String addonId) {
        if (MESA_ID.equals(addonId)) return getMesaAddonDir(context);
        if (ANGLE_ID.equals(addonId)) return getAngleAddonDir(context);
        return null;
    }

    private static boolean hasReadableFile(File dir, String name) {
        if (dir == null || name == null || name.isEmpty()) return false;
        File f = new File(dir, name);
        return f.isFile() && f.canRead();
    }

    public static boolean hasMesaLibs(File dir) {
        if (dir == null || !dir.isDirectory()) return false;
        for (String lib : MESA_REQUIRED_LIBS) {
            if (!hasReadableFile(dir, lib)) return false;
        }
        return true;
    }

    public static boolean hasAngleLibs(File dir) {
        if (dir == null || !dir.isDirectory()) return false;
        for (String lib : ANGLE_REQUIRED_LIBS) {
            if (!hasReadableFile(dir, lib)) return false;
        }
        return true;
    }

    public static boolean hasTurnipLib(File dir) {
        return dir != null && dir.isDirectory() && hasReadableFile(dir, TURNIP_LIB);
    }

    public static boolean isBundledMesa(Context context) {
        return hasMesaLibs(getNativeLibDir(context));
    }

    public static boolean isBundledAngle(Context context) {
        return hasAngleLibs(getNativeLibDir(context));
    }

    public static File resolveMesaDir(Context context) {
        File nativeDir = getNativeLibDir(context);
        if (hasMesaLibs(nativeDir)) return nativeDir;
        File addonDir = getMesaAddonDir(context);
        if (hasMesaLibs(addonDir)) return addonDir;
        return null;
    }

    public static boolean isAddonMesa(Context context) {
        return !isBundledMesa(context) && hasMesaLibs(getMesaAddonDir(context));
    }

    /**
     * Returns the add-on directory containing {@code libvulkan_freedreno.so},
     * or {@code null} if Turnip is already bundled in {@code NATIVE_LIB_DIR} or missing.
     */
    public static File resolveTurnipDir(Context context) {
        if (hasTurnipLib(getNativeLibDir(context))) return null;
        File addonDir = getMesaAddonDir(context);
        return hasTurnipLib(addonDir) ? addonDir : null;
    }

    public static File resolveAngleDir(Context context) {
        File nativeDir = getNativeLibDir(context);
        if (hasAngleLibs(nativeDir)) return nativeDir;
        File addonDir = getAngleAddonDir(context);
        if (hasAngleLibs(addonDir)) return addonDir;
        return null;
    }

    public static boolean isAddonAngle(Context context) {
        return !isBundledAngle(context) && hasAngleLibs(getAngleAddonDir(context));
    }

    public static boolean isAddonInstalled(Context context, String addonId) {
        File dir = getAddonDir(context, addonId);
        if (MESA_ID.equals(addonId)) return hasMesaLibs(dir);
        if (ANGLE_ID.equals(addonId)) return hasAngleLibs(dir);
        return false;
    }

    public static String getInstalledVersion(Context context, String addonId) {
        File dir = getAddonDir(context, addonId);
        if (dir == null || !dir.isDirectory()) return null;
        File meta = new File(dir, META_FILENAME);
        if (!meta.isFile() || !meta.canRead()) {
            return isAddonInstalled(context, addonId) ? "unknown" : null;
        }
        try {
            String raw = readSmallFile(meta, 64 * 1024);
            JSONObject obj = new JSONObject(raw);
            String version = obj.optString("version", "").trim();
            return version.isEmpty() ? "unknown" : version;
        } catch (Exception e) {
            Log.w(TAG, "Failed to read meta.json for " + addonId, e);
            return isAddonInstalled(context, addonId) ? "unknown" : null;
        }
    }

    public static long getInstalledSizeBytes(Context context, String addonId) {
        File dir = getAddonDir(context, addonId);
        return dir == null ? 0L : computeDirSize(dir);
    }

    // ---- Manifest & install ----

    public static Manifest fetchManifest() throws IOException {
        HttpURLConnection conn = openHttpsConnection(MANIFEST_URL);
        try {
            int code = conn.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                throw new IOException("HTTP " + code + " fetching manifest");
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream in = new BufferedInputStream(conn.getInputStream())) {
                byte[] buf = new byte[8192];
                long total = 0;
                int n;
                while ((n = in.read(buf)) != -1) {
                    total += n;
                    if (total > MAX_MANIFEST_BYTES) {
                        throw new IOException("Manifest exceeds maximum size");
                    }
                    out.write(buf, 0, n);
                }
            }
            return parseManifest(out.toString(StandardCharsets.UTF_8.name()));
        } finally {
            conn.disconnect();
        }
    }

    private static Manifest parseManifest(String rawJson) throws IOException {
        try {
            JSONObject root = new JSONObject(rawJson);
            int schemaVersion = root.optInt("schemaVersion", -1);
            if (schemaVersion != 1) {
                throw new IOException("Unsupported manifest schemaVersion: " + schemaVersion);
            }
            String releaseTag = root.optString("releaseTag", "").trim();
            JSONObject addonsObj = root.optJSONObject("addons");
            if (addonsObj == null) {
                throw new IOException("Manifest missing 'addons' object");
            }
            Map<String, AddonInfo> map = new HashMap<>();
            String[] knownIds = new String[] { MESA_ID, ANGLE_ID };
            for (String id : knownIds) {
                JSONObject item = addonsObj.optJSONObject(id);
                if (item == null) continue;
                String filename = item.optString("filename", "").trim();
                String version = item.optString("version", "").trim();
                String commit = item.optString("commit", "").trim();
                String abi = item.optString("abi", "").trim();
                long size = item.optLong("size", 0L);
                String sha256 = item.optString("sha256", "").trim().toLowerCase(Locale.ROOT);
                String url = item.optString("url", "").trim();
                if (!url.isEmpty() && isHttpsUrl(url)) {
                    map.put(id, new AddonInfo(id, filename, version, commit, abi, size, sha256, url, releaseTag));
                } else {
                    Log.w(TAG, "Skipping addon " + id + " with non-HTTPS or empty URL");
                }
            }
            return new Manifest(schemaVersion, releaseTag, map);
        } catch (JSONException e) {
            throw new IOException("Invalid manifest JSON: " + e.getMessage(), e);
        }
    }

    public static void installFromManifest(
            Context context,
            AddonInfo info,
            ProgressCallback callback,
            AtomicBoolean cancelled
    ) throws IOException {
        if (info == null) throw new IOException("Missing add-on metadata");
        validateAddonId(info.id);
        if (!isHttpsUrl(info.url)) {
            throw new IOException("Refusing non-HTTPS download URL");
        }
        if (info.sha256 == null || !info.sha256.matches("^[0-9a-fA-F]{64}$")) {
            throw new IOException("Missing or invalid SHA-256 digest in manifest");
        }
        checkCancelled(cancelled);

        File cacheDir = getCacheDir(context);
        if (cacheDir == null) throw new IOException("Cache directory unavailable");
        File tmpDir = new File(cacheDir, TMP_DIR_NAME);
        ensureDirectory(tmpDir);

        File tempZip = File.createTempFile(info.id + "-", ".zip", tmpDir);
        File stagingDir = null;
        try {
            report(callback, "downloading", 0L, info.size);
            String actualSha256 = downloadToFile(info.url, tempZip, info.size, callback, cancelled);
            checkCancelled(cancelled);

            report(callback, "verifying", 0L, 0L);
            if (!info.sha256.equalsIgnoreCase(actualSha256)) {
                throw new IOException("SHA-256 mismatch (expected "
                        + info.sha256.substring(0, 12) + "…, got "
                        + actualSha256.substring(0, 12) + "…)");
            }

            checkCancelled(cancelled);
            report(callback, "extracting", 0L, 0L);
            stagingDir = extractAndStage(context, tempZip, info.id,
                    info.version, actualSha256, info.releaseTag, cancelled);

            checkCancelled(cancelled);
            report(callback, "installing", 0L, 0L);
            atomicSwap(context, info.id, stagingDir);
            stagingDir = null; // Ownership moved to final destination
        } finally {
            safeDelete(tempZip);
            if (stagingDir != null) {
                deleteRecursively(stagingDir);
            }
        }
    }

    public static void installFromLocalZip(
            Context context,
            Uri uri,
            String addonId,
            ProgressCallback callback
    ) throws IOException {
        if (context == null || uri == null) throw new IOException("Invalid zip URI");
        validateAddonId(addonId);

        File cacheDir = getCacheDir(context);
        if (cacheDir == null) throw new IOException("Cache directory unavailable");
        File tmpDir = new File(cacheDir, TMP_DIR_NAME);
        ensureDirectory(tmpDir);

        File tempZip = File.createTempFile(addonId + "-local-", ".zip", tmpDir);
        File stagingDir = null;
        try {
            report(callback, "copying", 0L, 0L);
            String sha256 = copyUriToFile(context, uri, tempZip, callback);

            report(callback, "extracting", 0L, 0L);
            stagingDir = extractAndStage(context, tempZip, addonId,
                    "local", sha256, "local-import", null);

            report(callback, "installing", 0L, 0L);
            atomicSwap(context, addonId, stagingDir);
            stagingDir = null;
        } finally {
            safeDelete(tempZip);
            if (stagingDir != null) {
                deleteRecursively(stagingDir);
            }
        }
    }

    public static boolean uninstall(Context context, String addonId) {
        if (!MESA_ID.equals(addonId) && !ANGLE_ID.equals(addonId)) return false;
        synchronized (INSTALL_LOCK) {
            File target = getAddonDir(context, addonId);
            if (target == null) return false;
            if (!target.exists()) return true;
            return deleteRecursively(target);
        }
    }

    // ---- Internal helpers ----

    private static void validateAddonId(String addonId) throws IOException {
        if (!MESA_ID.equals(addonId) && !ANGLE_ID.equals(addonId)) {
            throw new IOException("Unknown add-on ID: " + addonId);
        }
    }

    private static boolean isHttpsUrl(String url) {
        if (url == null || url.isEmpty()) return false;
        try {
            URL parsed = new URL(url);
            return "https".equalsIgnoreCase(parsed.getProtocol());
        } catch (Exception e) {
            return false;
        }
    }

    private static HttpURLConnection openHttpsConnection(String urlStr) throws IOException {
        String current = urlStr;
        for (int i = 0; i <= MAX_REDIRECTS; i++) {
            if (!isHttpsUrl(current)) {
                throw new IOException("Blocked non-HTTPS URL: " + current);
            }
            URL url = new URL(current);
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestProperty("Accept-Encoding", "identity");
            conn.setRequestProperty("User-Agent", "LibreLauncher-GpuAddons/1.0");
            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_MOVED_PERM
                    || code == HttpURLConnection.HTTP_MOVED_TEMP
                    || code == HttpURLConnection.HTTP_SEE_OTHER
                    || code == 307
                    || code == 308) {
                String location = conn.getHeaderField("Location");
                conn.disconnect();
                if (location == null || location.isEmpty()) {
                    throw new IOException("Redirect without Location header");
                }
                URL next = new URL(url, location);
                current = next.toString();
                continue;
            }
            return conn;
        }
        throw new IOException("Too many redirects");
    }

    private static String downloadToFile(
            String url,
            File outFile,
            long expectedSize,
            ProgressCallback callback,
            AtomicBoolean cancelled
    ) throws IOException {
        HttpURLConnection conn = openHttpsConnection(url);
        try {
            int code = conn.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                throw new IOException("HTTP " + code + " downloading add-on");
            }
            long contentLen = conn.getContentLengthLong();
            long total = contentLen > 0 ? contentLen : expectedSize;
            MessageDigest md = newSha256();
            long written = 0;
            try (InputStream raw = new BufferedInputStream(conn.getInputStream());
                 DigestInputStream in = new DigestInputStream(raw, md);
                 OutputStream out = new BufferedOutputStream(new FileOutputStream(outFile))) {
                byte[] buf = new byte[32 * 1024];
                int n;
                long lastReport = 0;
                while ((n = in.read(buf)) != -1) {
                    checkCancelled(cancelled);
                    written += n;
                    if (written > MAX_DOWNLOAD_BYTES) {
                        throw new IOException("Download exceeds maximum allowed size");
                    }
                    out.write(buf, 0, n);
                    long now = System.currentTimeMillis();
                    if (now - lastReport >= 100L) {
                        report(callback, "downloading", written, total);
                        lastReport = now;
                    }
                }
                report(callback, "downloading", written, total > 0 ? total : written);
            }
            return toHex(md.digest());
        } finally {
            conn.disconnect();
        }
    }

    private static String copyUriToFile(
            Context context,
            Uri uri,
            File outFile,
            ProgressCallback callback
    ) throws IOException {
        InputStream opened = context.getContentResolver().openInputStream(uri);
        if (opened == null) throw new IOException("Unable to open selected file");
        MessageDigest md = newSha256();
        long written = 0;
        try (InputStream raw = new BufferedInputStream(opened);
             DigestInputStream in = new DigestInputStream(raw, md);
             OutputStream out = new BufferedOutputStream(new FileOutputStream(outFile))) {
            byte[] buf = new byte[32 * 1024];
            int n;
            while ((n = in.read(buf)) != -1) {
                written += n;
                if (written > MAX_DOWNLOAD_BYTES) {
                    throw new IOException("Selected archive exceeds maximum allowed size");
                }
                out.write(buf, 0, n);
            }
            report(callback, "copying", written, written);
        }
        return toHex(md.digest());
    }

    private static File extractAndStage(
            Context context,
            File zipFile,
            String addonId,
            String version,
            String sha256,
            String releaseTag,
            AtomicBoolean cancelled
    ) throws IOException {
        File addonsRoot = getAddonsRootDir(context);
        if (addonsRoot == null) throw new IOException("Data directory unavailable");
        ensureDirectory(addonsRoot);

        String sub = MESA_ID.equals(addonId) ? MESA_SUBDIR : ANGLE_SUBDIR;
        File stagingDir = new File(addonsRoot, ".staging-" + sub + "-" + System.currentTimeMillis());
        if (stagingDir.exists()) {
            deleteRecursively(stagingDir);
        }
        ensureDirectory(stagingDir);

        boolean ok = false;
        try {
            extractZipSafe(zipFile, stagingDir, cancelled);
            File contentDir = resolveExtractedRoot(stagingDir, addonId);
            if (contentDir == null) {
                throw new IOException("Archive is missing required libraries for " + addonId);
            }
            File finalStaging = stagingDir;
            if (!contentDir.equals(stagingDir)) {
                File promoted = new File(addonsRoot, ".promoted-" + sub + "-" + System.currentTimeMillis());
                if (promoted.exists()) deleteRecursively(promoted);
                if (!contentDir.renameTo(promoted)) {
                    throw new IOException("Failed to prepare extracted add-on directory");
                }
                deleteRecursively(stagingDir);
                stagingDir = promoted;
                finalStaging = promoted;
            }
            chmodRecursive(finalStaging);
            writeMetaJson(finalStaging, version, sha256, releaseTag);
            ok = true;
            return finalStaging;
        } finally {
            if (!ok) {
                deleteRecursively(stagingDir);
            }
        }
    }

    private static void extractZipSafe(File zipFile, File destDir, AtomicBoolean cancelled) throws IOException {
        String canonicalDest = destDir.getCanonicalPath();
        String canonicalPrefix = canonicalDest.endsWith(File.separator)
                ? canonicalDest : canonicalDest + File.separator;

        long totalExtracted = 0L;
        int entryCount = 0;
        try (ZipFile zf = new ZipFile(zipFile)) {
            Enumeration<? extends ZipEntry> entries = zf.entries();
            byte[] buf = new byte[32 * 1024];
            while (entries.hasMoreElements()) {
                checkCancelled(cancelled);
                entryCount++;
                if (entryCount > MAX_ZIP_ENTRIES) {
                    throw new IOException("Archive contains too many entries");
                }
                ZipEntry entry = entries.nextElement();
                String name = entry.getName().replace('\\', '/');
                if (name.isEmpty() || name.startsWith("/") || name.contains("../") || name.equals("..")) {
                    throw new IOException("Blocked unsafe ZIP entry: " + name);
                }
                File target = new File(destDir, name);
                String canonicalTarget = target.getCanonicalPath();
                if (!canonicalTarget.equals(canonicalDest) && !canonicalTarget.startsWith(canonicalPrefix)) {
                    throw new IOException("Blocked unsafe ZIP entry path: " + name);
                }
                if (entry.isDirectory()) {
                    ensureDirectory(target);
                    continue;
                }
                File parent = target.getParentFile();
                if (parent != null) ensureDirectory(parent);
                try (InputStream in = new BufferedInputStream(zf.getInputStream(entry));
                     OutputStream out = new BufferedOutputStream(new FileOutputStream(target))) {
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        checkCancelled(cancelled);
                        totalExtracted += n;
                        if (totalExtracted > MAX_EXTRACTED_BYTES) {
                            throw new IOException("Extracted archive exceeds maximum allowed size");
                        }
                        out.write(buf, 0, n);
                    }
                }
            }
        }
    }

    private static File resolveExtractedRoot(File stagingDir, String addonId) {
        if (matchesAddon(stagingDir, addonId)) return stagingDir;
        File[] children = stagingDir.listFiles();
        if (children != null) {
            for (File child : children) {
                if (child.isDirectory() && matchesAddon(child, addonId)) {
                    return child;
                }
            }
        }
        return null;
    }

    private static boolean matchesAddon(File dir, String addonId) {
        if (MESA_ID.equals(addonId)) return hasMesaLibs(dir);
        if (ANGLE_ID.equals(addonId)) return hasAngleLibs(dir);
        return false;
    }

    private static void chmodRecursive(File dir) {
        if (dir == null || !dir.exists()) return;
        try {
            Os.chmod(dir.getAbsolutePath(), 0755);
        } catch (ErrnoException e) {
            Log.w(TAG, "chmod 0755 failed on " + dir.getAbsolutePath(), e);
        }
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (child.isDirectory()) {
                chmodRecursive(child);
            } else if (child.getName().endsWith(".so")) {
                try {
                    Os.chmod(child.getAbsolutePath(), 0755);
                } catch (ErrnoException e) {
                    Log.w(TAG, "chmod 0755 failed on " + child.getAbsolutePath(), e);
                }
            }
        }
    }

    private static void writeMetaJson(File dir, String version, String sha256, String releaseTag)
            throws IOException {
        try {
            JSONObject obj = new JSONObject();
            obj.put("version", version == null ? "" : version);
            obj.put("sha256", sha256 == null ? "" : sha256);
            obj.put("releaseTag", releaseTag == null ? "" : releaseTag);
            File meta = new File(dir, META_FILENAME);
            try (FileOutputStream out = new FileOutputStream(meta)) {
                out.write(obj.toString().getBytes(StandardCharsets.UTF_8));
            }
            try {
                Os.chmod(meta.getAbsolutePath(), 0644);
            } catch (ErrnoException ignored) {}
        } catch (JSONException e) {
            throw new IOException("Failed to write meta.json", e);
        }
    }

    private static void atomicSwap(Context context, String addonId, File stagingDir) throws IOException {
        synchronized (INSTALL_LOCK) {
            File targetDir = getAddonDir(context, addonId);
            if (targetDir == null) throw new IOException("Target directory unavailable");
            File parent = targetDir.getParentFile();
            if (parent != null) ensureDirectory(parent);

            File backupDir = new File(parent, ".backup-" + targetDir.getName() + "-" + System.currentTimeMillis());
            boolean hadExisting = targetDir.exists();
            if (hadExisting) {
                if (!targetDir.renameTo(backupDir)) {
                    throw new IOException("Failed to move existing add-on directory aside");
                }
            }
            if (!stagingDir.renameTo(targetDir)) {
                if (hadExisting && backupDir.exists()) {
                    // Best-effort rollback
                    if (!backupDir.renameTo(targetDir)) {
                        Log.e(TAG, "Rollback rename failed for " + targetDir.getAbsolutePath());
                    }
                }
                throw new IOException("Failed to activate staged add-on directory");
            }
            if (hadExisting && backupDir.exists()) {
                deleteRecursively(backupDir);
            }
        }
    }

    private static void checkCancelled(AtomicBoolean cancelled) throws CancelledException {
        if (cancelled != null && cancelled.get()) {
            throw new CancelledException();
        }
    }

    private static void report(ProgressCallback callback, String stage, long done, long total) {
        if (callback != null) {
            callback.onProgress(stage, done, total);
        }
    }

    private static MessageDigest newSha256() throws IOException {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("SHA-256 unavailable", e);
        }
    }

    private static String toHex(byte[] bytes) {
        char[] hex = "0123456789abcdef".toCharArray();
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            out[i * 2] = hex[v >>> 4];
            out[i * 2 + 1] = hex[v & 0x0F];
        }
        return new String(out);
    }

    private static String readSmallFile(File file, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
            byte[] buf = new byte[4096];
            int total = 0;
            int n;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > maxBytes) throw new IOException("File too large: " + file.getName());
                out.write(buf, 0, n);
            }
        }
        return out.toString(StandardCharsets.UTF_8.name());
    }

    private static void ensureDirectory(File dir) throws IOException {
        if (dir.isDirectory()) return;
        if (!dir.mkdirs() && !dir.isDirectory()) {
            throw new IOException("Failed to create directory: " + dir.getAbsolutePath());
        }
    }

    private static void safeDelete(File file) {
        if (file != null && file.exists() && !file.delete()) {
            Log.w(TAG, "Failed to delete temp file: " + file.getAbsolutePath());
        }
    }

    private static boolean deleteRecursively(File file) {
        if (file == null || !file.exists()) return true;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursively(child);
                }
            }
        }
        return file.delete();
    }

    private static long computeDirSize(File file) {
        if (file == null || !file.exists()) return 0L;
        if (file.isFile()) return file.length();
        File[] children = file.listFiles();
        if (children == null) return 0L;
        long total = 0L;
        for (File child : children) {
            total += computeDirSize(child);
        }
        return total;
    }
}
