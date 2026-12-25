package org.libre.launcher.modding.modpacks.api;

import androidx.annotation.Nullable;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.libre.launcher.Tools;
import org.libre.launcher.utils.HashUtils;
import org.libre.launcher.utils.ZipUtils;

import org.libre.launcher.RustManifestParser;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipOutputStream;

/**
 * Builds a Modrinth-format .mrpack from an existing launcher instance.
 * Index matching, env resolution, and JSON generation run in Rust (mrpack_export.rs).
 */
public class MrpackExporter {
    private static final String MODRINTH_API = "https://api.modrinth.com/v2";

    public interface ProgressListener {
        void onProgress(String message);
    }

    public static class ExportResult {
        public final int totalModJars;
        public final int matchedOnModrinth;
        public final File outputFile;
        public ExportResult(int totalModJars, int matchedOnModrinth, File outputFile) {
            this.totalModJars = totalModJars;
            this.matchedOnModrinth = matchedOnModrinth;
            this.outputFile = outputFile;
        }
    }

    public static ExportResult export(File instanceDir, String packName, String packVersion,
                                       @Nullable String packDescription, @Nullable String minecraftVersionId,
                                       Map<String, Boolean> selectionOverrides, File outputFile,
                                       @Nullable ProgressListener progressListener) throws IOException {
        List<File> modJarFiles = new ArrayList<>();
        List<String> modJarRelPaths = new ArrayList<>();
        List<File> overrideFiles = new ArrayList<>();
        List<String> overrideRelPaths = new ArrayList<>();

        collectSelectedFiles(instanceDir, "", selectionOverrides, false,
                modJarFiles, modJarRelPaths, overrideFiles, overrideRelPaths);

        JsonArray jarsArray = new JsonArray();
        List<String> sha1List = new ArrayList<>(modJarFiles.size());
        Map<String, File> modJarByRel = new HashMap<>(modJarFiles.size());

        for (int i = 0; i < modJarFiles.size(); i++) {
            if (progressListener != null) {
                progressListener.onProgress("hashing:" + (i + 1) + ":" + modJarFiles.size());
            }
            File jar = modJarFiles.get(i);
            String relPath = modJarRelPaths.get(i);
            String sha1 = HashUtils.sha1Hex(jar);
            String sha512 = HashUtils.sha512Hex(jar);
            sha1List.add(sha1);
            modJarByRel.put(relPath, jar);

            JsonObject obj = new JsonObject();
            obj.addProperty("rel_path", relPath);
            obj.addProperty("sha1", sha1);
            obj.addProperty("sha512", sha512);
            obj.addProperty("file_size", jar.length());
            jarsArray.add(obj);
        }

        if (progressListener != null) progressListener.onProgress("checking");

        String versionFilesJson = fetchVersionsByHash(sha1List);
        String projectsJson = fetchProjectsForVersions(versionFilesJson);
        String depsJson = RustManifestParser.detectMrpackDependenciesJson(
                Tools.DIR_HOME_VERSION, minecraftVersionId == null ? "" : minecraftVersionId);

        String planRaw = RustManifestParser.buildMrpackExportPlanJson(
                packName == null ? "" : packName,
                packVersion == null ? "" : packVersion,
                packDescription == null ? "" : packDescription,
                depsJson == null || depsJson.isEmpty() ? "{}" : depsJson,
                jarsArray.toString(),
                versionFilesJson,
                projectsJson
        );

        JsonObject plan = JsonParser.parseString(planRaw).getAsJsonObject();
        String indexJson = plan.has("index_json") ? plan.get("index_json").getAsString() : "{}";
        int matchedCount = plan.has("matched_count") ? plan.get("matched_count").getAsInt() : 0;

        if (plan.has("unmatched_rel_paths")) {
            for (com.google.gson.JsonElement el : plan.getAsJsonArray("unmatched_rel_paths")) {
                String rel = el.getAsString();
                File f = modJarByRel.get(rel);
                if (f != null) {
                    overrideFiles.add(f);
                    overrideRelPaths.add(rel);
                }
            }
        }

        File parentDir = outputFile.getParentFile();
        if (parentDir != null && !parentDir.exists() && !parentDir.mkdirs()) {
            throw new IOException("Could not create output directory: " + parentDir);
        }

        try (FileOutputStream fos = new FileOutputStream(outputFile);
             ZipOutputStream zos = new ZipOutputStream(fos)) {
            ZipUtils.putBytes(zos, "modrinth.index.json", indexJson.getBytes(StandardCharsets.UTF_8));
            for (int i = 0; i < overrideFiles.size(); i++) {
                if (progressListener != null) {
                    progressListener.onProgress("packaging:" + (i + 1) + ":" + overrideFiles.size());
                }
                ZipUtils.putFile(zos, "overrides/" + overrideRelPaths.get(i), overrideFiles.get(i));
            }
        }

        return new ExportResult(modJarFiles.size(), matchedCount, outputFile);
    }

    private static void collectSelectedFiles(File node, String relPath, Map<String, Boolean> overrides,
                                              boolean inheritedChecked, List<File> modJarFiles,
                                              List<String> modJarRelPaths, List<File> overrideFiles,
                                              List<String> overrideRelPaths) {
        Boolean explicit = overrides.get(relPath);
        boolean checked = (explicit != null) ? explicit : inheritedChecked;
        if (node.isFile()) {
            if (!checked) return;
            boolean isTopLevelModJar = relPath.startsWith("mods/")
                    && !relPath.substring("mods/".length()).contains("/")
                    && relPath.toLowerCase(Locale.ROOT).endsWith(".jar");
            if (isTopLevelModJar) {
                modJarFiles.add(node);
                modJarRelPaths.add(relPath);
            } else {
                overrideFiles.add(node);
                overrideRelPaths.add(relPath);
            }
            return;
        }
        File[] children = node.listFiles();
        if (children == null) return;
        for (File child : children) {
            String childRelPath = relPath.isEmpty() ? child.getName() : relPath + "/" + child.getName();
            collectSelectedFiles(child, childRelPath, overrides, checked,
                    modJarFiles, modJarRelPaths, overrideFiles, overrideRelPaths);
        }
    }

    private static String fetchVersionsByHash(List<String> sha1Hashes) {
        if (sha1Hashes.isEmpty()) return "{}";
        JsonObject body = new JsonObject();
        JsonArray hashArray = new JsonArray();
        for (String h : sha1Hashes) hashArray.add(h);
        body.add("hashes", hashArray);
        body.addProperty("algorithm", "sha1");

        Map<String, String> headers = new HashMap<>();
        headers.put("Content-Type", "application/json");
        headers.put("Accept", "application/json");

        String raw = ApiHandler.postRaw(headers, MODRINTH_API + "/version_files", body.toString());
        return raw != null ? raw : "{}";
    }

    private static String fetchProjectsForVersions(String versionFilesJson) {
        Set<String> projectIds = new HashSet<>();
        try {
            JsonObject obj = JsonParser.parseString(versionFilesJson).getAsJsonObject();
            for (Map.Entry<String, com.google.gson.JsonElement> entry : obj.entrySet()) {
                if (entry.getValue().isJsonObject()) {
                    JsonObject ver = entry.getValue().getAsJsonObject();
                    if (ver.has("project_id") && !ver.get("project_id").isJsonNull()) {
                        projectIds.add(ver.get("project_id").getAsString());
                    }
                }
            }
        } catch (Exception ignored) {
            return "[]";
        }
        if (projectIds.isEmpty()) return "[]";

        JsonArray ids = new JsonArray();
        for (String id : projectIds) ids.add(id);
        try {
            String encoded = URLEncoder.encode(ids.toString(), "UTF-8");
            String raw = ApiHandler.getRaw(MODRINTH_API + "/projects?ids=" + encoded);
            return raw != null ? raw : "[]";
        } catch (UnsupportedEncodingException e) {
            return "[]";
        }
    }

    public static Map<String, String> detectDependencies(@Nullable String versionId) {
        Map<String, String> dependencies = new LinkedHashMap<>();
        if (versionId == null || versionId.isEmpty()) return dependencies;
        String json = RustManifestParser.detectMrpackDependenciesJson(Tools.DIR_HOME_VERSION, versionId);
        if (json == null || json.isEmpty()) return dependencies;
        Map<String, String> parsed = Tools.GLOBAL_GSON.fromJson(
                json, new com.google.gson.reflect.TypeToken<Map<String, String>>() {}.getType());
        if (parsed != null) dependencies.putAll(parsed);
        return dependencies;
    }
}
