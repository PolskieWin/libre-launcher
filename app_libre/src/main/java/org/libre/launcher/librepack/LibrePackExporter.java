package org.libre.launcher.librepack;

import androidx.annotation.Nullable;

import org.libre.launcher.instances.Instance;
import org.libre.launcher.instances.Instances;
import org.libre.launcher.utils.ZipUtils;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.ZipOutputStream;
/**
 * Packs an instance directory into a .librepack archive (a plain ZIP).
 * Layout inside the archive:
 *   instance.json          — instance metadata (copied from mojo_instance.json)
 *   icon.webp              — custom icon, if present
 *   data/                  — recursive copy of the instance game directory (excluding saves/, logs/, crash-reports/)
 *
 * The archive is written to a temporary file first so callers get an atomic result.
 */
public final class LibrePackExporter {

    public interface ProgressListener {
        void onProgress(String message);
    }

    private LibrePackExporter() {}

    /**
     * @param instance   the instance to export
     * @param outputFile destination .librepack file
     * @param listener   optional progress callback, called on the calling thread
     * @throws IOException on any I/O failure
     */
    public static void export(Instance instance, File outputFile,
                              @Nullable ProgressListener listener) throws IOException {
        // mInstanceRoot is protected; derive the instance root from its key
        String instanceKey = instance.getKey();
        File instanceRoot = (instanceKey != null)
                ? new File(Instances.getInstancePath(), instanceKey)
                : null;
        File gameDir = instance.getGameDirectory();

        if (org.libre.launcher.RustManifestParser.isAvailable()) {
            if (listener != null) listener.onProgress(outputFile.getName());
            String err = org.libre.launcher.RustManifestParser.exportLibrepack(
                    instanceRoot != null ? instanceRoot.getAbsolutePath() : "",
                    gameDir != null ? gameDir.getAbsolutePath() : "",
                    outputFile.getAbsolutePath()
            );
            if (err == null || err.isEmpty()) {
                return;
            }
            throw new IOException(err);
        }

        File parentDir = outputFile.getParentFile();
        if (parentDir != null && !parentDir.exists() && !parentDir.mkdirs()) {
            throw new IOException("Could not create export directory: " + parentDir);
        }
        File tmpOut = new File(parentDir, outputFile.getName() + ".tmp");
        String tmpOutCanonical = tmpOut.getCanonicalPath();
        String outputCanonical = outputFile.getCanonicalPath();
        try (FileOutputStream fos = new FileOutputStream(tmpOut);
             ZipOutputStream zos = new ZipOutputStream(fos)) {

            if (instanceRoot != null) {
                // 1. mojo_instance.json (stored in the archive as instance.json)
                File metadata = new File(instanceRoot, "mojo_instance.json");
                if (metadata.exists()) {
                    if (listener != null) listener.onProgress("instance.json");
                    ZipUtils.putFile(zos, "instance.json", metadata);
                }

                // 2. custom icon
                File icon = new File(instanceRoot, "icon.webp");
                if (icon.exists()) {
                    if (listener != null) listener.onProgress("icon.webp");
                    ZipUtils.putFile(zos, "icon.webp", icon);
                }
            }

            // 3. game directory contents under data/
            if (gameDir != null && gameDir.isDirectory()) {
                String canonicalGameDir = gameDir.getCanonicalPath();
                String canonicalRootPrefix = canonicalGameDir.endsWith(File.separator)
                        ? canonicalGameDir : canonicalGameDir + File.separator;
                Set<String> visitedDirs = new HashSet<>();
                visitedDirs.add(canonicalGameDir);
                packDirectory(zos, gameDir, "data/", canonicalRootPrefix, visitedDirs,
                        tmpOutCanonical, outputCanonical, listener);
            }

            zos.finish();
        } catch (Throwable t) {
            tmpOut.delete();
            if (t instanceof IOException) throw (IOException) t;
            if (t instanceof RuntimeException) throw (RuntimeException) t;
            if (t instanceof Error) throw (Error) t;
            throw new IOException(t);
        }

        if (!tmpOut.renameTo(outputFile)) {
            if (outputFile.exists() && !outputFile.delete()) {
                tmpOut.delete();
                throw new IOException("Could not replace existing file: " + outputFile);
            }
            if (!tmpOut.renameTo(outputFile)) {
                tmpOut.delete();
                throw new IOException("Could not finalize export file: " + outputFile);
            }
        }
    }

    private static void packDirectory(ZipOutputStream zos, File dir,
                                      String prefix,
                                      String canonicalRootPrefix,
                                      Set<String> visitedDirs,
                                      String skipTmpCanonical,
                                      String skipOutCanonical,
                                      @Nullable ProgressListener listener) throws IOException {
        File[] entries = dir.listFiles();
        if (entries == null) return;
        for (File entry : entries) {
            if ("data/".equals(prefix)) {
                String name = entry.getName();
                if ("saves".equals(name) || "logs".equals(name) || "crash-reports".equals(name)
                        || "mojo_instance.json".equals(name) || "icon.webp".equals(name)) {
                    continue;
                }
            }
            String entryCanonical = entry.getCanonicalPath();
            if (entryCanonical.equals(skipTmpCanonical) || entryCanonical.equals(skipOutCanonical)) {
                continue;
            }
            // Skip symlinks pointing outside gameDir or forming cycles
            if (!entryCanonical.startsWith(canonicalRootPrefix)) {
                continue;
            }
            String entryPath = prefix + entry.getName();
            if (entry.isDirectory()) {
                if (!visitedDirs.add(entryCanonical)) continue;
                packDirectory(zos, entry, entryPath + "/", canonicalRootPrefix, visitedDirs,
                        skipTmpCanonical, skipOutCanonical, listener);
            } else {
                if (listener != null) listener.onProgress(entry.getName());
                ZipUtils.putFile(zos, entryPath, entry);
            }
        }
    }
}
