package org.libre.launcher.modding;

import android.app.Activity;
import android.content.Context;
import android.os.Build;
import android.util.Log;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.gson.JsonObject;

import org.json.JSONArray;
import org.json.JSONObject;
import org.libre.launcher.RustManifestParser;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

import org.libre.launcher.JVersionList;
import org.libre.launcher.R;
import org.libre.launcher.Tools;
import org.libre.launcher.instances.Instance;
import org.libre.launcher.modding.forge.ForgelikeUtils;

public final class PrebootScanner {
    private static final String TAG = "PrebootScanner";

    static {
        try {
            System.loadLibrary("mojort");
        } catch (Throwable t) {
            Log.e(TAG, "Failed to load mojort library", t);
        }
    }

    private PrebootScanner() {}

    public static class ScanIssue {
        public String type = "";
        public String severity = "ERROR"; // "CONFLICT" | "ERROR"
        public String modId = "";
        public String title = "";
        public String message = "";
        public String affectedFile = "";
        public String fixAction = ""; // "DISABLE_FILE" | "SWITCH_RENDERER"
        public String fixTarget = "";
    }

    public static class ScanReport {
        public boolean hasIssues;
        public int scannedModCount;
        public final List<ScanIssue> issues = new ArrayList<>();
    }

    public static native String nativeScanMods(String modsDirPath, String renderer, String abi);

    private static class ModInfo {
        String modId = "";
        String name = "";
        String version = "";
        String fileName = "";
        final Map<String, String> depends = new HashMap<>();
        final Map<String, String> conflicts = new HashMap<>();
        final Set<String> provides = new HashSet<>();
        boolean hasFabric = false;
        boolean hasQuilt = false;
        boolean hasForge = false;
        boolean hasNeoForge = false;
        boolean hasX86Native = false;
        boolean hasArm64Native = false;
        boolean isCorrupt = false;
        String corruptReason = "";
    }

    public static boolean isPlatformDependency(String dep) {
        if (dep == null || dep.trim().isEmpty()) return true;
        String d = dep.trim().toLowerCase(Locale.ROOT);
        switch (d) {
            case "minecraft":
            case "java":
            case "fabricloader":
            case "fabric-loader":
            case "fabric":
            case "fabric-api-base":
            case "fabric-api":
            case "quilt_loader":
            case "quilt-loader":
            case "quilted_fabric_api":
            case "mixinextras":
            case "mixinsquared":
            case "fabric-language-kotlin":
            case "fabric-language-scala":
            case "forge":
            case "neoforge":
            case "neoforged":
            case "neoforge_loader":
            case "fml":
            case "minecraftforge":
            case "net.minecraftforge":
            case "net.neoforged":
            case "kotlinforforge":
            case "scalaforsmartforge":
            case "modmenu":
                return true;
            default:
                return d.startsWith("java-") || d.startsWith("minecraft-");
        }
    }

    private static String detectInstanceLoader(@NonNull Instance instance) {
        if (instance.loader != null && !instance.loader.trim().isEmpty()) {
            return instance.loader.trim().toLowerCase(Locale.ROOT);
        }
        String vid = instance.versionId != null ? instance.versionId.toLowerCase(Locale.ROOT) : "";
        if (vid.startsWith("fabric-loader-")) return "fabric";
        if (vid.startsWith("quilt-loader-")) return "quilt";
        if (vid.startsWith("neoforge-")) return "neoforge";
        if (vid.contains("-forge-")) return "forge";
        return "vanilla";
    }

    @Nullable
    private static String resolveInstanceMcVersion(@NonNull Instance instance, @NonNull String loader) {
        String vid = instance.versionId;
        if (vid == null || vid.isEmpty()
                || Instance.VERSION_LATEST_RELEASE.equals(vid)
                || Instance.VERSION_LATEST_SNAPSHOT.equals(vid)) {
            return null;
        }
        try {
            if (RustManifestParser.isAvailable()) {
                String jsonPath = Tools.DIR_HOME_VERSION + "/" + vid + "/" + vid + ".json";
                JsonObject summary = RustManifestParser.parseVersionSummary(jsonPath);
                String inh = RustManifestParser.getStringOrNull(summary, "inheritsFrom");
                if (inh != null && !inh.isEmpty()) return inh;
            }
        } catch (Throwable ignored) {}
        try {
            JVersionList.Version info = Tools.getVersionInfo(vid, true);
            if (info != null && info.inheritsFrom != null && !info.inheritsFrom.isEmpty()) {
                return info.inheritsFrom;
            }
        } catch (Throwable ignored) {}
        switch (loader) {
            case "fabric":
            case "quilt":
            case "legacy-fabric": {
                int idx = vid.indexOf("loader-");
                if (idx >= 0) {
                    String rest = vid.substring(idx + "loader-".length());
                    int dash = rest.indexOf('-');
                    if (dash > 0) return rest.substring(dash + 1);
                }
                break;
            }
            case "forge": {
                int idx = vid.indexOf("-forge-");
                if (idx > 0) return vid.substring(0, idx);
                break;
            }
            case "neoforge":
                try {
                    return ForgelikeUtils.getMcVersionForNeoVersion(vid.substring("neoforge-".length()));
                } catch (Throwable ignored) {}
                break;
            default:
                return vid;
        }
        return null;
    }

    public static ScanReport scanInstance(@Nullable Instance instance) {
        ScanReport report = new ScanReport();
        if (instance == null) return report;

        File gameDir = instance.getGameDirectory();
        if (gameDir == null) return report;

        File modsDir = new File(gameDir, "mods");
        if (!modsDir.exists() || !modsDir.isDirectory()) return report;

        String renderer = instance.getLaunchRenderer();
        if (renderer == null) renderer = "libre_mobile";
        String abi = (Build.SUPPORTED_ABIS != null && Build.SUPPORTED_ABIS.length > 0)
                ? Build.SUPPORTED_ABIS[0] : "arm64-v8a";
        String instanceLoader = detectInstanceLoader(instance);
        String mcVersion = resolveInstanceMcVersion(instance, instanceLoader);

        if (RustManifestParser.isAvailable()) {
            try {
                JsonObject rustRes = RustManifestParser.scanMods(modsDir.getAbsolutePath());
                if (rustRes != null && rustRes.has("modsCount")) {
                    report.scannedModCount = rustRes.get("modsCount").getAsInt();
                    if (rustRes.has("corruptJars")) {
                        for (com.google.gson.JsonElement el : rustRes.getAsJsonArray("corruptJars")) {
                            String fname = el.getAsString();
                            ScanIssue issue = new ScanIssue();
                            issue.type = "CORRUPT_JAR";
                            issue.severity = "ERROR";
                            issue.modId = fname;
                            issue.title = "Corrupt JAR: " + fname;
                            issue.message = "Archive could not be read. Disable or re-download it.";
                            issue.affectedFile = fname;
                            issue.fixAction = "DISABLE_FILE";
                            issue.fixTarget = fname;
                            report.issues.add(issue);
                        }
                    }
                    if (rustRes.has("x86Natives")) {
                        for (com.google.gson.JsonElement el : rustRes.getAsJsonArray("x86Natives")) {
                            String fname = el.getAsString();
                            ScanIssue issue = new ScanIssue();
                            issue.type = "ARCH_MISMATCH";
                            issue.severity = "CONFLICT";
                            issue.modId = fname;
                            issue.title = "x86/x86_64 native library: " + fname;
                            issue.message = "This mod bundles x86/x86_64 native binaries which will not run on ARM (" + abi + ").";
                            issue.affectedFile = fname;
                            issue.fixAction = "DISABLE_FILE";
                            issue.fixTarget = fname;
                            report.issues.add(issue);
                        }
                    }
                    if (rustRes.has("duplicates")) {
                        for (com.google.gson.JsonElement el : rustRes.getAsJsonArray("duplicates")) {
                            JsonObject dup = el.getAsJsonObject();
                            String id = dup.get("id").getAsString();
                            ScanIssue issue = new ScanIssue();
                            issue.type = "DUPLICATE_MOD";
                            issue.severity = "ERROR";
                            issue.modId = id;
                            issue.title = "Duplicate mod ID: " + id;
                            issue.message = "Multiple JARs provide '" + id + "': " + dup.get("files").toString();
                            report.issues.add(issue);
                        }
                    }
                    if (rustRes.has("missingDeps")) {
                        for (com.google.gson.JsonElement el : rustRes.getAsJsonArray("missingDeps")) {
                            JsonObject dep = el.getAsJsonObject();
                            String fname = dep.get("file").getAsString();
                            String missing = dep.get("missing").getAsString();
                            ScanIssue issue = new ScanIssue();
                            issue.type = "MISSING_DEP";
                            issue.severity = "ERROR";
                            issue.modId = missing;
                            issue.title = "Missing dependency: " + missing;
                            issue.message = fname + " requires '" + missing + "'.";
                            issue.affectedFile = fname;
                            report.issues.add(issue);
                        }
                    }
                    report.hasIssues = !report.issues.isEmpty();
                    return report;
                }
            } catch (Throwable t) {
                Log.w(TAG, "Rust mod scan failed", t);
            }
        }
        return report;
    }

    public static boolean applyFixes(@NonNull Context context, @NonNull Instance instance, @NonNull ScanReport report) {
        boolean modified = false;
        File gameDir = instance.getGameDirectory();
        File modsDir = gameDir != null ? new File(gameDir, "mods") : null;

        for (ScanIssue issue : report.issues) {
            if ("DISABLE_FILE".equalsIgnoreCase(issue.fixAction)) {
                if (modsDir != null && issue.fixTarget != null && !issue.fixTarget.isEmpty()) {
                    File targetFile = new File(modsDir, issue.fixTarget);
                    if (targetFile.exists() && targetFile.isFile()) {
                        File disabledFile = new File(modsDir, issue.fixTarget + ".disabled");
                        if (targetFile.renameTo(disabledFile)) modified = true;
                    }
                }
            } else if ("SWITCH_RENDERER".equalsIgnoreCase(issue.fixAction)) {
                if (issue.fixTarget != null && !issue.fixTarget.isEmpty()) {
                    instance.renderer = issue.fixTarget;
                    instance.maybeWrite();
                    modified = true;
                }
            }
        }
        return modified;
    }

    public static void showWarningDialog(@NonNull Activity activity,
                                         @NonNull Instance instance,
                                         @NonNull ScanReport report,
                                         @NonNull Runnable onLaunch) {
        StringBuilder msg = new StringBuilder();
        msg.append(activity.getString(R.string.preboot_warning_intro))
                .append(" (").append(report.issues.size()).append(")\n\n");

        for (int i = 0; i < report.issues.size(); i++) {
            ScanIssue issue = report.issues.get(i);
            String tag = "CONFLICT".equals(issue.severity) ? "[CONFLICT]" : "[ERROR]";
            msg.append("• ").append(tag).append(" ").append(issue.title).append("\n");
            msg.append("  ").append(issue.message).append("\n");
            if (i + 1 < report.issues.size()) msg.append("\n");
        }

        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.preboot_warning_title)
                .setMessage(msg.toString())
                .setPositiveButton(R.string.preboot_fix_and_launch, (dialog, which) -> {
                    boolean fixed = applyFixes(activity, instance, report);
                    if (fixed) {
                        Toast.makeText(activity, R.string.preboot_fixes_applied, Toast.LENGTH_SHORT).show();
                    }
                    onLaunch.run();
                })
                .setNeutralButton(R.string.preboot_launch_anyway, (dialog, which) -> onLaunch.run())
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }
}
