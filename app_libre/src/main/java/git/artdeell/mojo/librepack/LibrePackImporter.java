package git.artdeell.mojo.librepack;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import android.util.Log;

import androidx.annotation.Nullable;

import git.artdeell.mojo.R;
import git.artdeell.mojo.Tools;
import git.artdeell.mojo.instances.Instance;
import git.artdeell.mojo.instances.Instances;
import git.artdeell.mojo.utils.FileUtils;
import git.artdeell.mojo.utils.JSONUtils;
import git.artdeell.mojo.utils.ZipUtils;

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
        } catch (IOException e) {
            Log.e(TAG, "Extraction failed", e);
            listener.onError(appContext.getString(R.string.librepack_import_error_extract) + ": " + e.getMessage());
        } finally {
            tmpFile.delete();
        }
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

            Instance stub;
            try (InputStream metaStream = zip.getInputStream(metaEntry)) {
                String json = IOUtils.toString(metaStream, "UTF-8");
                stub = Tools.GLOBAL_GSON.fromJson(json, Instance.class);
            }
            if (stub == null) throw new IOException("Could not parse instance.json");

            String rawName = (stub.name != null && !stub.name.trim().isEmpty())
                    ? stub.name.trim() : "librepack_import";
            String nameHint = rawName.replaceAll("[^a-zA-Z0-9._\\- ]", "_").trim();
            if (nameHint.isEmpty() || ".".equals(nameHint) || "..".equals(nameHint) || nameHint.contains("..")) {
                nameHint = "librepack_import";
            }

            // Create a fresh instance shell
            Instance newInstance = Instances.createInstance(inst -> {
                inst.name        = stub.name;
                inst.versionId   = stub.versionId;
                inst.icon        = stub.icon;
                inst.loader      = stub.loader;
                inst.renderer    = stub.renderer;
                inst.driver      = stub.driver;
                inst.jvmArgs     = stub.jvmArgs;
                inst.argsMode    = stub.argsMode;
                inst.selectedRuntime = stub.selectedRuntime;
                inst.controlLayout   = stub.controlLayout;
                inst.sharedData  = false;
            }, nameHint);

            String instanceKey = newInstance.getKey();
            File instanceRoot = new File(Instances.getInstancePath(), instanceKey);
            File gameDir = newInstance.getGameDirectory();

            // Extract icon.webp if present
            ZipEntry iconEntry = zip.getEntry("icon.webp");
            if (iconEntry != null) {
                File iconDest = new File(instanceRoot, "icon.webp");
                FileUtils.ensureParentDirectory(iconDest);
                try (InputStream is = zip.getInputStream(iconEntry);
                     OutputStream os = new FileOutputStream(iconDest)) {
                    IOUtils.copy(is, os);
                }
            }

            // Extract data/ into the game directory (guard against Zip Slip path traversal)
            FileUtils.ensureDirectory(gameDir);
            String canonicalGameDir = gameDir.getCanonicalPath();
            String canonicalPrefix = canonicalGameDir.endsWith(File.separator)
                    ? canonicalGameDir : canonicalGameDir + File.separator;
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (!name.startsWith("data/") || entry.isDirectory()) continue;
                String relative = name.substring("data/".length());
                if (relative.isEmpty() || "mojo_instance.json".equals(relative) || "icon.webp".equals(relative)) {
                    continue;
                }
                File dest = new File(gameDir, relative);
                String canonicalDest = dest.getCanonicalPath();
                if (!canonicalDest.startsWith(canonicalPrefix)) {
                    throw new IOException("Blocked unsafe archive entry path: " + name);
                }
                FileUtils.ensureParentDirectory(dest);
                try (InputStream is = zip.getInputStream(entry);
                     OutputStream os = new FileOutputStream(dest)) {
                    IOUtils.copy(is, os);
                }
            }

            return newInstance.name != null ? newInstance.name : instanceKey;
        }
    }
}
