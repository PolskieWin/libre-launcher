//! High-impact parallel Rust core for Libre Launcher startup, launch, modding,
//! hashing, and native library extraction hotspots.
//! Uses only crates already present in libre-extractor's Cargo.toml.

use jni::objects::{JClass, JString};
use jni::sys::{jbyteArray, jint, jstring};
use jni::JNIEnv;
use rayon::prelude::*;
use serde_json::{Map, Value};
use sha1::Sha1;
use sha2::{Digest, Sha256};
use std::collections::BTreeSet;
use std::fs::{self, File};
use std::io::{BufReader, BufWriter, Read, Write};
use std::path::Path;
use zip::ZipArchive;

const MAX_META_BYTES: u64 = 1024 * 1024; // 1 MiB cap for mod manifests
const MAX_ICON_BYTES: u64 = 4 * 1024 * 1024; // 4 MiB cap for mod icons
const IO_BUF_SIZE: usize = 64 * 1024;

// -------------------------------------------------------------
// Pure-Rust IEEE CRC32 (for NativesExtractor skip-if-unchanged)
// -------------------------------------------------------------

const fn build_crc32_table() -> [u32; 256] {
    let mut table = [0u32; 256];
    let mut i = 0usize;
    while i < 256 {
        let mut c = i as u32;
        let mut j = 0;
        while j < 8 {
            if (c & 1) != 0 {
                c = (c >> 1) ^ 0xEDB8_8320;
            } else {
                c >>= 1;
            }
            j += 1;
        }
        table[i] = c;
        i += 1;
    }
    table
}

static CRC32_TABLE: [u32; 256] = build_crc32_table();

fn file_crc32(path: &Path) -> std::io::Result<u32> {
    let mut file = File::open(path)?;
    let mut buf = [0u8; IO_BUF_SIZE];
    let mut crc: u32 = 0xFFFF_FFFF;
    loop {
        let n = file.read(&mut buf)?;
        if n == 0 {
            break;
        }
        for &b in &buf[..n] {
            let idx = ((crc ^ (b as u32)) & 0xFF) as usize;
            crc = (crc >> 8) ^ CRC32_TABLE[idx];
        }
    }
    Ok(!crc)
}

fn read_zip_text_bounded<R: Read + std::io::Seek>(
    archive: &mut ZipArchive<R>,
    name: &str,
    max_bytes: u64,
) -> Option<String> {
    let entry = archive.by_name(name).ok()?;
    if entry.is_dir() || entry.size() > max_bytes {
        return None;
    }
    let mut out = String::new();
    entry.take(max_bytes).read_to_string(&mut out).ok()?;
    Some(out)
}

fn read_zip_bytes_bounded<R: Read + std::io::Seek>(
    archive: &mut ZipArchive<R>,
    name: &str,
    max_bytes: u64,
) -> Option<Vec<u8>> {
    // Exact lookup first
    if let Ok(entry) = archive.by_name(name) {
        if !entry.is_dir() && entry.size() <= max_bytes {
            let mut out = Vec::with_capacity(entry.size().min(max_bytes) as usize);
            if entry.take(max_bytes).read_to_end(&mut out).is_ok() {
                return Some(out);
            }
        }
    }
    // Case-insensitive fallback
    let target_lower = name.to_ascii_lowercase();
    for i in 0..archive.len() {
        let entry = match archive.by_index(i) {
            Ok(e) => e,
            Err(_) => continue,
        };
        if entry.is_dir() || entry.size() > max_bytes {
            continue;
        }
        if entry.name().eq_ignore_ascii_case(&target_lower) {
            let mut out = Vec::with_capacity(entry.size().min(max_bytes) as usize);
            if entry.take(max_bytes).read_to_end(&mut out).is_ok() {
                return Some(out);
            }
        }
    }
    None
}

// -------------------------------------------------------------
// TOML minimal helpers (modId / logoFile inside [[mods]] only)
// -------------------------------------------------------------

fn parse_toml_quoted_value(rhs: &str) -> Option<String> {
    let trimmed = rhs.trim();
    let quote = trimmed.as_bytes().first().copied()?;
    if quote != b'"' && quote != b'\'' {
        return None;
    }
    let rest = &trimmed[1..];
    let end = rest.find(quote as char)?;
    let val = rest[..end].trim();
    if val.is_empty() {
        None
    } else {
        Some(val.to_string())
    }
}

fn extract_toml_mod_ids(toml_text: &str, out: &mut Vec<String>) {
    let mut in_deps = false;
    let mut in_mods = false;
    for raw_line in toml_text.lines() {
        let line = raw_line.trim();
        if line.is_empty() || line.starts_with('#') {
            continue;
        }
        if line.starts_with('[') {
            let lower = line.to_ascii_lowercase();
            if lower.starts_with("[[dependencies") || lower.starts_with("[dependencies") {
                in_deps = true;
                in_mods = false;
            } else if lower.starts_with("[[mods") {
                in_deps = false;
                in_mods = true;
            } else {
                in_deps = false;
                in_mods = false;
            }
            continue;
        }
        if in_deps {
            continue;
        }
        if let Some((k, v)) = line.split_once('=') {
            let key = k.trim();
            if key.eq_ignore_ascii_case("modId") && (in_mods || !in_deps) {
                if let Some(val) = parse_toml_quoted_value(v) {
                    out.push(val.to_ascii_lowercase());
                }
            }
        }
    }
}

fn extract_toml_field(toml_text: &str, target_key: &str) -> Option<String> {
    for raw_line in toml_text.lines() {
        let line = raw_line.trim();
        if line.is_empty() || line.starts_with('#') || line.starts_with('[') {
            continue;
        }
        if let Some((k, v)) = line.split_once('=') {
            if k.trim().eq_ignore_ascii_case(target_key) {
                return parse_toml_quoted_value(v);
            }
        }
    }
    None
}

// -------------------------------------------------------------
// 1. Parallel Mod ID Scanner
// -------------------------------------------------------------

fn extract_mod_ids_from_jar(path: &Path) -> Vec<String> {
    let mut ids = Vec::new();
    let file = match File::open(path) {
        Ok(f) => f,
        Err(_) => return ids,
    };
    let mut archive = match ZipArchive::new(BufReader::new(file)) {
        Ok(a) => a,
        Err(_) => return ids,
    };

    if let Some(text) = read_zip_text_bounded(&mut archive, "fabric.mod.json", MAX_META_BYTES) {
        if let Ok(val) = serde_json::from_str::<Value>(&text) {
            if let Some(id) = val.get("id").and_then(|v| v.as_str()) {
                let id = id.trim();
                if !id.is_empty() {
                    ids.push(id.to_ascii_lowercase());
                }
            }
        }
    }

    if let Some(text) = read_zip_text_bounded(&mut archive, "quilt.mod.json", MAX_META_BYTES) {
        if let Ok(val) = serde_json::from_str::<Value>(&text) {
            if let Some(id) = val
                .get("quilt_loader")
                .and_then(|q| q.get("id"))
                .and_then(|v| v.as_str())
            {
                let id = id.trim();
                if !id.is_empty() {
                    ids.push(id.to_ascii_lowercase());
                }
            }
        }
    }

    if let Some(toml_text) =
        read_zip_text_bounded(&mut archive, "META-INF/neoforge.mods.toml", MAX_META_BYTES)
            .or_else(|| read_zip_text_bounded(&mut archive, "META-INF/mods.toml", MAX_META_BYTES))
    {
        extract_toml_mod_ids(&toml_text, &mut ids);
    }

    if let Some(text) = read_zip_text_bounded(&mut archive, "mcmod.info", MAX_META_BYTES) {
        if let Ok(val) = serde_json::from_str::<Value>(&text) {
            let arr = val
                .as_array()
                .or_else(|| val.get("modList").and_then(|v| v.as_array()));
            if let Some(list) = arr {
                for item in list {
                    if let Some(id) = item.get("modid").and_then(|v| v.as_str()) {
                        let id = id.trim();
                        if !id.is_empty() {
                            ids.push(id.to_ascii_lowercase());
                        }
                    }
                }
            }
        }
    }

    ids
}

pub fn scan_mod_ids_dir(mods_dir: &str) -> String {
    let dir = Path::new(mods_dir);
    let entries = match fs::read_dir(dir) {
        Ok(rd) => rd,
        Err(_) => return "[]".to_string(),
    };
    let jars: Vec<_> = entries
        .filter_map(|e| e.ok().map(|ent| ent.path()))
        .filter(|p| {
            if !p.is_file() {
                return false;
            }
            let lower = p
                .file_name()
                .and_then(|n| n.to_str())
                .map(|s| s.to_ascii_lowercase())
                .unwrap_or_default();
            lower.ends_with(".jar") || lower.ends_with(".jar.disabled")
        })
        .collect();

    let per_jar: Vec<Vec<String>> = jars.par_iter().map(|p| extract_mod_ids_from_jar(p)).collect();
    let mut set = BTreeSet::new();
    for list in per_jar {
        for id in list {
            set.insert(id);
        }
    }
    let out: Vec<Value> = set.into_iter().map(Value::String).collect();
    serde_json::to_string(&out).unwrap_or_else(|_| "[]".to_string())
}

// -------------------------------------------------------------
// 2. Single-pass Mod Icon Bytes Extractor
// -------------------------------------------------------------

fn pick_icon_from_json_value(icon_val: &Value) -> Option<String> {
    if let Some(s) = icon_val.as_str() {
        let s = s.trim();
        if !s.is_empty() {
            return Some(s.to_string());
        }
    }
    if let Some(map) = icon_val.as_object() {
        let mut best: Option<(u32, String)> = None;
        for (k, v) in map {
            if let Some(s) = v.as_str() {
                let s = s.trim();
                if s.is_empty() {
                    continue;
                }
                let size = k.parse::<u32>().unwrap_or(0);
                if best.as_ref().map(|(b, _)| size >= *b).unwrap_or(true) {
                    best = Some((size, s.to_string()));
                }
            }
        }
        return best.map(|(_, path)| path);
    }
    None
}

pub fn extract_mod_icon_bytes(jar_path: &str) -> Option<Vec<u8>> {
    let file = File::open(jar_path).ok()?;
    let mut archive = ZipArchive::new(BufReader::new(file)).ok()?;
    let mut icon_path: Option<String> = None;

    if let Some(text) = read_zip_text_bounded(&mut archive, "fabric.mod.json", MAX_META_BYTES) {
        if let Ok(val) = serde_json::from_str::<Value>(&text) {
            if let Some(icon) = val.get("icon") {
                icon_path = pick_icon_from_json_value(icon);
            }
        }
    }
    if icon_path.is_none() {
        if let Some(text) = read_zip_text_bounded(&mut archive, "quilt.mod.json", MAX_META_BYTES) {
            if let Ok(val) = serde_json::from_str::<Value>(&text) {
                if let Some(icon) = val
                    .get("quilt_loader")
                    .and_then(|q| q.get("metadata"))
                    .and_then(|m| m.get("icon"))
                {
                    icon_path = pick_icon_from_json_value(icon);
                }
            }
        }
    }
    if icon_path.is_none() {
        if let Some(toml) =
            read_zip_text_bounded(&mut archive, "META-INF/neoforge.mods.toml", MAX_META_BYTES)
                .or_else(|| read_zip_text_bounded(&mut archive, "META-INF/mods.toml", MAX_META_BYTES))
        {
            icon_path = extract_toml_field(&toml, "logoFile");
        }
    }
    if icon_path.is_none() {
        if let Some(text) = read_zip_text_bounded(&mut archive, "mcmod.info", MAX_META_BYTES) {
            if let Ok(val) = serde_json::from_str::<Value>(&text) {
                let first = val
                    .as_array()
                    .and_then(|a| a.first())
                    .or_else(|| val.get("modList").and_then(|v| v.as_array()).and_then(|a| a.first()));
                if let Some(logo) = first.and_then(|o| o.get("logoFile")).and_then(|v| v.as_str()) {
                    let trimmed = logo.trim();
                    if !trimmed.is_empty() {
                        icon_path = Some(trimmed.to_string());
                    }
                }
            }
        }
    }

    if let Some(p) = icon_path {
        let normalized = p.trim_start_matches('/');
        if let Some(bytes) = read_zip_bytes_bounded(&mut archive, normalized, MAX_ICON_BYTES) {
            return Some(bytes);
        }
    }

    for fallback in &["pack.png", "icon.png", "logo.png"] {
        if let Some(bytes) = read_zip_bytes_bounded(&mut archive, fallback, MAX_ICON_BYTES) {
            return Some(bytes);
        }
    }
    None
}

// -------------------------------------------------------------
// 3. Parallel Directory SHA-1 Hasher
// -------------------------------------------------------------

fn sha1_file_hex(path: &Path) -> Option<String> {
    let mut file = File::open(path).ok()?;
    let mut hasher = Sha1::new();
    let mut buf = [0u8; IO_BUF_SIZE];
    loop {
        let n = file.read(&mut buf).ok()?;
        if n == 0 {
            break;
        }
        hasher.update(&buf[..n]);
    }
    Some(hex::encode(hasher.finalize()))
}

pub fn batch_sha1_dir(dir_path: &str, ext: &str) -> String {
    let entries = match fs::read_dir(dir_path) {
        Ok(rd) => rd,
        Err(_) => return "{}".to_string(),
    };
    let ext_disabled = format!("{}.disabled", ext);
    let files: Vec<_> = entries
        .filter_map(|e| e.ok().map(|ent| ent.path()))
        .filter(|p| {
            if !p.is_file() {
                return false;
            }
            let name = match p.file_name().and_then(|n| n.to_str()) {
                Some(n) => n,
                None => return false,
            };
            if ext.is_empty() {
                true
            } else {
                name.ends_with(ext) || name.ends_with(&ext_disabled)
            }
        })
        .collect();

    let hashed: Vec<(String, String)> = files
        .par_iter()
        .filter_map(|p| {
            let hash = sha1_file_hex(p)?;
            let path_str = p.to_str()?.to_string();
            Some((path_str, hash))
        })
        .collect();

    let mut map = Map::new();
    for (k, v) in hashed {
        map.insert(k, Value::String(v));
    }
    serde_json::to_string(&Value::Object(map)).unwrap_or_else(|_| "{}".to_string())
}

// -------------------------------------------------------------
// 4. Streaming SHA-256 Hasher
// -------------------------------------------------------------

pub fn sha256_hex(file_path: &str) -> Option<String> {
    let mut file = File::open(file_path).ok()?;
    let mut hasher = Sha256::new();
    let mut buf = [0u8; IO_BUF_SIZE];
    loop {
        let n = file.read(&mut buf).ok()?;
        if n == 0 {
            break;
        }
        hasher.update(&buf[..n]);
    }
    Some(hex::encode(hasher.finalize()))
}

// -------------------------------------------------------------
// 5. Fast Native Library Archive Extractor (with CRC32 skip)
// -------------------------------------------------------------

fn parse_string_array_json(json: &str) -> Vec<String> {
    if json.trim().is_empty() {
        return Vec::new();
    }
    serde_json::from_str::<Vec<String>>(json).unwrap_or_default()
}

pub fn extract_natives_archive(
    archive_path: &str,
    dest_dir: &str,
    prefix: &str,
    suffix: &str,
    blacklist_json: &str,
    excludes_json: &str,
) -> i32 {
    let dest_root = Path::new(dest_dir);
    if !dest_root.exists() && fs::create_dir_all(dest_root).is_err() {
        return -1;
    }
    let file = match File::open(archive_path) {
        Ok(f) => f,
        Err(_) => return -1,
    };
    let mut archive = match ZipArchive::new(BufReader::new(file)) {
        Ok(a) => a,
        Err(_) => return -1,
    };

    let blacklist = parse_string_array_json(blacklist_json);
    let excludes = parse_string_array_json(excludes_json);
    let mut buf = [0u8; IO_BUF_SIZE];
    let mut processed: i32 = 0;

    for i in 0..archive.len() {
        let mut entry = match archive.by_index(i) {
            Ok(e) => e,
            Err(_) => return -1,
        };
        if entry.is_dir() {
            continue;
        }
        let raw_name = entry.name().to_string();
        if !prefix.is_empty() && !raw_name.starts_with(prefix) {
            continue;
        }
        if !suffix.is_empty() && !raw_name.ends_with(suffix) {
            continue;
        }
        if excludes.iter().any(|ex| !ex.is_empty() && raw_name.starts_with(ex)) {
            continue;
        }

        // Flatten basename safely (matches NativesExtractor.java)
        let normalized = raw_name.replace('\\', "/");
        let file_name = normalized
            .rsplit('/')
            .next()
            .unwrap_or("")
            .trim_start_matches('/');
        if file_name.is_empty() || file_name == "." || file_name == ".." || file_name.contains('\0')
        {
            continue;
        }
        if blacklist.iter().any(|b| b == file_name) {
            continue;
        }

        let target = dest_root.join(file_name);
        let expected_size = entry.size();
        let expected_crc = entry.crc32();

        if target.is_file() {
            if let Ok(meta) = fs::metadata(&target) {
                if meta.len() == expected_size {
                    if let Ok(real_crc) = file_crc32(&target) {
                        if real_crc == expected_crc {
                            processed += 1;
                            continue;
                        }
                    }
                }
            }
        }

        let out_file = match File::create(&target) {
            Ok(f) => f,
            Err(_) => return -1,
        };
        let mut writer = BufWriter::new(out_file);
        loop {
            let n = match entry.read(&mut buf) {
                Ok(n) => n,
                Err(_) => return -1,
            };
            if n == 0 {
                break;
            }
            if writer.write_all(&buf[..n]).is_err() {
                return -1;
            }
        }
        if writer.flush().is_err() {
            return -1;
        }
        processed += 1;
    }

    processed
}

// -------------------------------------------------------------
// 6. Parallel Instance Metadata Loader
// -------------------------------------------------------------

pub fn load_instances_batch(instances_dir: &str) -> String {
    let entries = match fs::read_dir(instances_dir) {
        Ok(rd) => rd,
        Err(_) => return "[]".to_string(),
    };
    let dirs: Vec<_> = entries
        .filter_map(|e| e.ok().map(|ent| ent.path()))
        .filter(|p| p.is_dir() && p.join("mojo_instance.json").is_file())
        .collect();

    let loaded: Vec<Value> = dirs
        .par_iter()
        .filter_map(|dir| {
            let dir_name = dir.file_name()?.to_str()?.to_string();
            let raw = fs::read_to_string(dir.join("mojo_instance.json")).ok()?;
            let mut obj = Map::new();
            obj.insert("dir".to_string(), Value::String(dir_name));
            obj.insert("json".to_string(), Value::String(raw));
            Some(Value::Object(obj))
        })
        .collect();

    serde_json::to_string(&Value::Array(loaded)).unwrap_or_else(|_| "[]".to_string())
}

// -------------------------------------------------------------
// JNI Exports for org.libre.launcher.RustManifestParser
// -------------------------------------------------------------

fn jstr_to_string(env: &mut JNIEnv, s: JString) -> String {
    env.get_string(&s).map(|j| j.into()).unwrap_or_default()
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_scanModIdsDir(
    mut env: JNIEnv,
    _class: JClass,
    mods_dir_path: JString,
) -> jstring {
    let dir = jstr_to_string(&mut env, mods_dir_path);
    let out = scan_mod_ids_dir(&dir);
    env.new_string(out)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_extractModIconBytes(
    mut env: JNIEnv,
    _class: JClass,
    jar_path: JString,
) -> jbyteArray {
    let path = jstr_to_string(&mut env, jar_path);
    match extract_mod_icon_bytes(&path) {
        Some(bytes) => env
            .byte_array_from_slice(&bytes)
            .map(|a| a.into_raw())
            .unwrap_or(std::ptr::null_mut()),
        None => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_batchSha1Dir(
    mut env: JNIEnv,
    _class: JClass,
    dir_path: JString,
    ext: JString,
) -> jstring {
    let dir = jstr_to_string(&mut env, dir_path);
    let ext_s = jstr_to_string(&mut env, ext);
    let out = batch_sha1_dir(&dir, &ext_s);
    env.new_string(out)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_sha256Hex(
    mut env: JNIEnv,
    _class: JClass,
    path: JString,
) -> jstring {
    let p = jstr_to_string(&mut env, path);
    match sha256_hex(&p) {
        Some(hex) => env
            .new_string(hex)
            .map(|s| s.into_raw())
            .unwrap_or(std::ptr::null_mut()),
        None => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_extractNatives(
    mut env: JNIEnv,
    _class: JClass,
    archive_path: JString,
    dest_dir: JString,
    prefix: JString,
    suffix: JString,
    blacklist_json: JString,
    excludes_json: JString,
) -> jint {
    let arch = jstr_to_string(&mut env, archive_path);
    let dest = jstr_to_string(&mut env, dest_dir);
    let pref = jstr_to_string(&mut env, prefix);
    let suff = jstr_to_string(&mut env, suffix);
    let bl = jstr_to_string(&mut env, blacklist_json);
    let ex = jstr_to_string(&mut env, excludes_json);
    extract_natives_archive(&arch, &dest, &pref, &suff, &bl, &ex)
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_loadInstancesBatch(
    mut env: JNIEnv,
    _class: JClass,
    instances_dir_path: JString,
) -> jstring {
    let dir = jstr_to_string(&mut env, instances_dir_path);
    let out = load_instances_batch(&dir);
    env.new_string(out)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

// -------------------------------------------------------------
// Unit Tests
// -------------------------------------------------------------

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::{SystemTime, UNIX_EPOCH};
    use zip::write::SimpleFileOptions;
    use zip::ZipWriter;

    fn make_temp_dir(label: &str) -> std::path::PathBuf {
        let nanos = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap()
            .as_nanos();
        let base = std::env::var("TMPDIR").unwrap_or_else(|_| ".".to_string());
        let dir = std::path::PathBuf::from(base).join(format!("libre_perf_{}_{}", label, nanos));
        fs::create_dir_all(&dir).unwrap();
        dir
    }

    fn write_zip(path: &Path, entries: &[(&str, &[u8])]) {
        let file = File::create(path).unwrap();
        let mut zw = ZipWriter::new(file);
        let opts = SimpleFileOptions::default();
        for (name, data) in entries {
            zw.start_file(*name, opts).unwrap();
            zw.write_all(data).unwrap();
        }
        zw.finish().unwrap();
    }

    #[test]
    fn test_scan_mod_ids_dir_all_loaders_and_skips_deps() {
        let dir = make_temp_dir("mod_ids");
        write_zip(
            &dir.join("a.jar"),
            &[("fabric.mod.json", br#"{"id":"Sodium"}"#)],
        );
        write_zip(
            &dir.join("b.jar.disabled"),
            &[("quilt.mod.json", br#"{"quilt_loader":{"id":"QuiltedAPI"}}"#)],
        );
        write_zip(
            &dir.join("c.jar"),
            &[(
                "META-INF/neoforge.mods.toml",
                br#"
[[mods]]
modId = "Create"
[[dependencies.create]]
modId = "should_ignore_dep"
"#,
            )],
        );
        write_zip(
            &dir.join("d.jar"),
            &[("mcmod.info", br#"[{"modid":"OptiLegacy"}]"#)],
        );

        let raw = scan_mod_ids_dir(dir.to_str().unwrap());
        let ids: Vec<String> = serde_json::from_str(&raw).unwrap();
        assert_eq!(ids, vec!["create", "optilegacy", "quiltedapi", "sodium"]);
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn test_extract_mod_icon_bytes_custom_and_fallback() {
        let dir = make_temp_dir("icons");
        let jar1 = dir.join("custom.jar");
        write_zip(
            &jar1,
            &[
                ("fabric.mod.json", br#"{"id":"x","icon":"assets/x/ICON.png"}"#),
                ("assets/x/icon.png", b"PNGDATA_CASE"),
            ],
        );
        assert_eq!(
            extract_mod_icon_bytes(jar1.to_str().unwrap()),
            Some(b"PNGDATA_CASE".to_vec())
        );

        let jar2 = dir.join("fallback.jar");
        write_zip(&jar2, &[("pack.png", b"PACK_PNG")]);
        assert_eq!(
            extract_mod_icon_bytes(jar2.to_str().unwrap()),
            Some(b"PACK_PNG".to_vec())
        );
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn test_batch_sha1_dir_and_sha256_hex() {
        let dir = make_temp_dir("hashes");
        let f1 = dir.join("one.jar");
        let f2 = dir.join("two.jar.disabled");
        let f3 = dir.join("skip.txt");
        fs::write(&f1, b"abc").unwrap();
        fs::write(&f2, b"hello").unwrap();
        fs::write(&f3, b"ignored").unwrap();

        let map_raw = batch_sha1_dir(dir.to_str().unwrap(), ".jar");
        let map: Map<String, Value> = serde_json::from_str(&map_raw).unwrap();
        assert_eq!(map.len(), 2);
        assert_eq!(
            map.get(f1.to_str().unwrap()).and_then(|v| v.as_str()),
            Some("a9993e364706816aba3e25717850c26c9cd0d89d")
        );
        assert_eq!(
            map.get(f2.to_str().unwrap()).and_then(|v| v.as_str()),
            Some("aaf4c61ddcc5e8a2dabede0f3b482cd9aea9434d")
        );
        assert_eq!(
            sha256_hex(f1.to_str().unwrap()),
            Some("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad".to_string())
        );
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn test_extract_natives_archive_filters_and_crc_skip() {
        let dir = make_temp_dir("natives");
        let zip_path = dir.join("test.aar");
        let out_dir = dir.join("out");
        write_zip(
            &zip_path,
            &[
                ("jni/arm64-v8a/libgood.so", b"GOOD_LIB"),
                ("jni/arm64-v8a/libblocked.so", b"BLOCKED"),
                ("jni/arm64-v8a/exclude_me.so", b"EXCLUDED"),
                ("jni/x86_64/libother.so", b"WRONG_ABI"),
                ("jni/arm64-v8a/readme.txt", b"NOT_SO"),
            ],
        );

        let n1 = extract_natives_archive(
            zip_path.to_str().unwrap(),
            out_dir.to_str().unwrap(),
            "jni/arm64-v8a/",
            ".so",
            r#"["libblocked.so"]"#,
            r#"["jni/arm64-v8a/exclude_"]"#,
        );
        assert_eq!(n1, 1);
        assert_eq!(fs::read(out_dir.join("libgood.so")).unwrap(), b"GOOD_LIB");
        assert!(!out_dir.join("libblocked.so").exists());
        assert!(!out_dir.join("exclude_me.so").exists());
        assert!(!out_dir.join("libother.so").exists());

        // Second run hits CRC32 skip path cleanly
        let n2 = extract_natives_archive(
            zip_path.to_str().unwrap(),
            out_dir.to_str().unwrap(),
            "jni/arm64-v8a/",
            ".so",
            r#"["libblocked.so"]"#,
            r#"["jni/arm64-v8a/exclude_"]"#,
        );
        assert_eq!(n2, 1);
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn test_load_instances_batch() {
        let dir = make_temp_dir("instances");
        fs::create_dir_all(dir.join("inst_a")).unwrap();
        fs::create_dir_all(dir.join("inst_b")).unwrap();
        fs::create_dir_all(dir.join("empty_dir")).unwrap();
        fs::write(dir.join("inst_a/mojo_instance.json"), r#"{"name":"A"}"#).unwrap();
        fs::write(dir.join("inst_b/mojo_instance.json"), r#"{"name":"B"}"#).unwrap();

        let raw = load_instances_batch(dir.to_str().unwrap());
        let arr: Vec<Value> = serde_json::from_str(&raw).unwrap();
        assert_eq!(arr.len(), 2);
        let _ = fs::remove_dir_all(&dir);
    }
}
