use jni::objects::{JClass, JString};
use jni::sys::jstring;
use jni::JNIEnv;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::BTreeMap;
use std::fs::{self, File};
use std::io::Read;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::path::{Component, Path};
use zip::ZipArchive;

const ERR_UNSAFE_PATH: &str = "unsafe_path";

pub fn validate_safe_rel_path(path: &str) -> bool {
    if path.is_empty() || path.contains('\0') {
        return false;
    }
    if path.starts_with('/') || path.starts_with('\\') {
        return false;
    }
    let normalized = path.replace('\\', "/");
    // Reject Windows drive-letter prefixes such as "C:/foo" or "C:foo"
    let bytes = normalized.as_bytes();
    if bytes.len() >= 2 && bytes[0].is_ascii_alphabetic() && bytes[1] == b':' {
        return false;
    }
    let mut has_normal = false;
    for comp in Path::new(&normalized).components() {
        match comp {
            Component::Normal(_) => has_normal = true,
            Component::CurDir => {}
            Component::ParentDir | Component::RootDir | Component::Prefix(_) => return false,
        }
    }
    has_normal
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct RawMrpack {
    #[serde(default)]
    format_version: i32,
    #[serde(default)]
    game: String,
    #[serde(default)]
    version_id: String,
    #[serde(default)]
    name: String,
    #[serde(default)]
    summary: Option<String>,
    #[serde(default)]
    files: Vec<RawMrpackFile>,
    #[serde(default)]
    dependencies: BTreeMap<String, String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct RawMrpackFile {
    path: String,
    #[serde(default)]
    downloads: Vec<String>,
    #[serde(default)]
    file_size: i64,
    #[serde(default)]
    hashes: Option<RawMrpackHashes>,
    #[serde(default)]
    env: Option<RawMrpackEnv>,
}

#[derive(Deserialize)]
struct RawMrpackHashes {
    #[serde(default)]
    sha1: Option<String>,
    #[serde(default)]
    sha512: Option<String>,
}

#[derive(Deserialize)]
struct RawMrpackEnv {
    #[serde(default)]
    client: Option<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct CompactMrpack {
    format_version: i32,
    game: String,
    version_id: String,
    name: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    summary: Option<String>,
    dependencies: BTreeMap<String, String>,
    files: Vec<CompactMrpackFile>,
}

#[derive(Serialize)]
struct CompactMrpackFile {
    path: String,
    url: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    sha1: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    sha512: Option<String>,
    size: i64,
}

pub fn parse_mrpack_json(raw: &str) -> Result<String, String> {
    let parsed: RawMrpack = serde_json::from_str(raw).map_err(|e| e.to_string())?;
    let mut files = Vec::with_capacity(parsed.files.len());
    for entry in parsed.files {
        if !validate_safe_rel_path(&entry.path) {
            return Err(ERR_UNSAFE_PATH.to_string());
        }
        if let Some(ref env) = entry.env {
            if let Some(ref client) = env.client {
                if client.eq_ignore_ascii_case("unsupported") {
                    continue;
                }
            }
        }
        let url = entry.downloads.into_iter().next().unwrap_or_default();
        let (sha1, sha512) = match entry.hashes {
            Some(h) => (h.sha1, h.sha512),
            None => (None, None),
        };
        files.push(CompactMrpackFile {
            path: entry.path,
            url,
            sha1,
            sha512,
            size: entry.file_size,
        });
    }
    let out = CompactMrpack {
        format_version: parsed.format_version,
        game: parsed.game,
        version_id: parsed.version_id,
        name: parsed.name,
        summary: parsed.summary,
        dependencies: parsed.dependencies,
        files,
    };
    serde_json::to_string(&out).map_err(|e| e.to_string())
}

fn read_zip_entry_string(zip_path: &str, entry_name: &str) -> Result<String, String> {
    let file = File::open(zip_path).map_err(|e| e.to_string())?;
    let mut archive = ZipArchive::new(file).map_err(|e| e.to_string())?;
    let mut entry = archive.by_name(entry_name).map_err(|e| e.to_string())?;
    // Guard against absurd manifest bombs (16 MiB limit)
    if entry.size() > 16 * 1024 * 1024 {
        return Err("manifest_too_large".to_string());
    }
    let mut content = String::new();
    entry
        .by_ref()
        .take(16 * 1024 * 1024 + 1)
        .read_to_string(&mut content)
        .map_err(|e| e.to_string())?;
    if content.len() > 16 * 1024 * 1024 {
        return Err("manifest_too_large".to_string());
    }
    Ok(content)
}

pub fn parse_mrpack_zip(zip_path: &str) -> Result<String, String> {
    let raw = read_zip_entry_string(zip_path, "modrinth.index.json")?;
    parse_mrpack_json(&raw)
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct RawCurseManifest {
    #[serde(default)]
    name: String,
    #[serde(default)]
    version: String,
    #[serde(default)]
    author: String,
    #[serde(default)]
    manifest_type: String,
    #[serde(default)]
    manifest_version: i32,
    #[serde(default)]
    overrides: Option<String>,
    #[serde(default)]
    minecraft: Option<RawCurseMinecraft>,
    #[serde(default)]
    files: Vec<RawCurseFile>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct RawCurseMinecraft {
    #[serde(default)]
    version: String,
    #[serde(default)]
    mod_loaders: Vec<RawCurseModLoader>,
}

#[derive(Deserialize, Serialize)]
struct RawCurseModLoader {
    #[serde(default)]
    id: String,
    #[serde(default)]
    primary: bool,
}

fn default_true() -> bool {
    true
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
struct RawCurseFile {
    #[serde(rename = "projectID")]
    project_id: i64,
    #[serde(rename = "fileID")]
    file_id: i64,
    #[serde(default = "default_true")]
    required: bool,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct CompactCurseManifest {
    name: String,
    version: String,
    author: String,
    manifest_type: String,
    manifest_version: i32,
    overrides: String,
    mc_version: String,
    mod_loaders: Vec<RawCurseModLoader>,
    files: Vec<RawCurseFile>,
}

pub fn parse_curseforge_json(raw: &str) -> Result<String, String> {
    let parsed: RawCurseManifest = serde_json::from_str(raw).map_err(|e| e.to_string())?;
    let overrides = match parsed.overrides {
        Some(ref ov) if !ov.trim().is_empty() => {
            if !validate_safe_rel_path(ov.trim()) {
                return Err(ERR_UNSAFE_PATH.to_string());
            }
            ov.trim().to_string()
        }
        _ => "overrides".to_string(),
    };
    let (mc_version, mod_loaders) = match parsed.minecraft {
        Some(mc) => (mc.version, mc.mod_loaders),
        None => (String::new(), Vec::new()),
    };
    let out = CompactCurseManifest {
        name: parsed.name,
        version: parsed.version,
        author: parsed.author,
        manifest_type: parsed.manifest_type,
        manifest_version: parsed.manifest_version,
        overrides,
        mc_version,
        mod_loaders,
        files: parsed.files,
    };
    serde_json::to_string(&out).map_err(|e| e.to_string())
}

pub fn parse_curseforge_zip(zip_path: &str) -> Result<String, String> {
    let raw = read_zip_entry_string(zip_path, "manifest.json")?;
    parse_curseforge_json(&raw)
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct CompactArtifact {
    #[serde(skip_serializing_if = "Option::is_none")]
    id: Option<String>,
    url: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    sha1: Option<String>,
    size: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct CompactVersionSummary {
    #[serde(skip_serializing_if = "Option::is_none")]
    id: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    inherits_from: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    main_class: Option<String>,
    #[serde(rename = "type", skip_serializing_if = "Option::is_none")]
    ver_type: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    assets: Option<String>,
    java_major_version: i32,
    #[serde(skip_serializing_if = "Option::is_none")]
    asset_index: Option<CompactArtifact>,
    #[serde(skip_serializing_if = "Option::is_none")]
    client: Option<CompactArtifact>,
    libraries_count: usize,
}

pub fn parse_version_json_str(raw: &str) -> Result<String, String> {
    let v: Value = serde_json::from_str(raw).map_err(|e| e.to_string())?;
    let obj = v.as_object().ok_or_else(|| "not_object".to_string())?;

    let mut libraries_count = 0usize;
    if let Some(libs) = obj.get("libraries").and_then(|x| x.as_array()) {
        libraries_count = libs.len();
        for lib in libs {
            if let Some(downloads) = lib.get("downloads").and_then(|x| x.as_object()) {
                if let Some(path) = downloads
                    .get("artifact")
                    .and_then(|a| a.get("path"))
                    .and_then(|p| p.as_str())
                {
                    if !validate_safe_rel_path(path) {
                        return Err(ERR_UNSAFE_PATH.to_string());
                    }
                }
                if let Some(classifiers) = downloads.get("classifiers").and_then(|x| x.as_object())
                {
                    for clf in classifiers.values() {
                        if let Some(path) = clf.get("path").and_then(|p| p.as_str()) {
                            if !validate_safe_rel_path(path) {
                                return Err(ERR_UNSAFE_PATH.to_string());
                            }
                        }
                    }
                }
            }
        }
    }

    let asset_index = obj.get("assetIndex").and_then(|ai| {
        let url = ai.get("url").and_then(|u| u.as_str())?;
        let id = ai.get("id").and_then(|s| s.as_str()).map(|s| s.to_string());
        Some(CompactArtifact {
            id,
            url: url.to_string(),
            sha1: ai
                .get("sha1")
                .and_then(|s| s.as_str())
                .map(|s| s.to_string()),
            size: ai.get("size").and_then(|n| n.as_i64()).unwrap_or(-1),
        })
    });
    if let Some(ref ai) = asset_index {
        if let Some(ref id) = ai.id {
            if !validate_safe_rel_path(id) {
                return Err(ERR_UNSAFE_PATH.to_string());
            }
        }
    }
    if let Some(log_id) = obj
        .get("logging")
        .and_then(|l| l.get("client"))
        .and_then(|c| c.get("file"))
        .and_then(|f| f.get("id"))
        .and_then(|s| s.as_str())
    {
        if !validate_safe_rel_path(log_id) {
            return Err(ERR_UNSAFE_PATH.to_string());
        }
    }

    let client = obj
        .get("downloads")
        .and_then(|d| d.get("client"))
        .and_then(|c| {
            let url = c.get("url").and_then(|u| u.as_str())?;
            Some(CompactArtifact {
                id: None,
                url: url.to_string(),
                sha1: c.get("sha1").and_then(|s| s.as_str()).map(|s| s.to_string()),
                size: c.get("size").and_then(|n| n.as_i64()).unwrap_or(-1),
            })
        });

    let java_major_version = obj
        .get("javaVersion")
        .and_then(|jv| {
            jv.get("majorVersion")
                .or_else(|| jv.get("version"))
                .and_then(|n| n.as_i64())
        })
        .unwrap_or(0) as i32;

    let summary = CompactVersionSummary {
        id: obj
            .get("id")
            .and_then(|s| s.as_str())
            .map(|s| s.to_string()),
        inherits_from: obj
            .get("inheritsFrom")
            .and_then(|s| s.as_str())
            .map(|s| s.to_string()),
        main_class: obj
            .get("mainClass")
            .and_then(|s| s.as_str())
            .map(|s| s.to_string()),
        ver_type: obj
            .get("type")
            .and_then(|s| s.as_str())
            .map(|s| s.to_string()),
        assets: obj
            .get("assets")
            .and_then(|s| s.as_str())
            .map(|s| s.to_string()),
        java_major_version,
        asset_index,
        client,
        libraries_count,
    };
    serde_json::to_string(&summary).map_err(|e| e.to_string())
}

pub fn parse_version_json_file(path: &str) -> Result<String, String> {
    let meta = fs::metadata(path).map_err(|e| e.to_string())?;
    if meta.len() > 16 * 1024 * 1024 {
        return Err("manifest_too_large".to_string());
    }
    let raw = fs::read_to_string(path).map_err(|e| e.to_string())?;
    parse_version_json_str(&raw)
}

fn result_to_jstring(env: &mut JNIEnv, res: Result<String, String>) -> jstring {
    let s = match res {
        Ok(ok) => ok,
        Err(err) if err == ERR_UNSAFE_PATH => r#"{"error":"unsafe_path"}"#.to_string(),
        Err(_) => return std::ptr::null_mut(),
    };
    env.new_string(s)
        .map(|js| js.into_raw())
        .unwrap_or_else(|_| std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_parseMrpackFromZip(
    mut env: JNIEnv,
    _class: JClass,
    zip_path: JString,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let Ok(path_str) = env.get_string(&zip_path).map(String::from) else {
            return std::ptr::null_mut();
        };
        result_to_jstring(&mut env, parse_mrpack_zip(&path_str))
    }))
    .unwrap_or_else(|_| std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_parseMrpackJson(
    mut env: JNIEnv,
    _class: JClass,
    raw_json: JString,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let Ok(raw_str) = env.get_string(&raw_json).map(String::from) else {
            return std::ptr::null_mut();
        };
        result_to_jstring(&mut env, parse_mrpack_json(&raw_str))
    }))
    .unwrap_or_else(|_| std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_parseCurseforgeFromZip(
    mut env: JNIEnv,
    _class: JClass,
    zip_path: JString,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let Ok(path_str) = env.get_string(&zip_path).map(String::from) else {
            return std::ptr::null_mut();
        };
        result_to_jstring(&mut env, parse_curseforge_zip(&path_str))
    }))
    .unwrap_or_else(|_| std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_parseCurseforgeJson(
    mut env: JNIEnv,
    _class: JClass,
    raw_json: JString,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let Ok(raw_str) = env.get_string(&raw_json).map(String::from) else {
            return std::ptr::null_mut();
        };
        result_to_jstring(&mut env, parse_curseforge_json(&raw_str))
    }))
    .unwrap_or_else(|_| std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_parseVersionJson(
    mut env: JNIEnv,
    _class: JClass,
    path_or_json: JString,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let Ok(input) = env.get_string(&path_or_json).map(String::from) else {
            return std::ptr::null_mut();
        };
        let res = if input.trim_start().starts_with('{') {
            parse_version_json_str(&input)
        } else {
            parse_version_json_file(&input)
        };
        result_to_jstring(&mut env, res)
    }))
    .unwrap_or_else(|_| std::ptr::null_mut())
}


pub fn scan_mods_dir_json(mods_dir: &str) -> Result<String, &'static str> {
    use rayon::prelude::*;
    use std::collections::{HashMap, HashSet};
    use std::fs::{self, File};
    use std::io::Read;
    use zip::ZipArchive;

    let dir = std::path::Path::new(mods_dir);
    if !dir.is_dir() {
        return Ok(serde_json::json!({
            "modsCount": 0,
            "duplicates": [],
            "missingDeps": [],
            "x86Natives": [],
            "corruptJars": []
        })
        .to_string());
    }

    let jar_paths: Vec<std::path::PathBuf> = fs::read_dir(dir)
        .map_err(|_| "io_error")?
        .filter_map(|e| e.ok().map(|x| x.path()))
        .filter(|p| {
            p.is_file()
                && p.extension()
                    .and_then(|e| e.to_str())
                    .map(|e| e.eq_ignore_ascii_case("jar"))
                    .unwrap_or(false)
        })
        .collect();

    struct ModEntry {
        file: String,
        ids: Vec<String>,
        depends: Vec<String>,
        has_x86: bool,
        corrupt: bool,
    }

    let entries: Vec<ModEntry> = jar_paths
        .par_iter()
        .map(|path| {
            let file_name = path
                .file_name()
                .and_then(|n| n.to_str())
                .unwrap_or("")
                .to_string();

            let Ok(f) = File::open(path) else {
                return ModEntry {
                    file: file_name,
                    ids: vec![],
                    depends: vec![],
                    has_x86: false,
                    corrupt: true,
                };
            };
            let Ok(mut zip) = ZipArchive::new(f) else {
                return ModEntry {
                    file: file_name,
                    ids: vec![],
                    depends: vec![],
                    has_x86: false,
                    corrupt: true,
                };
            };

            let mut ids = Vec::new();
            let mut depends = Vec::new();
            let mut has_x86 = false;

            // Detect x86/x86_64 native libs bundled in the JAR
            for i in 0..zip.len() {
                if let Ok(entry) = zip.by_index_raw(i) {
                    let name = entry.name().to_ascii_lowercase();
                    if (name.contains("x86_64") || name.contains("/x86/") || name.contains("i386"))
                        && (name.ends_with(".so") || name.ends_with(".dll"))
                    {
                        has_x86 = true;
                        break;
                    }
                }
            }

            // Parse fabric.mod.json if present
            let mut found_fabric = false;
            if let Ok(mut entry) = zip.by_name("fabric.mod.json") {
                found_fabric = true;
                let mut buf = String::new();
                if entry.read_to_string(&mut buf).is_ok() {
                    if let Ok(val) = serde_json::from_str::<Value>(&buf) {
                        if let Some(id) = val.get("id").and_then(|v| v.as_str()) {
                            ids.push(id.to_string());
                        }
                        if let Some(provides) = val.get("provides").and_then(|v| v.as_array()) {
                            for p in provides {
                                if let Some(pid) = p.as_str() {
                                    ids.push(pid.to_string());
                                }
                            }
                        }
                        if let Some(deps) = val.get("depends").and_then(|v| v.as_object()) {
                            for k in deps.keys() {
                                if !matches!(
                                    k.as_str(),
                                    "minecraft" | "java" | "fabricloader" | "fabric-loader" | "quilt_loader"
                                ) {
                                    depends.push(k.to_string());
                                }
                            }
                        }
                    }
                }
            }
            if !found_fabric {
                if let Ok(mut entry) = zip.by_name("quilt.mod.json") {
                let mut buf = String::new();
                if entry.read_to_string(&mut buf).is_ok() {
                    if let Ok(val) = serde_json::from_str::<Value>(&buf) {
                        if let Some(loader) = val.get("quilt_loader") {
                            if let Some(id) = loader.get("id").and_then(|v| v.as_str()) {
                                ids.push(id.to_string());
                            }
                            if let Some(provides) = loader.get("provides").and_then(|v| v.as_array()) {
                                for p in provides {
                                    if let Some(pid) = p.get("id").and_then(|v| v.as_str()) {
                                        ids.push(pid.to_string());
                                    }
                                }
                            }
                            if let Some(deps) = loader.get("depends").and_then(|v| v.as_array()) {
                                for d in deps {
                                    let optional = d.get("optional").and_then(|v| v.as_bool()).unwrap_or(false);
                                    if !optional {
                                        if let Some(did) = d.get("id").and_then(|v| v.as_str()) {
                                            if !matches!(
                                                did,
                                                "minecraft" | "java" | "fabricloader" | "quilt_loader"
                                            ) {
                                                depends.push(did.to_string());
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                }
            }

            ModEntry {
                file: file_name,
                ids,
                depends,
                has_x86,
                corrupt: false,
            }
        })
        .collect();

    let mut id_to_files: HashMap<String, Vec<String>> = HashMap::new();
    let mut present_ids: HashSet<String> = HashSet::new();
    let mut x86_natives = Vec::new();
    let mut corrupt_jars = Vec::new();

    for e in &entries {
        if e.corrupt {
            corrupt_jars.push(e.file.clone());
            continue;
        }
        if e.has_x86 {
            x86_natives.push(e.file.clone());
        }
        for id in &e.ids {
            present_ids.insert(id.clone());
            id_to_files.entry(id.clone()).or_default().push(e.file.clone());
        }
    }

    let duplicates: Vec<Value> = id_to_files
        .into_iter()
        .filter(|(_, files)| files.len() > 1)
        .map(|(id, files)| serde_json::json!({ "id": id, "files": files }))
        .collect();

    let mut missing_deps = Vec::new();
    for e in &entries {
        for dep in &e.depends {
            if !present_ids.contains(dep) {
                missing_deps.push(serde_json::json!({
                    "file": e.file,
                    "missing": dep
                }));
            }
        }
    }

    Ok(serde_json::json!({
        "modsCount": entries.len(),
        "duplicates": duplicates,
        "missingDeps": missing_deps,
        "x86Natives": x86_natives,
        "corruptJars": corrupt_jars
    })
    .to_string())
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_scanModsDir(
    mut env: JNIEnv,
    _class: JClass,
    mods_dir: JString,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let Ok(dir_str) = env.get_string(&mods_dir).map(String::from) else {
            return std::ptr::null_mut();
        };
        result_to_jstring(&mut env, scan_mods_dir_json(&dir_str).map_err(|e| e.to_string()))
    }))
    .unwrap_or_else(|_| std::ptr::null_mut())
}


fn parse_ver_part(part: &str) -> u32 {
    let digits: String = part.chars().take_while(|c| c.is_ascii_digit()).collect();
    digits.parse::<u32>().unwrap_or(0)
}

fn preprocess_library_value(lib: &mut Value) {
    const MAVEN_CENTRAL: &str = "https://maven-central-eu.storage-download.googleapis.com/maven2/";
    let Some(name_str) = lib.get("name").and_then(|v| v.as_str()).map(|s| s.to_string()) else {
        return;
    };
    let parts: Vec<&str> = name_str.split(':').collect();
    if parts.len() < 3 {
        return;
    }
    let (provider, module, ver) = (parts[0], parts[1], parts[2]);
    let vparts: Vec<&str> = ver.split('.').collect();
    let major = vparts.first().map(|s| parse_ver_part(s)).unwrap_or(0);
    let minor = vparts.get(1).map(|s| parse_ver_part(s)).unwrap_or(0);

    if provider == "net.java.dev.jna" && module == "jna" {
        if major > 5 || (major == 5 && minor >= 13) {
            return;
        }
        lib["name"] = Value::String("net.java.dev.jna:jna:5.13.0".to_string());
        lib["replaced"] = Value::Bool(true);
        lib["downloads"] = serde_json::json!({
            "artifact": {
                "path": "net/java/dev/jna/jna/5.13.0/jna-5.13.0.jar",
                "sha1": "1200e7ebeedbe0d10062093f32925a912020e747",
                "url": format!("{MAVEN_CENTRAL}net/java/dev/jna/jna/5.13.0/jna-5.13.0.jar"),
                "size": 1879325
            }
        });
    } else if provider == "com.github.oshi" && module == "oshi-core" {
        if major != 6 || minor != 2 {
            return;
        }
        lib["name"] = Value::String("com.github.oshi:oshi-core:6.3.0".to_string());
        lib["replaced"] = Value::Bool(true);
        lib["downloads"] = serde_json::json!({
            "artifact": {
                "path": "com/github/oshi/oshi-core/6.3.0/oshi-core-6.3.0.jar",
                "sha1": "9e98cf55be371cafdb9c70c35d04ec2a8c2b42ac",
                "url": format!("{MAVEN_CENTRAL}com/github/oshi/oshi-core/6.3.0/oshi-core-6.3.0.jar"),
                "size": 957945
            }
        });
    }
}

pub fn resolve_version_json(
    versions_dir: &str,
    version_name: &str,
    skip_inheriting: bool,
) -> Result<String, String> {
    use std::collections::HashSet;
    use std::fs;
    use std::path::Path;

    let custom_path = Path::new(versions_dir)
        .join(version_name)
        .join(format!("{version_name}.json"));
    let custom_raw = fs::read_to_string(&custom_path).map_err(|e| format!("io_error: {e}"))?;
    let custom: Value =
        serde_json::from_str(&custom_raw).map_err(|e| format!("json_error: {e}"))?;

    let inherits_from = custom
        .get("inheritsFrom")
        .and_then(|v| v.as_str())
        .map(|s| s.to_string());
    let custom_id = custom
        .get("id")
        .and_then(|v| v.as_str())
        .map(|s| s.to_string());

    let mut result = if !skip_inheriting
        && inherits_from.is_some()
        && inherits_from != custom_id
    {
        let parent_name = inherits_from.unwrap();
        let parent_path = Path::new(versions_dir)
            .join(&parent_name)
            .join(format!("{parent_name}.json"));
        let parent_raw =
            fs::read_to_string(&parent_path).map_err(|e| format!("missing_parent: {e}"))?;
        let mut parent: Value =
            serde_json::from_str(&parent_raw).map_err(|e| format!("json_error: {e}"))?;

        parent["inheritsFrom"] = Value::String(parent_name);

        let keys = [
            "assetIndex",
            "assets",
            "id",
            "mainClass",
            "minecraftArguments",
            "releaseTime",
            "time",
            "type",
            "environment",
            "disableRendererChecks",
            "javaVersion",
        ];
        if let (Some(p_obj), Some(c_obj)) = (parent.as_object_mut(), custom.as_object()) {
            for k in keys {
                if let Some(v) = c_obj.get(k) {
                    if !v.is_null() {
                        p_obj.insert(k.to_string(), v.clone());
                    }
                }
            }
        }

        // O(N) library merge with custom taking precedence by provider:module
        if let Some(custom_libs) = custom.get("libraries").and_then(|v| v.as_array()) {
            let mut merged: Vec<Value> = custom_libs.clone();
            let mut seen: HashSet<String> = HashSet::new();
            for lib in &merged {
                if let Some(name) = lib.get("name").and_then(|v| v.as_str()) {
                    let mut it = name.split(':');
                    if let (Some(prov), Some(mod_name)) = (it.next(), it.next()) {
                        seen.insert(format!("{prov}:{mod_name}"));
                    }
                }
            }
            if let Some(parent_libs) = parent.get("libraries").and_then(|v| v.as_array()) {
                for lib in parent_libs {
                    let key = lib.get("name").and_then(|v| v.as_str()).and_then(|n| {
                        let mut it = n.split(':');
                        Some(format!("{}:{}", it.next()?, it.next()?))
                    });
                    if let Some(k) = key {
                        if seen.contains(&k) {
                            continue;
                        }
                        seen.insert(k);
                    }
                    merged.push(lib.clone());
                }
            }
            parent["libraries"] = Value::Array(merged);
        }

        // Merge arguments arrays (game / jvm)
        if let Some(c_args) = custom.get("arguments").and_then(|v| v.as_object()) {
            if !parent.get("arguments").map(|v| v.is_object()).unwrap_or(false) {
                parent["arguments"] = custom["arguments"].clone();
            } else if let Some(p_args) = parent.get_mut("arguments").and_then(|v| v.as_object_mut())
            {
                for field in ["game", "jvm"] {
                    if let Some(c_arr) = c_args.get(field).and_then(|v| v.as_array()) {
                        if let Some(p_arr) = p_args.get_mut(field).and_then(|v| v.as_array_mut()) {
                            p_arr.extend(c_arr.iter().cloned());
                        } else {
                            p_args.insert(field.to_string(), Value::Array(c_arr.clone()));
                        }
                    }
                }
            }
        }

        parent
    } else {
        custom
    };

    if let Some(libs) = result.get_mut("libraries").and_then(|v| v.as_array_mut()) {
        for lib in libs.iter_mut() {
            preprocess_library_value(lib);
        }
    }

    Ok(result.to_string())
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_resolveVersionJson(
    mut env: JNIEnv,
    _class: JClass,
    versions_dir: JString,
    version_name: JString,
    skip_inheriting: jni::sys::jboolean,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let Ok(dir_str) = env.get_string(&versions_dir).map(String::from) else {
            return std::ptr::null_mut();
        };
        let Ok(name_str) = env.get_string(&version_name).map(String::from) else {
            return std::ptr::null_mut();
        };
        let skip = skip_inheriting != 0;
        result_to_jstring(&mut env, resolve_version_json(&dir_str, &name_str, skip))
    }))
    .unwrap_or_else(|_| std::ptr::null_mut())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn validates_safe_paths() {
        assert!(validate_safe_rel_path("mods/sodium.jar"));
        assert!(validate_safe_rel_path("config/sub/test.json"));
        assert!(validate_safe_rel_path("overrides"));
        assert!(!validate_safe_rel_path(""));
        assert!(!validate_safe_rel_path("../evil.jar"));
        assert!(!validate_safe_rel_path("mods/../../evil.jar"));
        assert!(!validate_safe_rel_path("/etc/passwd"));
        assert!(!validate_safe_rel_path("..\\evil.jar"));
        assert!(!validate_safe_rel_path("C:\\evil.jar"));
        assert!(!validate_safe_rel_path("mods/a\0b.jar"));
    }

    #[test]
    fn parses_mrpack_and_rejects_traversal() {
        let ok = r#"{
            "formatVersion": 1,
            "game": "minecraft",
            "versionId": "1.0.0",
            "name": "Libre Pack",
            "dependencies": {"minecraft": "1.21.4", "fabric-loader": "0.16.10"},
            "files": [
                {
                    "path": "mods/sodium.jar",
                    "downloads": ["https://cdn.modrinth.com/sodium.jar"],
                    "fileSize": 12345,
                    "hashes": {"sha1": "aaa", "sha512": "bbb"},
                    "env": {"client": "required", "server": "unsupported"}
                },
                {
                    "path": "mods/server-only.jar",
                    "downloads": ["https://cdn.modrinth.com/server.jar"],
                    "fileSize": 500,
                    "env": {"client": "unsupported", "server": "required"}
                }
            ]
        }"#;
        let out: Value = serde_json::from_str(&parse_mrpack_json(ok).unwrap()).unwrap();
        assert_eq!(out["name"], "Libre Pack");
        assert_eq!(out["dependencies"]["minecraft"], "1.21.4");
        assert_eq!(out["files"].as_array().unwrap().len(), 1);
        assert_eq!(out["files"][0]["path"], "mods/sodium.jar");

        let bad = r#"{
            "formatVersion": 1,
            "game": "minecraft",
            "versionId": "1.0.0",
            "name": "Evil Pack",
            "dependencies": {},
            "files": [{"path": "../escape.jar", "downloads": ["https://x/y"], "fileSize": 1}]
        }"#;
        assert_eq!(parse_mrpack_json(bad).unwrap_err(), ERR_UNSAFE_PATH);
    }

    #[test]
    fn parses_curseforge_and_rejects_bad_overrides() {
        let ok = r#"{
            "name": "CF Pack",
            "version": "2.0",
            "author": "PolskieWin",
            "manifestType": "minecraftModpack",
            "manifestVersion": 1,
            "overrides": "overrides",
            "minecraft": {
                "version": "1.20.1",
                "modLoaders": [{"id": "fabric-0.15.11", "primary": true}]
            },
            "files": [{"projectID": 394468, "fileID": 12345, "required": true}]
        }"#;
        let out: Value = serde_json::from_str(&parse_curseforge_json(ok).unwrap()).unwrap();
        assert_eq!(out["mcVersion"], "1.20.1");
        assert_eq!(out["modLoaders"][0]["id"], "fabric-0.15.11");
        assert_eq!(out["files"].as_array().unwrap().len(), 1);

        let bad = r#"{
            "name": "Evil CF",
            "overrides": "../../root",
            "minecraft": {"version": "1.20.1", "modLoaders": []},
            "files": []
        }"#;
        assert_eq!(parse_curseforge_json(bad).unwrap_err(), ERR_UNSAFE_PATH);
    }

    #[test]
    fn parses_version_json_and_blocks_unsafe_library_path() {
        let ok = r#"{
            "id": "fabric-loader-0.16.10-1.21.4",
            "inheritsFrom": "1.21.4",
            "mainClass": "net.fabricmc.loader.impl.launch.knot.KnotClient",
            "type": "release",
            "assets": "19",
            "javaVersion": {"majorVersion": 21},
            "assetIndex": {"id": "19", "url": "https://piston-meta/19.json", "sha1": "abc", "size": 42},
            "downloads": {"client": {"url": "https://piston-data/client.jar", "sha1": "def", "size": 99}},
            "libraries": [
                {"name": "org.ow2.asm:asm:9.7", "downloads": {"artifact": {"path": "org/ow2/asm/asm/9.7/asm-9.7.jar"}}}
            ]
        }"#;
        let out: Value = serde_json::from_str(&parse_version_json_str(ok).unwrap()).unwrap();
        assert_eq!(out["inheritsFrom"], "1.21.4");
        assert_eq!(out["javaMajorVersion"], 21);
        assert_eq!(out["librariesCount"], 1);
        assert_eq!(out["client"]["sha1"], "def");

        let bad = r#"{
            "id": "evil",
            "libraries": [
                {"downloads": {"artifact": {"path": "../pwn.jar"}}}
            ]
        }"#;
        assert_eq!(parse_version_json_str(bad).unwrap_err(), ERR_UNSAFE_PATH);
    }
}
