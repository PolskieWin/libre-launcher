package org.libre.launcher.utils;

import android.content.Context;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.json.JSONObject;
import org.libre.launcher.RustManifestParser;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.Locale;

import org.libre.launcher.R;
import org.libre.launcher.Tools;
import org.libre.launcher.instances.Instance;
import org.libre.launcher.instances.Instances;

/**
 * Where the worlds and datapacks of the selected instance live, a world chooser and the zip
 * extraction used when a world is downloaded from CurseForge.
 */
public final class WorldUtils {
    private static final String LEVEL_DAT = "level.dat";

    private WorldUtils() {}

    public interface OnWorldPicked {
        void onWorldPicked(@NonNull String worldFolderName);
    }

    /** Game directory of the selected instance, the default one when it can't be loaded */
    @NonNull
    public static File getGameDirectory() {
        try {
            Instance instance = Instances.loadInstance(Instances.getSelectedInstanceKey());
            if (instance != null) return instance.getGameDirectory();
        } catch (Exception ignored) {}
        return new File(Tools.DIR_GAME_NEW);
    }

    @NonNull
    public static File getSavesDirectory() {
        return new File(getGameDirectory(), "saves");
    }

    @NonNull
    public static File getScreenshotsDirectory() {
        return new File(getGameDirectory(), "screenshots");
    }

    @NonNull
    public static File getDatapacksDirectory(@NonNull String worldFolderName) {
        return new File(new File(getSavesDirectory(), worldFolderName), "datapacks");
    }

    /** The worlds in the saves folder, the most recently played one first */
    @NonNull
    public static File[] listWorlds() {
        File[] worlds = getSavesDirectory().listFiles(f -> f.isDirectory() && new File(f, LEVEL_DAT).isFile());
        if (worlds == null) return new File[0];
        Arrays.sort(worlds, (a, b) -> Long.compare(
                new File(b, LEVEL_DAT).lastModified(), new File(a, LEVEL_DAT).lastModified()));
        return worlds;
    }

    /**
     * Lets the user pick one of the worlds of the selected instance.
     * @param context an Activity context, the chooser is a dialog
     */
    public static void pickWorld(@NonNull Context context, int titleRes, @NonNull OnWorldPicked callback) {
        File[] worlds = listWorlds();
        if (worlds.length == 0) {
            Toast.makeText(context, R.string.world_none_found, Toast.LENGTH_LONG).show();
            return;
        }
        String[] names = new String[worlds.length];
        for (int i = 0; i < worlds.length; i++) names[i] = worlds[i].getName();
        new MaterialAlertDialogBuilder(context)
                .setTitle(titleRes)
                .setItems(names, (dialog, which) -> callback.onWorldPicked(names[which]))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** A folder name that doesn't exist yet in the parent, "name (1)", "name (2)" and so on */
    @NonNull
    public static File uniqueDirectory(@NonNull File parent, @NonNull String name) {
        File candidate = new File(parent, name);
        int count = 1;
        while (candidate.exists()) {
            candidate = new File(parent, name + " (" + count + ")");
            count++;
        }
        return candidate;
    }

    /** Strips what can't be in a folder name, never returns an empty string */
    @NonNull
    public static String sanitizeName(@Nullable String name) {
        return RustManifestParser.sanitizeWorldName(name == null ? "" : name);
    }

    /**
     * Extracts a downloaded world zip into the saves folder. The world is the folder of the zip
     * that has a level.dat, a zip that has the level.dat at its top level is extracted as is and
     * named after the zip.
     * @return the folder of the new world
     * @throws IOException when the zip has no world in it or extracting failed
     */
    @NonNull
    public static File extractWorldZip(@NonNull File zipFile, @NonNull File savesDir,
                                       @NonNull String fallbackName) throws IOException {
        String raw = RustManifestParser.extractWorldZipJson(
                zipFile.getAbsolutePath(), savesDir.getAbsolutePath(), fallbackName);
        try {
            JSONObject obj = new JSONObject(raw);
            if (obj.has("error")) {
                throw new IOException(obj.getString("error"));
            }
            return new File(obj.getString("path"));
        } catch (IOException e) {
            throw e;
        } catch (Throwable t) {
            throw new IOException("Failed to extract world zip", t);
        }
    }

    /** Zips a world folder, with the folder itself as the top level entry, so it can be imported again */
    public static void zipWorld(@NonNull File worldDir, @NonNull File zipFile) throws IOException {
        String err = RustManifestParser.zipWorld(worldDir.getAbsolutePath(), zipFile.getAbsolutePath());
        if (err != null && !err.isEmpty()) {
            throw new IOException(err);
        }
    }

    /** Size of everything in a folder, in bytes */
    public static long folderSize(@NonNull File folder) {
        return RustManifestParser.folderSize(folder.getAbsolutePath());
    }

    /** Lower-case extension check that also accepts the ".disabled" suffix */
    public static boolean hasExtension(@NonNull String fileName, @NonNull String extension) {
        String lower = fileName.toLowerCase(Locale.ROOT);
        return lower.endsWith(extension) || lower.endsWith(extension + ".disabled");
    }
}
