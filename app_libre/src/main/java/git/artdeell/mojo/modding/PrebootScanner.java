package git.artdeell.mojo.modding;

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

import git.artdeell.mojo.JVersionList;
import git.artdeell.mojo.R;
import git.artdeell.mojo.Tools;
import git.artdeell.mojo.instances.Instance;
import git.artdeell.mojo.modding.forge.ForgelikeUtils;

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
                Log.w(TAG, "Rust mod scan failed, falling back to Java scanner", t);
            }
        }

        File[] files = modsDir.listFiles((dir, name) -> name.toLowerCase(Locale.ROOT).endsWith(".jar"));
        if (files == null || files.length == 0) return report;

        List<ModInfo> scannedMods = new ArrayList<>();
        Set<String> nestedModIds = new HashSet<>();

        for (File file : files) {
            ModInfo mod = scanJarFile(file, nestedModIds, instanceLoader);
            if (mod == null) continue;
            if (mod.isCorrupt) {
                ScanIssue issue = new ScanIssue();
                issue.type = "CORRUPT_JAR";
                issue.severity = "ERROR";
                issue.modId = file.getName();
                issue.title = "Corrupt JAR: " + file.getName();
                issue.message = "Archive could not be read (" + mod.corruptReason + "). Disable or re-download it.";
                issue.affectedFile = file.getName();
                issue.fixAction = "DISABLE_FILE";
                issue.fixTarget = file.getName();
                report.issues.add(issue);
            } else {
                scannedMods.add(mod);
            }
        }

        report.scannedModCount = scannedMods.size();

        // Build installed mod map
        Map<String, ModInfo> byId = new HashMap<>();
        Set<String> installedIds = new HashSet<>();
        for (ModInfo mod : scannedMods) {
            if (mod.modId != null && !mod.modId.isEmpty()) {
                String lower = mod.modId.toLowerCase(Locale.ROOT);
                installedIds.add(lower);
                if (!byId.containsKey(lower)) byId.put(lower, mod);
            }
            for (String prov : mod.provides) {
                if (prov != null && !prov.isEmpty()) {
                    String pl = prov.toLowerCase(Locale.ROOT);
                    installedIds.add(pl);
                    if (!byId.containsKey(pl)) byId.put(pl, mod);
                }
            }
        }
        installedIds.addAll(nestedModIds);

        // 1. Duplicate Mod IDs
        Map<String, ModInfo> seenModIds = new HashMap<>();
        for (ModInfo mod : scannedMods) {
            if (mod.modId == null || mod.modId.isEmpty()) continue;
            String lowerId = mod.modId.toLowerCase(Locale.ROOT);
            if (seenModIds.containsKey(lowerId)) {
                ModInfo firstMod = seenModIds.get(lowerId);
                ScanIssue issue = new ScanIssue();
                issue.type = "DUPLICATE_MOD";
                issue.severity = "CONFLICT";
                issue.modId = mod.modId;
                issue.title = "Duplicate Mod: " + mod.name;
                issue.message = "Multiple JARs provide mod ID '" + mod.modId + "' ("
                        + (firstMod != null ? firstMod.fileName : "existing") + " and " + mod.fileName + ").";
                issue.affectedFile = mod.fileName;
                issue.fixAction = "DISABLE_FILE";
                issue.fixTarget = mod.fileName;
                report.issues.add(issue);
            } else {
                seenModIds.put(lowerId, mod);
            }
        }

        // 2. Wrong Mod Loader Detection
        if (!"vanilla".equals(instanceLoader)) {
            for (ModInfo mod : scannedMods) {
                boolean mismatch = false;
                String expected = instanceLoader;
                if ("fabric".equals(instanceLoader) && !mod.hasFabric && (mod.hasForge || mod.hasNeoForge)) {
                    mismatch = true;
                } else if ("quilt".equals(instanceLoader) && !mod.hasQuilt && !mod.hasFabric && (mod.hasForge || mod.hasNeoForge)) {
                    mismatch = true;
                } else if ("forge".equals(instanceLoader) && !mod.hasForge && (mod.hasFabric || mod.hasQuilt || mod.hasNeoForge)) {
                    mismatch = true;
                } else if ("neoforge".equals(instanceLoader) && !mod.hasNeoForge && (mod.hasFabric || mod.hasQuilt || mod.hasForge)) {
                    mismatch = true;
                }
                if (mismatch) {
                    ScanIssue issue = new ScanIssue();
                    issue.type = "LOADER_MISMATCH";
                    issue.severity = "ERROR";
                    issue.modId = mod.modId;
                    issue.title = "Wrong Loader: " + mod.name;
                    issue.message = "'" + mod.fileName + "' is not built for " + expected + " and will fail or be ignored.";
                    issue.affectedFile = mod.fileName;
                    issue.fixAction = "DISABLE_FILE";
                    issue.fixTarget = mod.fileName;
                    report.issues.add(issue);
                }
            }
        }

        // 3. Explicit breaks / conflicts / type="incompatible"
        Set<String> reportedConflicts = new HashSet<>();
        for (ModInfo mod : scannedMods) {
            for (Map.Entry<String, String> entry : mod.conflicts.entrySet()) {
                String targetId = entry.getKey().toLowerCase(Locale.ROOT);
                if (isPlatformDependency(targetId)) continue;
                ModInfo other = byId.get(targetId);
                if (other == null || other == mod) continue;
                String range = entry.getValue();
                if (range != null && !range.isEmpty() && !"*".equals(range)) {
                    if (!matchesVersionConstraint(other.version, range, false)) continue;
                }
                String pairKey = mod.modId.toLowerCase(Locale.ROOT) + "|" + targetId;
                String revKey = targetId + "|" + mod.modId.toLowerCase(Locale.ROOT);
                if (!reportedConflicts.add(pairKey) || reportedConflicts.contains(revKey)) continue;
                ScanIssue issue = new ScanIssue();
                issue.type = "MOD_CONFLICT";
                issue.severity = "CONFLICT";
                issue.modId = mod.modId;
                issue.title = "Mod Conflict: " + mod.name + " × " + other.name;
                issue.message = "'" + mod.name + "' declares incompatibility with '" + other.name
                        + (range != null && !range.isEmpty() && !"*".equals(range) ? " (" + range + ")" : "") + "'.";
                issue.affectedFile = mod.fileName;
                issue.fixAction = "DISABLE_FILE";
                issue.fixTarget = mod.fileName;
                report.issues.add(issue);
            }
        }

        // 4. Minecraft Version Mismatch
        if (mcVersion != null && !mcVersion.isEmpty()) {
            for (ModInfo mod : scannedMods) {
                String mcConstraint = null;
                for (Map.Entry<String, String> e : mod.depends.entrySet()) {
                    if ("minecraft".equalsIgnoreCase(e.getKey())) {
                        mcConstraint = e.getValue();
                        break;
                    }
                }
                if (mcConstraint != null && !mcConstraint.isEmpty() && !"*".equals(mcConstraint)) {
                    if (!matchesVersionConstraint(mcVersion, mcConstraint, true)) {
                        ScanIssue issue = new ScanIssue();
                        issue.type = "MC_VERSION_MISMATCH";
                        issue.severity = "ERROR";
                        issue.modId = mod.modId;
                        issue.title = "MC Version Mismatch: " + mod.name;
                        issue.message = "'" + mod.name + "' expects Minecraft " + mcConstraint
                                + ", but this instance uses " + mcVersion + ".";
                        issue.affectedFile = mod.fileName;
                        issue.fixAction = "DISABLE_FILE";
                        issue.fixTarget = mod.fileName;
                        report.issues.add(issue);
                    }
                }
            }
        }

        // 5. Missing Dependencies
        for (ModInfo mod : scannedMods) {
            for (Map.Entry<String, String> entry : mod.depends.entrySet()) {
                String depId = entry.getKey();
                if (isPlatformDependency(depId)) continue;
                if (!installedIds.contains(depId.toLowerCase(Locale.ROOT))) {
                    ScanIssue issue = new ScanIssue();
                    issue.type = "MISSING_DEPENDENCY";
                    issue.severity = "ERROR";
                    issue.modId = mod.modId;
                    issue.title = "Missing Dependency: " + depId;
                    String ver = entry.getValue();
                    if (ver != null && !ver.isEmpty() && !"*".equals(ver)) {
                        issue.message = "Mod '" + mod.name + "' requires '" + depId + "' (" + ver + "), which is missing.";
                    } else {
                        issue.message = "Mod '" + mod.name + "' requires '" + depId + "', which is missing.";
                    }
                    issue.affectedFile = mod.fileName;
                    issue.fixAction = "DISABLE_FILE";
                    issue.fixTarget = mod.fileName;
                    report.issues.add(issue);
                }
            }
        }

        // 6. Incompatible x86 Native Libraries on ARM
        boolean isArm = abi.toLowerCase(Locale.ROOT).contains("arm") || abi.toLowerCase(Locale.ROOT).contains("aarch");
        if (isArm) {
            for (ModInfo mod : scannedMods) {
                if (mod.hasX86Native && !mod.hasArm64Native) {
                    ScanIssue issue = new ScanIssue();
                    issue.type = "INCOMPATIBLE_NATIVE";
                    issue.severity = "ERROR";
                    issue.modId = mod.modId;
                    issue.title = "Incompatible x86 Native Lib: " + mod.name;
                    issue.message = "'" + mod.fileName + "' bundles PC/x86 native libraries with no Android ARM64 support.";
                    issue.affectedFile = mod.fileName;
                    issue.fixAction = "DISABLE_FILE";
                    issue.fixTarget = mod.fileName;
                    report.issues.add(issue);
                }
            }
        }

        // 7. Known Hard-Conflict Pairs & Incompatible Renderers
        checkHardPair(report, reportedConflicts, byId, "sodium", "embeddium", "Sodium + Embeddium conflict directly.");
        checkHardPair(report, reportedConflicts, byId, "sodium", "rubidium", "Sodium + Rubidium conflict directly.");
        checkHardPair(report, reportedConflicts, byId, "sodium", "xenon", "Sodium + Xenon conflict directly.");
        checkHardPair(report, reportedConflicts, byId, "iris", "oculus", "Iris + Oculus are incompatible shader loaders.");
        checkHardPair(report, reportedConflicts, byId, "iris", "optifine", "Iris + OptiFine conflict directly.");
        checkHardPair(report, reportedConflicts, byId, "iris", "vulkanmod", "Iris is incompatible with VulkanMod.");
        checkHardPair(report, reportedConflicts, byId, "vulkanmod", "sodium", "VulkanMod replaces Sodium's renderer and conflicts with it.");
        checkHardPair(report, reportedConflicts, byId, "vulkanmod", "embeddium", "VulkanMod conflicts with Embeddium.");
        checkHardPair(report, reportedConflicts, byId, "vulkanmod", "indium", "VulkanMod conflicts with Indium.");
        checkHardPair(report, reportedConflicts, byId, "vulkanmod", "immediatelyfast", "VulkanMod conflicts with ImmediatelyFast.");
        checkHardPair(report, reportedConflicts, byId, "phosphor", "starlight", "Phosphor and Starlight both replace the lighting engine.");
        checkHardPair(report, reportedConflicts, byId, "lithium", "canary", "Lithium and Canary conflict directly.");
        checkHardPair(report, reportedConflicts, byId, "lithium", "radium", "Lithium and Radium conflict directly.");

        boolean hasSodiumFamily = byId.containsKey("sodium") || byId.containsKey("embeddium")
                || byId.containsKey("iris") || byId.containsKey("oculus")
                || byId.containsKey("xenon") || byId.containsKey("rubidium");
        boolean hasVulkanMod = byId.containsKey("vulkanmod");
        boolean hasCanvas = byId.containsKey("canvas");
        boolean hasOptifine = byId.containsKey("optifine") || byId.containsKey("optifabric");

        if (hasSodiumFamily && "opengles2".equalsIgnoreCase(renderer)) {
            ModInfo s = firstPresent(byId, "sodium", "embeddium", "iris", "oculus", "xenon", "rubidium");
            ScanIssue issue = new ScanIssue();
            issue.type = "INCOMPATIBLE_RENDERER";
            issue.severity = "CONFLICT";
            issue.modId = "sodium";
            issue.title = "Sodium / Iris Incompatible with GL4ES";
            issue.message = "Sodium requires modern Core OpenGL and cannot run with GL4ES. Switch to LibreMobile or MobileGlues.";
            issue.affectedFile = s != null ? s.fileName : "";
            issue.fixAction = "SWITCH_RENDERER";
            issue.fixTarget = org.libre.launcher.GpuRendererPicker.pickBestDefault();
            report.issues.add(issue);
        }

        if (hasVulkanMod && ("opengles2".equalsIgnoreCase(renderer) || "opengles3_ltw".equalsIgnoreCase(renderer) || "opengles_mobileglues".equalsIgnoreCase(renderer))) {
            ModInfo v = byId.get("vulkanmod");
            ScanIssue issue = new ScanIssue();
            issue.type = "INCOMPATIBLE_RENDERER";
            issue.severity = "CONFLICT";
            issue.modId = "vulkanmod";
            issue.title = "VulkanMod Incompatible with OpenGL";
            issue.message = "VulkanMod requires a Vulkan/Turnip driver and cannot run on OpenGL ES wrappers.";
            issue.affectedFile = v != null ? v.fileName : "";
            issue.fixAction = "DISABLE_FILE";
            issue.fixTarget = v != null ? v.fileName : "";
            report.issues.add(issue);
        }

        if (hasCanvas && ("opengles2".equalsIgnoreCase(renderer) || "opengles3_ltw".equalsIgnoreCase(renderer))) {
            ModInfo c = byId.get("canvas");
            ScanIssue issue = new ScanIssue();
            issue.type = "INCOMPATIBLE_RENDERER";
            issue.severity = "CONFLICT";
            issue.modId = "canvas";
            issue.title = "Canvas Incompatible with Mobile GL";
            issue.message = "Canvas Renderer requires desktop OpenGL (Zink) and crashes under GL4ES or LTW.";
            issue.affectedFile = c != null ? c.fileName : "";
            issue.fixAction = "SWITCH_RENDERER";
            issue.fixTarget = git.artdeell.mojo.prefs.LauncherPreferences.isStrippedMode() ? "libre_mobile" : "vulkan_zink";
            report.issues.add(issue);
        }

        if (hasOptifine && hasSodiumFamily) {
            ModInfo o = firstPresent(byId, "optifine", "optifabric");
            ScanIssue issue = new ScanIssue();
            issue.type = "MOD_CONFLICT";
            issue.severity = "CONFLICT";
            issue.modId = "optifine";
            issue.title = "Conflicting Shaders: OptiFine + Sodium";
            issue.message = "OptiFine and Sodium conflict directly. Disable one of them to prevent crash loops.";
            issue.affectedFile = o != null ? o.fileName : "";
            issue.fixAction = "DISABLE_FILE";
            issue.fixTarget = o != null ? o.fileName : "";
            report.issues.add(issue);
        }

        report.hasIssues = !report.issues.isEmpty();
        return report;
    }

    private static ModInfo firstPresent(Map<String, ModInfo> byId, String... ids) {
        for (String id : ids) {
            ModInfo m = byId.get(id);
            if (m != null) return m;
        }
        return null;
    }

    private static void checkHardPair(ScanReport report, Set<String> reportedConflicts, Map<String, ModInfo> byId, String aId, String bId, String msg) {
        ModInfo a = byId.get(aId);
        ModInfo b = byId.get(bId);
        if (a == null || b == null) return;
        String pairKey = aId + "|" + bId;
        String revKey = bId + "|" + aId;
        if (reportedConflicts.contains(pairKey) || reportedConflicts.contains(revKey)) return;
        reportedConflicts.add(pairKey);
        ScanIssue issue = new ScanIssue();
        issue.type = "MOD_CONFLICT";
        issue.severity = "CONFLICT";
        issue.modId = b.modId;
        issue.title = "Mod Conflict: " + a.name + " × " + b.name;
        issue.message = msg;
        issue.affectedFile = b.fileName;
        issue.fixAction = "DISABLE_FILE";
        issue.fixTarget = b.fileName;
        report.issues.add(issue);
    }

    // -------------------------------------------------------------------------
    // Conservative SemVer / Fabric / Maven version constraint matcher
    // -------------------------------------------------------------------------
    static boolean matchesVersionConstraint(@Nullable String actual, @Nullable String constraint, boolean defaultOnUnparseable) {
        if (actual == null || actual.isEmpty() || constraint == null || constraint.isEmpty()) return defaultOnUnparseable;
        String c = constraint.trim();
        if ("*".equals(c)) return true;

        int[] av = parseNumericVersion(actual);
        if (av == null) return defaultOnUnparseable;

        // Fabric JSON array OR semantics (serialized as ["a","b"])
        if (c.startsWith("[") && c.endsWith("]") && c.contains("\"")) {
            try {
                JSONArray arr = new JSONArray(c);
                boolean anyParsed = false;
                for (int i = 0; i < arr.length(); i++) {
                    String opt = arr.optString(i, "").trim();
                    if (!opt.isEmpty()) {
                        anyParsed = true;
                        if (matchesVersionConstraint(actual, opt, defaultOnUnparseable)) return true;
                    }
                }
                return !anyParsed && defaultOnUnparseable;
            } catch (Throwable ignored) {
                return defaultOnUnparseable;
            }
        }

        // Maven range semantics: [1.21,1.22), [1.21.4], or (1.20,1.21]
        if ((c.startsWith("[") || c.startsWith("(")) && (c.endsWith("]") || c.endsWith(")"))) {
            boolean incLo = c.startsWith("[");
            boolean incHi = c.endsWith("]");
            String inner = c.substring(1, c.length() - 1);
            if (!inner.contains(",")) {
                if (incLo && incHi) return matchesWildcardOrExact(av, inner.trim(), defaultOnUnparseable);
                return defaultOnUnparseable;
            }
            String[] parts = inner.split(",", -1);
            if (parts.length != 2) return defaultOnUnparseable;
            String lo = parts[0].trim();
            String hi = parts[1].trim();
            if (!lo.isEmpty()) {
                int[] lv = parseNumericVersion(lo);
                if (lv == null) return defaultOnUnparseable;
                int cmp = compareVer(av, lv);
                if (incLo ? cmp < 0 : cmp <= 0) return false;
            }
            if (!hi.isEmpty()) {
                int[] hv = parseNumericVersion(hi);
                if (hv == null) return defaultOnUnparseable;
                int cmp = compareVer(av, hv);
                if (incHi ? cmp > 0 : cmp >= 0) return false;
            }
            return true;
        }

        // Space-separated AND clauses (Fabric/Quilt style)
        String[] clauses = c.split("\\s+");
        for (String rawClause : clauses) {
            String clause = rawClause.trim();
            if (clause.isEmpty() || "*".equals(clause)) continue;
            if (!matchesSingleClause(av, clause, defaultOnUnparseable)) return false;
        }
        return true;
    }

    private static boolean matchesSingleClause(int[] av, String clause, boolean defaultOnUnparseable) {
        if (clause.startsWith(">=")) {
            int[] tv = parseNumericVersion(clause.substring(2));
            return tv == null ? defaultOnUnparseable : compareVer(av, tv) >= 0;
        }
        if (clause.startsWith("<=")) {
            int[] tv = parseNumericVersion(clause.substring(2));
            return tv == null ? defaultOnUnparseable : compareVer(av, tv) <= 0;
        }
        if (clause.startsWith(">")) {
            int[] tv = parseNumericVersion(clause.substring(1));
            return tv == null ? defaultOnUnparseable : compareVer(av, tv) > 0;
        }
        if (clause.startsWith("<")) {
            int[] tv = parseNumericVersion(clause.substring(1));
            return tv == null ? defaultOnUnparseable : compareVer(av, tv) < 0;
        }
        if (clause.startsWith("=")) {
            return matchesWildcardOrExact(av, clause.substring(1), defaultOnUnparseable);
        }
        if (clause.startsWith("~")) {
            int[] tv = parseNumericVersion(clause.substring(1));
            if (tv == null) return defaultOnUnparseable;
            return compareVer(av, tv) >= 0 && av[0] == tv[0] && av[1] == tv[1];
        }
        if (clause.startsWith("^")) {
            int[] tv = parseNumericVersion(clause.substring(1));
            if (tv == null) return defaultOnUnparseable;
            if (tv[0] == 0) {
                return compareVer(av, tv) >= 0 && av[0] == 0 && av[1] == tv[1];
            }
            return compareVer(av, tv) >= 0 && av[0] == tv[0];
        }
        return matchesWildcardOrExact(av, clause, defaultOnUnparseable);
    }

    private static boolean matchesWildcardOrExact(int[] av, String raw, boolean defaultOnUnparseable) {
        String s = raw.trim();
        if (s.endsWith(".x") || s.endsWith(".*")) {
            String prefix = s.substring(0, s.length() - 2);
            String[] p = prefix.split("\\.");
            try {
                if (p.length == 1) {
                    return av[0] == Integer.parseInt(p[0]);
                }
                if (p.length == 2) {
                    return av[0] == Integer.parseInt(p[0]) && av[1] == Integer.parseInt(p[1]);
                }
                if (p.length >= 3) {
                    return av[0] == Integer.parseInt(p[0])
                            && av[1] == Integer.parseInt(p[1])
                            && av[2] == Integer.parseInt(p[2]);
                }
            } catch (NumberFormatException ignored) {
                return defaultOnUnparseable;
            }
        }
        int[] tv = parseNumericVersion(s);
        return tv == null ? defaultOnUnparseable : compareVer(av, tv) == 0;
    }

    @Nullable
    private static int[] parseNumericVersion(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        int plus = s.indexOf('+');
        if (plus >= 0) s = s.substring(0, plus);
        int preRank = 1; // 1 = release, 0 = pre-release (pre < release)
        int dash = s.indexOf('-');
        if (dash >= 0) {
            preRank = 0;
            s = s.substring(0, dash);
        }
        if (s.isEmpty() || !Character.isDigit(s.charAt(0))) return null;
        String[] parts = s.split("\\.");
        if (parts.length == 0 || parts.length > 4) return null;
        int[] out = new int[]{0, 0, 0, 0, preRank};
        for (int i = 0; i < parts.length; i++) {
            try {
                out[i] = Integer.parseInt(parts[i]);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return out;
    }

    private static int compareVer(int[] a, int[] b) {
        for (int i = 0; i < 5; i++) {
            if (a[i] != b[i]) return Integer.compare(a[i], b[i]);
        }
        return 0;
    }

    // -------------------------------------------------------------------------
    // JAR / Manifest Scanning
    // -------------------------------------------------------------------------
    @Nullable
    private static ModInfo scanJarFile(File jarFile, Set<String> nestedModIds, String instanceLoader) {
        ModInfo mod = new ModInfo();
        mod.fileName = jarFile.getName();

        boolean foundManifest = false;
        String fabricJson = null;
        String quiltJson = null;
        String forgeToml = null;
        String neoToml = null;

        try (ZipFile zip = new ZipFile(jarFile)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();

                if ("fabric.mod.json".equals(name)) {
                    fabricJson = readEntryUtf8(zip, entry);
                    mod.hasFabric = true;
                    foundManifest = true;
                } else if ("quilt.mod.json".equals(name)) {
                    quiltJson = readEntryUtf8(zip, entry);
                    mod.hasQuilt = true;
                    foundManifest = true;
                } else if ("META-INF/neoforge.mods.toml".equalsIgnoreCase(name) || "neoforge.mods.toml".equalsIgnoreCase(name)) {
                    neoToml = readEntryUtf8(zip, entry);
                    mod.hasNeoForge = true;
                    foundManifest = true;
                } else if ("META-INF/mods.toml".equalsIgnoreCase(name) || "mods.toml".equalsIgnoreCase(name)) {
                    forgeToml = readEntryUtf8(zip, entry);
                    mod.hasForge = true;
                    foundManifest = true;
                }

                if (name.endsWith(".so") || name.endsWith(".dll") || name.endsWith(".dylib")) {
                    String lower = name.toLowerCase(Locale.ROOT);
                    if (lower.contains("x86_64") || lower.contains("x86") || lower.contains("amd64") || lower.contains("i386") || lower.contains("linux-x86")) {
                        mod.hasX86Native = true;
                    }
                    if (lower.contains("aarch64") || lower.contains("arm64") || lower.contains("arm64-v8a")) {
                        mod.hasArm64Native = true;
                    }
                }

                if ((name.startsWith("META-INF/jars/") || name.startsWith("META-INF/jarJar/") || name.startsWith("META-INF/jarjar/"))
                        && name.endsWith(".jar") && !entry.isDirectory()) {
                    scanNestedJar(zip, entry, nestedModIds);
                }
            }

            if (!foundManifest) return null;

            // Parse only the manifest matching the instance's mod loader so multi-loader JARs
            // never pull foreign dependencies/conflicts (e.g., Forge deps on a Fabric instance).
            if ("quilt".equals(instanceLoader) && quiltJson != null) {
                parseQuiltManifest(quiltJson, mod, nestedModIds);
            } else if (("fabric".equals(instanceLoader) || "quilt".equals(instanceLoader)) && fabricJson != null) {
                parseFabricManifest(fabricJson, mod, nestedModIds);
            } else if ("neoforge".equals(instanceLoader) && neoToml != null) {
                parseTomlManifest(neoToml, mod, true);
            } else if ("forge".equals(instanceLoader) && forgeToml != null) {
                parseTomlManifest(forgeToml, mod, false);
            } else if (fabricJson != null) {
                parseFabricManifest(fabricJson, mod, nestedModIds);
            } else if (quiltJson != null) {
                parseQuiltManifest(quiltJson, mod, nestedModIds);
            } else if (neoToml != null) {
                parseTomlManifest(neoToml, mod, true);
            } else if (forgeToml != null) {
                parseTomlManifest(forgeToml, mod, false);
            }

            if (mod.modId.isEmpty()) mod.modId = jarFile.getName();
            if (mod.name.isEmpty()) mod.name = mod.modId;
            if (mod.version.isEmpty()) mod.version = "1.0.0";
            return mod;
        } catch (IOException ioe) {
            mod.isCorrupt = true;
            mod.corruptReason = ioe.getMessage() != null ? ioe.getMessage() : "invalid ZIP";
            return mod;
        } catch (Throwable t) {
            Log.w(TAG, "Failed to scan jar: " + jarFile.getName(), t);
            return null;
        }
    }

    private static void readConstraintMap(JSONObject obj, Map<String, String> out) {
        if (obj == null) return;
        Iterator<String> keys = obj.keys();
        while (keys.hasNext()) {
            String k = keys.next().trim();
            if (k.isEmpty()) continue;
            Object v = obj.opt(k);
            String verStr = "*";
            if (v instanceof String) verStr = (String) v;
            else if (v != null) verStr = v.toString();
            out.put(k, verStr);
        }
    }

    private static void parseFabricManifest(String jsonStr, ModInfo mod, Set<String> nestedModIds) {
        try {
            JSONObject obj = new JSONObject(stripJsonComments(jsonStr));
            if (mod.modId.isEmpty()) mod.modId = obj.optString("id", "").trim();
            if (mod.name.isEmpty()) mod.name = obj.optString("name", mod.modId).trim();
            if (mod.version.isEmpty()) mod.version = obj.optString("version", "1.0.0").trim();

            Object providesObj = obj.opt("provides");
            if (providesObj instanceof JSONArray) {
                JSONArray arr = (JSONArray) providesObj;
                for (int i = 0; i < arr.length(); i++) {
                    String prov = arr.optString(i, "").trim();
                    if (!prov.isEmpty()) {
                        mod.provides.add(prov);
                        nestedModIds.add(prov.toLowerCase(Locale.ROOT));
                    }
                }
            }
            readConstraintMap(obj.optJSONObject("depends"), mod.depends);
            readConstraintMap(obj.optJSONObject("breaks"), mod.conflicts);
            readConstraintMap(obj.optJSONObject("conflicts"), mod.conflicts);
        } catch (Throwable t) {
            Log.w(TAG, "Error parsing fabric.mod.json", t);
        }
    }

    private static void parseQuiltManifest(String jsonStr, ModInfo mod, Set<String> nestedModIds) {
        try {
            JSONObject obj = new JSONObject(stripJsonComments(jsonStr));
            JSONObject quiltLoader = obj.optJSONObject("quilt_loader");
            if (quiltLoader == null) return;
            if (mod.modId.isEmpty()) mod.modId = quiltLoader.optString("id", "").trim();
            if (mod.version.isEmpty()) mod.version = quiltLoader.optString("version", "").trim();
            JSONObject metadata = quiltLoader.optJSONObject("metadata");
            if (metadata != null) {
                if (mod.name.isEmpty()) mod.name = metadata.optString("name", mod.modId).trim();
                if (mod.version.isEmpty()) mod.version = metadata.optString("version", "1.0.0").trim();
            }
            if (mod.version.isEmpty()) mod.version = "1.0.0";
            Object providesObj = quiltLoader.opt("provides");
            if (providesObj instanceof JSONArray) {
                JSONArray arr = (JSONArray) providesObj;
                for (int i = 0; i < arr.length(); i++) {
                    Object entry = arr.opt(i);
                    String prov = "";
                    if (entry instanceof String) {
                        prov = ((String) entry).trim();
                    } else if (entry instanceof JSONObject) {
                        prov = ((JSONObject) entry).optString("id", "").trim();
                    }
                    if (!prov.isEmpty()) {
                        mod.provides.add(prov);
                        nestedModIds.add(prov.toLowerCase(Locale.ROOT));
                    }
                }
            }
            parseQuiltDepArray(quiltLoader.optJSONArray("depends"), mod.depends);
            parseQuiltDepArray(quiltLoader.optJSONArray("breaks"), mod.conflicts);
        } catch (Throwable t) {
            Log.w(TAG, "Error parsing quilt.mod.json", t);
        }
    }

    private static void parseQuiltDepArray(@Nullable JSONArray arr, Map<String, String> target) {
        if (arr == null) return;
        for (int i = 0; i < arr.length(); i++) {
            Object item = arr.opt(i);
            if (item instanceof String) {
                String id = ((String) item).trim();
                if (!id.isEmpty()) target.put(id, "*");
            } else if (item instanceof JSONObject) {
                JSONObject dObj = (JSONObject) item;
                if (dObj.optBoolean("optional", false)) continue;
                String id = dObj.optString("id", "").trim();
                if (!id.isEmpty()) {
                    target.put(id, dObj.optString("versions", "*"));
                }
            }
        }
    }

    private static void parseTomlManifest(String toml, ModInfo mod, boolean isNeoForge) {
        if (toml == null) return;
        String[] lines = toml.split("\\r?\\n");
        boolean inMods = false;
        boolean inDeps = false;
        String depModId = null;
        String depRange = "*";
        boolean depMandatory = true;
        boolean depIncompatible = false;

        for (String rawLine : lines) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            if (line.startsWith("[")) {
                flushTomlDep(mod, depModId, depRange, depMandatory, depIncompatible);
                depModId = null;
                depRange = "*";
                depMandatory = true;
                depIncompatible = false;
                if (line.startsWith("[[mods]]") || line.startsWith("[mods]")) {
                    inMods = true;
                    inDeps = false;
                } else if (line.startsWith("[[dependencies") || line.startsWith("[dependencies")) {
                    inDeps = true;
                    inMods = false;
                } else {
                    inMods = false;
                    inDeps = false;
                }
                continue;
            }
            int eq = line.indexOf('=');
            if (eq < 0) continue;
            String key = line.substring(0, eq).trim();
            String val = stripTomlInlineComment(line.substring(eq + 1)).trim();
            if ((val.startsWith("\"") && val.endsWith("\"")) || (val.startsWith("'") && val.endsWith("'"))) {
                if (val.length() >= 2) val = val.substring(1, val.length() - 1);
            }
            if (inDeps) {
                if ("modId".equalsIgnoreCase(key) && !val.isEmpty()) {
                    depModId = val;
                    if ("neoforge".equalsIgnoreCase(val) && isNeoForge) mod.hasNeoForge = true;
                } else if ("versionRange".equalsIgnoreCase(key) && !val.isEmpty()) {
                    depRange = val;
                } else if ("mandatory".equalsIgnoreCase(key) && "false".equalsIgnoreCase(val)) {
                    depMandatory = false;
                } else if ("type".equalsIgnoreCase(key)) {
                    if ("incompatible".equalsIgnoreCase(val)) {
                        depIncompatible = true;
                        depMandatory = false;
                    } else if ("optional".equalsIgnoreCase(val) || "discouraged".equalsIgnoreCase(val)) {
                        depMandatory = false;
                    }
                }
            } else if (inMods || mod.modId.isEmpty()) {
                if ("modId".equalsIgnoreCase(key) && mod.modId.isEmpty()) mod.modId = val;
                else if (("displayName".equalsIgnoreCase(key) || "name".equalsIgnoreCase(key)) && mod.name.isEmpty()) mod.name = val;
                else if ("version".equalsIgnoreCase(key) && mod.version.isEmpty()) mod.version = val;
            }
        }
        flushTomlDep(mod, depModId, depRange, depMandatory, depIncompatible);
        if (mod.name.isEmpty()) mod.name = mod.modId;
        if (mod.version.isEmpty()) mod.version = "1.0.0";
    }

    private static String stripTomlInlineComment(String raw) {
        boolean inDouble = false;
        boolean inSingle = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\\' && inDouble && i + 1 < raw.length()) {
                i++;
                continue;
            }
            if (c == '"' && !inSingle) inDouble = !inDouble;
            else if (c == '\'' && !inDouble) inSingle = !inSingle;
            else if (c == '#' && !inDouble && !inSingle) return raw.substring(0, i);
        }
        return raw;
    }

    private static void flushTomlDep(ModInfo mod, @Nullable String depModId, String depRange, boolean mandatory, boolean incompatible) {
        if (depModId == null || depModId.isEmpty()) return;
        if (incompatible) {
            mod.conflicts.put(depModId, depRange);
        } else if (mandatory) {
            mod.depends.put(depModId, depRange);
        }
    }

    private static void scanNestedJar(ZipFile zip, ZipEntry jarEntry, Set<String> nestedModIds) {
        try (InputStream is = zip.getInputStream(jarEntry);
             ZipInputStream zis = new ZipInputStream(is)) {
            ZipEntry subEntry;
            while ((subEntry = zis.getNextEntry()) != null) {
                String subName = subEntry.getName();
                if ("fabric.mod.json".equals(subName) || "quilt.mod.json".equals(subName)) {
                    String subJson = readStreamUtf8(zis);
                    try {
                        JSONObject subObj = new JSONObject(stripJsonComments(subJson));
                        String id = subObj.optString("id", "").trim();
                        if (!id.isEmpty()) nestedModIds.add(id.toLowerCase(Locale.ROOT));
                        JSONObject ql = subObj.optJSONObject("quilt_loader");
                        if (ql != null) {
                            String qid = ql.optString("id", "").trim();
                            if (!qid.isEmpty()) nestedModIds.add(qid.toLowerCase(Locale.ROOT));
                        }
                        Object providesObj = subObj.opt("provides");
                        if (providesObj instanceof JSONArray) {
                            JSONArray arr = (JSONArray) providesObj;
                            for (int i = 0; i < arr.length(); i++) {
                                String prov = arr.optString(i, "").trim();
                                if (!prov.isEmpty()) nestedModIds.add(prov.toLowerCase(Locale.ROOT));
                            }
                        }
                    } catch (Throwable t) {
                        Log.w(TAG, "Failed parsing nested manifest in " + jarEntry.getName(), t);
                    }
                } else if ("META-INF/mods.toml".equalsIgnoreCase(subName) || "META-INF/neoforge.mods.toml".equalsIgnoreCase(subName)) {
                    String subToml = readStreamUtf8(zis);
                    ModInfo tmp = new ModInfo();
                    parseTomlManifest(subToml, tmp, subName.toLowerCase(Locale.ROOT).contains("neoforge"));
                    if (tmp.modId != null && !tmp.modId.isEmpty()) {
                        nestedModIds.add(tmp.modId.toLowerCase(Locale.ROOT));
                    }
                }
                zis.closeEntry();
            }
        } catch (Throwable t) {
            Log.w(TAG, "Failed scanning nested jar: " + jarEntry.getName(), t);
        }
    }

    private static String readStreamUtf8(InputStream is) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int len;
        while ((len = is.read(buf)) != -1) {
            baos.write(buf, 0, len);
        }
        return baos.toString("UTF-8");
    }

    private static String readEntryUtf8(ZipFile zip, ZipEntry entry) throws Exception {
        try (InputStream is = zip.getInputStream(entry)) {
            return readStreamUtf8(is);
        }
    }

    private static String stripJsonComments(String json) {
        if (json == null) return "";
        StringBuilder sb = new StringBuilder();
        boolean inString = false;
        for (int i = 0; i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '\\' && inString && i + 1 < json.length()) {
                sb.append(c).append(json.charAt(i + 1));
                i++;
                continue;
            }
            if (c == '\"') {
                inString = !inString;
                sb.append(c);
                continue;
            }
            if (!inString && c == '/' && i + 1 < json.length()) {
                if (json.charAt(i + 1) == '/') {
                    i += 2;
                    while (i < json.length() && json.charAt(i) != '\n') i++;
                    if (i < json.length()) sb.append('\n');
                    continue;
                } else if (json.charAt(i + 1) == '*') {
                    i += 2;
                    while (i + 1 < json.length() && !(json.charAt(i) == '*' && json.charAt(i + 1) == '/')) i++;
                    i++;
                    continue;
                }
            }
            sb.append(c);
        }
        return sb.toString();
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
