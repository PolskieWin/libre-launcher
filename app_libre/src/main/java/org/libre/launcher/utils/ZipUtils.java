package org.libre.launcher.utils;

import org.apache.commons.io.IOUtils;
import org.libre.launcher.RustExtractor;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import java.util.zip.ZipInputStream;

public class ZipUtils {
    private static final long MAX_EXTRACTED_BYTES = 2L * 1024L * 1024L * 1024L;
    private static final int RUST_ERR_UNSAFE_PATH = -10;
    private static final int RUST_ERR_ZIP_BOMB = -11;

    private static long copyBounded(InputStream input, OutputStream output, long remainingBudget) throws IOException {
        byte[] buf = new byte[64 * 1024];
        long total = 0;
        int n;
        while ((n = input.read(buf)) != -1) {
            total += n;
            if (total > remainingBudget) {
                throw new IOException("Archive exceeds extraction byte budget");
            }
            output.write(buf, 0, n);
        }
        return total;
    }

    private static String normalizeDirPrefix(String dirName) {
        if (dirName == null) return "";
        String p = dirName.replace('\\', '/');
        while (p.startsWith("/")) p = p.substring(1);
        while (p.endsWith("/")) p = p.substring(0, p.length() - 1);
        return p.isEmpty() ? "" : p + "/";
    }

    /**
     * Gets an InputStream for a given ZIP entry, throwing an IOException if the ZIP entry does not
     * exist.
     * @param zipFile The ZipFile to get the entry from
     * @param entryPath The full path inside of the ZipFile
     * @return The InputStream provided by the ZipFile
     * @throws IOException if the entry was not found
     */
    public static InputStream getEntryStream(ZipFile zipFile, String entryPath) throws IOException{
        ZipEntry entry = zipFile.getEntry(entryPath);
        if(entry == null) throw new IOException("No entry in ZIP file: "+entryPath);
        return zipFile.getInputStream(entry);
    }

    /**
     * Extracts all files in a ZipFile inside of a given directory to a given destination directory
     * How to specify dirName:
     * If you want to extract all files in the ZipFile, specify ""
     * If you want to extract a single directory, specify its full path followed by a trailing /
     * @param zipFile The ZipFile to extract files from
     * @param dirName The directory to extract the files from
     * @param destination The destination directory to extract the files into
     * @throws IOException if it was not possible to create a directory or file extraction failed
     */
    public static void zipExtract(ZipFile zipFile, String dirName, File destination) throws IOException {
        String normalizedPrefix = normalizeDirPrefix(dirName);
        if (RustExtractor.isAvailable()) {
            String zipPath = zipFile.getName();
            if (zipPath != null && !zipPath.isEmpty()) {
                int rc = normalizedPrefix.isEmpty()
                        ? RustExtractor.extractZip(zipPath, destination.getAbsolutePath())
                        : RustExtractor.extractSubdir(zipPath, normalizedPrefix, destination.getAbsolutePath());
                if (rc == 0) return;
                if (rc == RUST_ERR_UNSAFE_PATH) {
                    throw new IOException("Blocked unsafe ZIP entry path or symlink in " + zipPath);
                }
                if (rc == RUST_ERR_ZIP_BOMB) {
                    throw new IOException("Archive exceeds extraction byte budget: " + zipPath);
                }
            }
        }
        FileUtils.ensureDirectory(destination);
        String canonicalDest = destination.getCanonicalPath();
        String canonicalPrefix = canonicalDest.endsWith(File.separator)
                ? canonicalDest : canonicalDest + File.separator;

        long remainingBudget = MAX_EXTRACTED_BYTES;
        Enumeration<? extends ZipEntry> zipEntries = zipFile.entries();
        int dirNameLen = normalizedPrefix.length();
        while(zipEntries.hasMoreElements()) {
            ZipEntry zipEntry = zipEntries.nextElement();
            String entryName = zipEntry.getName().replace('\\', '/');
            if(!entryName.startsWith(normalizedPrefix) || zipEntry.isDirectory()) continue;
            String relative = entryName.substring(dirNameLen);
            if (relative.isEmpty()) continue;
            File zipDestination = new File(destination, relative);
            if (!zipDestination.getCanonicalPath().startsWith(canonicalPrefix)) {
                throw new IOException("Blocked unsafe ZIP entry path: " + entryName);
            }
            FileUtils.ensureParentDirectory(zipDestination);
            try (InputStream inputStream = zipFile.getInputStream(zipEntry);
                 OutputStream outputStream = new FileOutputStream(zipDestination)) {
                remainingBudget -= copyBounded(inputStream, outputStream, remainingBudget);
            }
        }
    }

    /**
     * Extract ZipInputStream to destination
     * @param inputStream ZipInputStream
     * @param destination Destination path
     * @throws IOException if file extraction failed
     */
    public static void zipStreamExtract(ZipInputStream inputStream, File destination) throws IOException {
        FileUtils.ensureDirectory(destination);
        String canonicalDest = destination.getCanonicalPath();
        String canonicalPrefix = canonicalDest.endsWith(File.separator)
                ? canonicalDest : canonicalDest + File.separator;

        long remainingBudget = MAX_EXTRACTED_BYTES;
        ZipEntry entry;
        while((entry = inputStream.getNextEntry()) != null) {
            File target = new File(destination, entry.getName().replace('\\', '/'));
            String canonicalTarget = target.getCanonicalPath();
            if (!canonicalTarget.equals(canonicalDest) && !canonicalTarget.startsWith(canonicalPrefix)) {
                throw new IOException("Blocked unsafe ZIP entry path: " + entry.getName());
            }
            if(entry.isDirectory()) {
                FileUtils.ensureDirectory(target);
                continue;
            }
            FileUtils.ensureParentDirectory(target);
            try(FileOutputStream fs = new FileOutputStream(target)) {
                remainingBudget -= copyBounded(inputStream, fs, remainingBudget);
            }
        }
    }

    /** Writes the given bytes into the ZipOutputStream as a new entry. */
    public static void putBytes(ZipOutputStream zipOutputStream, String entryName, byte[] data) throws IOException {
        zipOutputStream.putNextEntry(new ZipEntry(entryName));
        zipOutputStream.write(data);
        zipOutputStream.closeEntry();
    }

    /** Copies a file into the ZipOutputStream as a new entry. */
    public static void putFile(ZipOutputStream zipOutputStream, String entryName, File file) throws IOException {
        zipOutputStream.putNextEntry(new ZipEntry(entryName));
        try (InputStream inputStream = new java.io.FileInputStream(file)) {
            IOUtils.copy(inputStream, zipOutputStream);
        }
        zipOutputStream.closeEntry();
    }
}
