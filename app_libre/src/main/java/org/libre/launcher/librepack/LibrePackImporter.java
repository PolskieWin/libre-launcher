package org.libre.launcher.librepack;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import android.util.Log;

import androidx.annotation.Nullable;

import org.libre.launcher.R;
import org.libre.launcher.Tools;
import org.libre.launcher.instances.Instance;
import org.libre.launcher.instances.Instances;
import org.libre.launcher.utils.FileUtils;
import org.libre.launcher.utils.JSONUtils;
import org.libre.launcher.utils.ZipUtils;

import org.apache.commons.io.IOUtils;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.Enumeration;

/**
 * Imports a .librepack archive as a new instance.
 * The archive layout must match what {@link LibrePackExporter} produces:
 *   instance.json  — instance metadata
 *   icon.webp      — optional custom icon
 *   data/          — game directory contents
 */
public final class LibrePackImporter {
    private static final String TAG = "LibrePackImporter";

    private LibrePackImporter() {}

    public interface ResultListener {
        void onSuccess(String instanceName);
        void onError(String message);
    }

    /**
     * Copies the URI to cache, then extracts it as a new instance. Must be called from a
     * background thread.
     */
    public static void importAsync(Context context, Uri uri, ResultListener listener) {
        Context appContext = context.getApplicationContext();
        ContentResolver cr = appContext.getContentResolver();

        File tmpFile = null;
        try {
            FileUtils.ensureDirectory(Tools.DIR_CACHE);
            tmpFile = File.createTempFile("librepack_", ".lp.tmp", Tools.DIR_CACHE);
            try (InputStream in = cr.openInputStream(uri)) {
                if (in == null) {
                    tmpFile.delete();
                    listener.onError(appContext.getString(R.string.librepack_import_error_read));
                    return;
                }
                try (OutputStream out = new FileOutputStream(tmpFile)) {
                    IOUtils.copy(in, out);
                }
            }
        } catch (IOException e) {
            Log.e(TAG, "Copy to cache failed", e);
            if (tmpFile != null) tmpFile.delete();
            listener.onError(appContext.getString(R.string.librepack_import_error_read));
            return;
        }

        try {
            String instanceName = extractPack(tmpFile);
            listener.onSuccess(instanceName);
        } catch (Exception e) {
            Log.e(TAG, "Extraction failed", e);
            String msg = e.getMessage();
            listener.onError(appContext.getString(R.string.librepack_import_error_extract)
                    + (msg != null && !msg.isEmpty() ? ": " + msg : ""));
        } finally {
            tmpFile.delete();
        }
    }

    private static String sanitizeSinglePathToken(@Nullable String token) {
        if (token == null) return null;
        String trimmed = token.trim();
        if (trimmed.isEmpty() || trimmed.contains("..") || trimmed.contains("/") || trimmed.contains("\\")) {
            return null;
        }
        return trimmed;
    }

    private static long copyBounded(InputStream in, OutputStream out, long maxBytes) throws IOException {
        byte[] buf = new byte[8192];
        long total = 0L;
        int read;
        while ((read = in.read(buf)) != -1) {
            total += read;
            if (total > maxBytes) {
                throw new IOException("Archive entry exceeds allowed size limit");
            }
            out.write(buf, 0, read);
        }
        return total;
    }

    private static String extractPack(File zipFile) throws IOException {
        try (ZipFile zip = new ZipFile(zipFile)) {
            // Read instance.json (or legacy mojo_instance.json) to find or build the instance name
            ZipEntry metaEntry = zip.getEntry("instance.json");
            if (metaEntry == null) {
                metaEntry = zip.getEntry("mojo_instance.json");
            }
            if (metaEntry == null) {
                throw new IOException("Not a valid .librepack — missing instance.json");
            }
            if (metaEntry.getSize() > 1024L * 1024L) {
                throw new IOException("instance.json exceeds maximum allowed size");
            }

            Instance stub;
            try (InputStream metaStream = zip.getInputStream(metaEntry)) {
                byte[] buf = new byte[4096];
                java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
                int read;
                int total = 0;
                while ((read = metaStream.read(buf)) != -1) {
                    total += read;
                    if (total > 1024 * 1024) {
                        throw new IOException("instance.json exceeds maximum allowed size");
                    }
                    baos.write(buf, 0, read);
                }
                String json = baos.toString("UTF-8");
                stub = Tools.GLOBAL_GSON.fromJson(json, Instance.class);
            }
            if (stub == null) throw new IOException("Could not parse instance.json");

            String rawName = (stub.name != null && !stub.name.trim().isEmpty())
                    ? stub.name.trim() : "librepack_import";
            String nameHint = rawName.replaceAll("[^a-zA-Z0-9._\\- ]", "_").trim();
            if (nameHint.isEmpty() || ".".equals(nameHint) || "..".equals(nameHint) || nameHint.contains("..")) {
                nameHint = "librepack_import";
            }

            String safeIcon = sanitizeSinglePathToken(stub.icon);
            String safeControlLayout = sanitizeSinglePathToken(stub.controlLayout);

            // Create a fresh instance shell
            Instance newInstance = Instances.createInstance(inst -> {
                inst.name        = stub.name;
                inst.versionId   = stub.versionId;
                inst.icon        = safeIcon;
                inst.loader      = stub.loader;
                inst.renderer    = stub.renderer;
                inst.driver      = stub.driver;
                inst.jvmArgs     = stub.jvmArgs;
                inst.argsMode    = stub.argsMode;
                inst.selectedRuntime = stub.selectedRuntime;
                inst.controlLayout   = safeControlLayout;
                inst.sharedData  = false;
            }, nameHint);

            try {
                String instanceKey = newInstance.getKey();
                File instanceRoot = new File(Instances.getInstancePath(), instanceKey);
                File gameDir = newInstance.getGameDirectory();

                String canonicalMeta = new File(instanceRoot, "mojo_instance.json").getCanonicalPath();
                String canonicalIcon = new File(instanceRoot, "icon.webp").getCanonicalPath();

                // Extract icon.webp if present (bounded against spoofed ZIP size headers)
                ZipEntry iconEntry = zip.getEntry("icon.webp");
                if (iconEntry != null && iconEntry.getSize() <= 10L * 1024L * 1024L) {
                    File iconDest = new File(instanceRoot, "icon.webp");
                    FileUtils.ensureParentDirectory(iconDest);
                    try (InputStream is = zip.getInputStream(iconEntry);
                         OutputStream os = new FileOutputStream(iconDest)) {
                        copyBounded(is, os, 10L * 1024L * 1024L);
                    }
                }

                // Extract data/ into the game directory (guard against Zip Slip and zip bombs)
                FileUtils.ensureDirectory(gameDir);
                String canonicalGameDir = gameDir.getCanonicalPath();
                String canonicalPrefix = canonicalGameDir.endsWith(File.separator)
                        ? canonicalGameDir : canonicalGameDir + File.separator;
                boolean hasProtectedInData = false;
                Enumeration<? extends ZipEntry> scanEntries = zip.entries();
                while (scanEntries.hasMoreElements()) {
                    ZipEntry entry = scanEntries.nextElement();
                    String norm = entry.getName().replace('\\', '/');
                    if (!norm.startsWith("data/")) continue;
                    String rel = norm.substring("data/".length());
                    if (rel.isEmpty()) continue;
                    String canonicalCandidate = new File(gameDir, rel).getCanonicalPath();
                    if (!canonicalCandidate.startsWith(canonicalPrefix)) {
                        throw new IOException("Blocked unsafe archive entry path: " + entry.getName());
                    }
                    if (canonicalCandidate.equals(canonicalMeta) || canonicalCandidate.equals(canonicalIcon)) {
                        hasProtectedInData = true;
                        break;
                    }
                }
                boolean extractedWithRust = false;
                if (!hasProtectedInData && org.libre.launcher.RustExtractor.isAvailable()) {
                    int rc = org.libre.launcher.RustExtractor.extractSubdir(
                            zipFile.getAbsolutePath(), "data/", gameDir.getAbsolutePath());
                    if (rc == 0) {
                        extractedWithRust = true;
                    } else if (rc == -10) {
                        throw new IOException("Blocked unsafe archive entry path or symlink in .librepack");
                    } else if (rc == -11) {
                        throw new IOException("Archive exceeds extraction byte budget");
                    } else {
                        Log.w(TAG, "RustExtractor returned " + rc + ", falling back to Java extraction");
                    }
                }
                if (!extractedWithRust) {
                    long remainingBudget = 2L * 1024L * 1024L * 1024L;
                    Enumeration<? extends ZipEntry> entries = zip.entries();
                    while (entries.hasMoreElements()) {
                        ZipEntry entry = entries.nextElement();
                        String name = entry.getName().replace('\\', '/');
                        if (!name.startsWith("data/") || entry.isDirectory()) continue;
                        String relative = name.substring("data/".length());
                        if (relative.isEmpty()) continue;
                        File dest = new File(gameDir, relative);
                        String canonicalDest = dest.getCanonicalPath();
                        if (!canonicalDest.startsWith(canonicalPrefix)) {
                            throw new IOException("Blocked unsafe archive entry path: " + entry.getName());
                        }
                        if (canonicalDest.equals(canonicalMeta) || canonicalDest.equals(canonicalIcon)) {
                            continue;
                        }
                        FileUtils.ensureParentDirectory(dest);
                        try (InputStream is = zip.getInputStream(entry);
                             OutputStream os = new FileOutputStream(dest)) {
                            remainingBudget -= copyBounded(is, os, remainingBudget);
                        }
                    }
                }

                return newInstance.name != null ? newInstance.name : instanceKey;
            } catch (Exception e) {
                try {
                    Instances.removeInstance(newInstance);
                } catch (Exception cleanupErr) {
                    Log.w(TAG, "Failed to clean up partial instance after import error", cleanupErr);
                }
                if (e instanceof IOException) throw (IOException) e;
                throw new IOException(e.getMessage(), e);
            }
        }
    }
}
