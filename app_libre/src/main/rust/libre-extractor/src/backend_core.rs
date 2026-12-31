//! Remaining non-UI backend engines ported to Rust for Libre Launcher:
//! LibrePack export, MultiRT scanning, Vulkan driver scanning, fast ZIP entry reads,
//! BTA JVM classfile heuristics, Forge/NeoForge Maven XML parsing, Fabric/Quilt
//! loader SemVer sorting, Minecraft Wiki cape hash extraction, and fast FS helpers.

use jni::objects::{JClass, JString};
use jni::sys::{jboolean, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use rayon::prelude::*;
use serde_json::{Map, Value};
use std::collections::HashSet;
use std::fs::{self, File};
use std::io::{BufReader, Read, Write};
use std::path::{Path, PathBuf};
use zip::write::SimpleFileOptions;
use zip::{CompressionMethod, ZipArchive, ZipWriter};

const MAX_ENTRY_TEXT_BYTES: u64 = 4 * 1024 * 1024;
const MAX_CLASS_BYTES: u64 = 2 * 1024 * 1024;
const IO_BUF_SIZE: usize = 64 * 1024;

// -------------------------------------------------------------
// 1. Atomic LibrePack Exporter
// -------------------------------------------------------------

fn write_file_to_zip(
    zw: &mut ZipWriter<File>,
    entry_name: &str,
    src_path: &Path,
    opts: SimpleFileOptions,
    buf: &mut [u8],
) -> Result<(), String> {
    zw.start_file(entry_name, opts)
        .map_err(|e| format!("zip start {}: {}", entry_name, e))?;
    let mut f = File::open(src_path).map_err(|e| format!("open {:?}: {}", src_path, e))?;
    loop {
        let n = f
            .read(buf)
            .map_err(|e| format!("read {:?}: {}", src_path, e))?;
        if n == 0 {
            break;
        }
        zw.write_all(&buf[..n])
            .map_err(|e| format!("write {}: {}", entry_name, e))?;
    }
    Ok(())
}

fn pack_dir_recursive(
    zw: &mut ZipWriter<File>,
    dir: &Path,
    prefix: &str,
    canonical_root: &Path,
    visited: &mut HashSet<PathBuf>,
    skip_tmp: &Path,
    skip_out: &Path,
    opts: SimpleFileOptions,
    buf: &mut [u8],
) -> Result<(), String> {
    let entries = match fs::read_dir(dir) {
        Ok(rd) => rd,
        Err(_) => return Ok(()),
    };
    for ent in entries.flatten() {
        let path = ent.path();
        let name = match ent.file_name().into_string() {
            Ok(s) => s,
            Err(_) => continue,
        };
        if prefix == "data/"
            && matches!(
                name.as_str(),
                "saves" | "logs" | "crash-reports" | "mojo_instance.json" | "icon.webp"
            )
        {
            continue;
        }
        let canon = match fs::canonicalize(&path) {
            Ok(c) => c,
            Err(_) => continue,
        };
        if canon == skip_tmp || canon == skip_out {
            continue;
        }
        // Block symlinks escaping canonical game_dir
        if !canon.starts_with(canonical_root) {
            continue;
        }
        let entry_path = format!("{}{}", prefix, name);
        if canon.is_dir() {
            if !visited.insert(canon.clone()) {
                continue; // Cycle guard
            }
            pack_dir_recursive(
                zw,
                &path,
                &format!("{}/", entry_path),
                canonical_root,
                visited,
                skip_tmp,
                skip_out,
                opts,
                buf,
            )?;
        } else if canon.is_file() {
            write_file_to_zip(zw, &entry_path, &canon, opts, buf)?;
        }
    }
    Ok(())
}

pub fn export_librepack(instance_root: &str, game_dir: &str, output_path: &str) -> String {
    if output_path.is_empty() {
        return "Empty output path".to_string();
    }
    let out_file = Path::new(output_path);
    if let Some(parent) = out_file.parent() {
        if !parent.as_os_str().is_empty() && !parent.exists() {
            if let Err(e) = fs::create_dir_all(parent) {
                return format!("Could not create export directory: {}", e);
            }
        }
    }
    let tmp_path = PathBuf::from(format!("{}.tmp", output_path));
    let skip_tmp = fs::canonicalize(&tmp_path).unwrap_or_else(|_| tmp_path.clone());
    let skip_out = fs::canonicalize(out_file).unwrap_or_else(|_| out_file.to_path_buf());

    let res = (|| -> Result<(), String> {
        let f = File::create(&tmp_path).map_err(|e| format!("create tmp: {}", e))?;
        let mut zw = ZipWriter::new(f);
        let opts = SimpleFileOptions::default().compression_method(CompressionMethod::Deflated);
        let mut buf = vec![0u8; IO_BUF_SIZE];

        if !instance_root.is_empty() {
            let root = Path::new(instance_root);
            let meta = root.join("mojo_instance.json");
            if meta.is_file() {
                write_file_to_zip(&mut zw, "instance.json", &meta, opts, &mut buf)?;
            }
            let icon = root.join("icon.webp");
            if icon.is_file() {
                write_file_to_zip(&mut zw, "icon.webp", &icon, opts, &mut buf)?;
            }
        }

        if !game_dir.is_empty() {
            let gdir = Path::new(game_dir);
            if gdir.is_dir() {
                let canon_root =
                    fs::canonicalize(gdir).map_err(|e| format!("canonicalize gameDir: {}", e))?;
                let mut visited = HashSet::new();
                visited.insert(canon_root.clone());
                pack_dir_recursive(
                    &mut zw,
                    gdir,
                    "data/",
                    &canon_root,
                    &mut visited,
                    &skip_tmp,
                    &skip_out,
                    opts,
                    &mut buf,
                )?;
            }
        }

        zw.finish().map_err(|e| format!("finish zip: {}", e))?;
        Ok(())
    })();

    if let Err(err) = res {
        let _ = fs::remove_file(&tmp_path);
        return err;
    }

    if let Err(e) = fs::rename(&tmp_path, out_file) {
        let _ = fs::remove_file(out_file);
        if let Err(e2) = fs::rename(&tmp_path, out_file) {
            let _ = fs::remove_file(&tmp_path);
            return format!("Could not finalize export file: {} / {}", e, e2);
        }
    }
    String::new()
}

// -------------------------------------------------------------
// 2. MultiRT Runtime Scanner
// -------------------------------------------------------------

fn extract_quoted_prop(content: &str, key_prefix: &str) -> Option<String> {
    let idx = content.find(key_prefix)?;
    let rest = &content[idx + key_prefix.len()..];
    let end = rest.find('"')?;
    Some(rest[..end].to_string())
}

fn parse_java_major(version: &str) -> i32 {
    let parts: Vec<&str> = version.split(&['.', '-', '+'][..]).collect();
    if let Some(first) = parts.first() {
        if *first == "1" && parts.len() > 1 {
            return parts[1].parse::<i32>().unwrap_or(0);
        }
        return first.parse::<i32>().unwrap_or(0);
    }
    0
}

fn is_runtime_dir_valid(home: &Path, java_version: i32) -> bool {
    if !home.is_dir() {
        return false;
    }
    let has_rt_jar = |p: PathBuf| fs::metadata(p).map(|m| m.len() > 0).unwrap_or(false);
    if java_version <= 8 && java_version > 0 {
        has_rt_jar(home.join("lib/rt.jar")) || has_rt_jar(home.join("jre/lib/rt.jar"))
    } else {
        has_rt_jar(home.join("lib/modules"))
            || has_rt_jar(home.join("lib/rt.jar"))
            || has_rt_jar(home.join("jre/lib/rt.jar"))
    }
}

fn read_runtime_obj(runtimes_dir: &Path, name: &str) -> Value {
    let home = runtimes_dir.join(name);
    let release = home.join("release");
    let mut obj = Map::new();
    obj.insert("name".to_string(), Value::String(name.to_string()));
    if let Ok(content) = fs::read_to_string(&release) {
        if let (Some(jv), Some(arch)) = (
            extract_quoted_prop(&content, "JAVA_VERSION=\""),
            extract_quoted_prop(&content, "OS_ARCH=\""),
        ) {
            let major = parse_java_major(&jv);
            let valid = is_runtime_dir_valid(&home, major);
            obj.insert("versionString".to_string(), Value::String(jv));
            obj.insert("arch".to_string(), Value::String(arch));
            obj.insert("javaVersion".to_string(), Value::Number(major.into()));
            obj.insert("valid".to_string(), Value::Bool(valid));
            return Value::Object(obj);
        }
    }
    obj.insert("valid".to_string(), Value::Bool(false));
    Value::Object(obj)
}

pub fn read_runtime_json(runtimes_dir: &str, name: &str) -> String {
    read_runtime_obj(Path::new(runtimes_dir), name).to_string()
}

pub fn scan_runtimes_json(runtimes_dir: &str) -> String {
    let dir = Path::new(runtimes_dir);
    let entries = match fs::read_dir(dir) {
        Ok(rd) => rd,
        Err(_) => return "[]".to_string(),
    };
    let names: Vec<String> = entries
        .filter_map(|e| e.ok()?.file_name().into_string().ok())
        .collect();
    let list: Vec<Value> = names
        .par_iter()
        .map(|name| read_runtime_obj(dir, name))
        .collect();
    serde_json::to_string(&Value::Array(list)).unwrap_or_else(|_| "[]".to_string())
}

// -------------------------------------------------------------
// 3. Vulkan Driver Scanner & O(1) ZIP Entry Reader
// -------------------------------------------------------------

pub fn scan_vulkan_drivers_json(packages_dir: &str) -> String {
    let entries = match fs::read_dir(packages_dir) {
        Ok(rd) => rd,
        Err(_) => return "[]".to_string(),
    };
    let dirs: Vec<PathBuf> = entries
        .filter_map(|e| Some(e.ok()?.path()))
        .filter(|p| p.is_dir() && p.join("meta.json").is_file())
        .collect();
    let list: Vec<Value> = dirs
        .par_iter()
        .filter_map(|dir| {
            let name = dir.file_name()?.to_str()?.to_string();
            let raw = fs::read_to_string(dir.join("meta.json")).ok()?;
            let mut obj = Map::new();
            obj.insert("dir".to_string(), Value::String(name));
            obj.insert("json".to_string(), Value::String(raw));
            Some(Value::Object(obj))
        })
        .collect();
    serde_json::to_string(&Value::Array(list)).unwrap_or_else(|_| "[]".to_string())
}

pub fn read_zip_entry_text(zip_path: &str, entry_name: &str) -> Option<String> {
    let file = File::open(zip_path).ok()?;
    let mut archive = ZipArchive::new(BufReader::new(file)).ok()?;
    let entry = archive.by_name(entry_name).ok()?;
    if entry.is_dir() || entry.size() > MAX_ENTRY_TEXT_BYTES {
        return None;
    }
    let mut out = String::new();
    entry.take(MAX_ENTRY_TEXT_BYTES).read_to_string(&mut out).ok()?;
    Some(out)
}

// -------------------------------------------------------------
// 4. BTA Heuristics (Pure-Rust JVM Classfile Reader)
// -------------------------------------------------------------

fn read_u16_be(data: &[u8], pos: &mut usize) -> Option<u16> {
    let end = pos.checked_add(2)?;
    let slice = data.get(*pos..end)?;
    *pos = end;
    Some(u16::from_be_bytes([slice[0], slice[1]]))
}

fn read_u32_be(data: &[u8], pos: &mut usize) -> Option<u32> {
    let end = pos.checked_add(4)?;
    let slice = data.get(*pos..end)?;
    *pos = end;
    Some(u32::from_be_bytes([slice[0], slice[1], slice[2], slice[3]]))
}

fn read_class_major(data: &[u8]) -> Option<u16> {
    if data.len() < 8 {
        return None;
    }
    let magic = u32::from_be_bytes([data[0], data[1], data[2], data[3]]);
    if magic != 0xCAFE_BABE {
        return None;
    }
    Some(u16::from_be_bytes([data[6], data[7]]))
}

#[derive(Clone)]
enum CpEntry {
    Empty,
    Utf8(String),
    Int(i32),
    Float(f32),
    Long(i64),
    Double(f64),
    StrRef(usize),
}

fn read_constant_fields(data: &[u8]) -> Option<(Option<i32>, Option<i32>, Option<i32>)> {
    let mut pos = 0usize;
    if read_u32_be(data, &mut pos)? != 0xCAFE_BABE {
        return None;
    }
    let _minor = read_u16_be(data, &mut pos)?;
    let _major = read_u16_be(data, &mut pos)?;
    let cp_count = read_u16_be(data, &mut pos)? as usize;
    let mut cp = vec![CpEntry::Empty; cp_count];

    let mut i = 1usize;
    while i < cp_count {
        let tag = *data.get(pos)?;
        pos += 1;
        match tag {
            1 => {
                // CONSTANT_Utf8
                let len = read_u16_be(data, &mut pos)? as usize;
                let end = pos.checked_add(len)?;
                let s = std::str::from_utf8(data.get(pos..end)?).unwrap_or("").to_string();
                pos = end;
                cp[i] = CpEntry::Utf8(s);
            }
            3 => {
                let v = read_u32_be(data, &mut pos)? as i32;
                cp[i] = CpEntry::Int(v);
            }
            4 => {
                let v = f32::from_bits(read_u32_be(data, &mut pos)?);
                cp[i] = CpEntry::Float(v);
            }
            5 => {
                let hi = read_u32_be(data, &mut pos)? as u64;
                let lo = read_u32_be(data, &mut pos)? as u64;
                cp[i] = CpEntry::Long(((hi << 32) | lo) as i64);
                i += 1; // Long occupies 2 slots
            }
            6 => {
                let hi = read_u32_be(data, &mut pos)? as u64;
                let lo = read_u32_be(data, &mut pos)? as u64;
                cp[i] = CpEntry::Double(f64::from_bits((hi << 32) | lo));
                i += 1; // Double occupies 2 slots
            }
            7 | 16 | 19 | 20 => {
                // Class / MethodType / Module / Package
                pos = pos.checked_add(2)?;
            }
            8 => {
                // String
                let idx = read_u16_be(data, &mut pos)? as usize;
                cp[i] = CpEntry::StrRef(idx);
            }
            9 | 10 | 11 | 12 | 17 | 18 => {
                // Fieldref / Methodref / InterfaceMethodref / NameAndType / Dynamic / InvokeDynamic
                pos = pos.checked_add(4)?;
            }
            15 => {
                // MethodHandle
                pos = pos.checked_add(3)?;
            }
            _ => return None,
        }
        i += 1;
    }

    // access_flags, this_class, super_class
    pos = pos.checked_add(6)?;
    let interfaces_count = read_u16_be(data, &mut pos)? as usize;
    pos = pos.checked_add(interfaces_count.checked_mul(2)?)?;

    let fields_count = read_u16_be(data, &mut pos)? as usize;
    let mut major = None;
    let mut minor = None;
    let mut rev = None;

    for _ in 0..fields_count {
        let _access = read_u16_be(data, &mut pos)?;
        let name_idx = read_u16_be(data, &mut pos)? as usize;
        let _desc_idx = read_u16_be(data, &mut pos)?;
        let attrs_count = read_u16_be(data, &mut pos)? as usize;

        let field_name = match cp.get(name_idx) {
            Some(CpEntry::Utf8(s)) => s.as_str(),
            _ => "",
        };

        let mut const_int: Option<i32> = None;
        for _ in 0..attrs_count {
            let attr_name_idx = read_u16_be(data, &mut pos)? as usize;
            let attr_len = read_u32_be(data, &mut pos)? as usize;
            let attr_start = pos;
            let attr_end = pos.checked_add(attr_len)?;
            if attr_end > data.len() {
                return None;
            }
            let attr_name = match cp.get(attr_name_idx) {
                Some(CpEntry::Utf8(s)) => s.as_str(),
                _ => "",
            };
            if attr_name == "ConstantValue" && attr_len == 2 {
                let mut ap = attr_start;
                let cv_idx = read_u16_be(data, &mut ap)? as usize;
                const_int = match cp.get(cv_idx) {
                    Some(CpEntry::Int(v)) => Some(*v),
                    Some(CpEntry::Float(v)) => Some(*v as i32),
                    Some(CpEntry::Long(v)) => Some(*v as i32),
                    Some(CpEntry::Double(v)) => Some(*v as i32),
                    Some(CpEntry::StrRef(sidx)) => match cp.get(*sidx) {
                        Some(CpEntry::Utf8(s)) => s.parse::<i32>().ok(),
                        _ => None,
                    },
                    _ => None,
                };
            }
            pos = attr_end;
        }

        match field_name {
            "VERSION_MAJOR" => major = const_int,
            "VERSION_MINOR" => minor = const_int,
            "VERSION_REVISION" => rev = const_int,
            _ => {}
        }
    }

    Some((major, minor, rev))
}

fn read_zip_bytes_exact<R: Read + std::io::Seek>(
    archive: &mut ZipArchive<R>,
    name: &str,
) -> Option<Vec<u8>> {
    let entry = archive.by_name(name).ok()?;
    if entry.is_dir() || entry.size() > MAX_CLASS_BYTES {
        return None;
    }
    let mut out = Vec::with_capacity(entry.size() as usize);
    entry.take(MAX_CLASS_BYTES).read_to_end(&mut out).ok()?;
    Some(out)
}

pub fn detect_bta_heuristics_json(jar_path: &str) -> String {
    let file = match File::open(jar_path) {
        Ok(f) => f,
        Err(_) => return "{}".to_string(),
    };
    let mut archive = match ZipArchive::new(BufReader::new(file)) {
        Ok(a) => a,
        Err(_) => return "{}".to_string(),
    };

    let mut obj = Map::new();
    if let Some(mc_bytes) = read_zip_bytes_exact(&mut archive, "net/minecraft/client/Minecraft.class")
    {
        if let Some(major) = read_class_major(&mc_bytes) {
            let vm_major = (major as i32).saturating_sub(44);
            obj.insert("runtimeMajorVersion".to_string(), Value::Number(vm_major.into()));
        }
    }
    if let Some(ver_bytes) = read_zip_bytes_exact(&mut archive, "org/lwjgl/Version.class") {
        if let Some((Some(maj), Some(min), Some(rev))) = read_constant_fields(&ver_bytes) {
            if maj >= 0 && min >= 0 && rev >= 0 {
                obj.insert(
                    "lwjglVersion".to_string(),
                    Value::String(format!("{}.{}.{}", maj, min, rev)),
                );
            }
        }
    }
    serde_json::to_string(&Value::Object(obj)).unwrap_or_else(|_| "{}".to_string())
}

// -------------------------------------------------------------
// 5. Forge/NeoForge Maven Metadata XML Parser
// -------------------------------------------------------------

pub fn parse_forgelike_maven_xml_json(xml: &str) -> String {
    let mut versions = Vec::new();
    let mut rest = xml;
    while let Some(start) = rest.find("<version>") {
        let after = &rest[start + "<version>".len()..];
        if let Some(end) = after.find("</version>") {
            let ver = after[..end].trim();
            if !ver.is_empty() {
                versions.push(Value::String(ver.to_string()));
            }
            rest = &after[end + "</version>".len()..];
        } else {
            break;
        }
    }
    serde_json::to_string(&Value::Array(versions)).unwrap_or_else(|_| "[]".to_string())
}

// -------------------------------------------------------------
// 6. Fabric/Quilt Loader Version Parser & SemVer Desc Sort
// -------------------------------------------------------------

fn parse_leading_digits(s: &str) -> u64 {
    let mut acc = 0u64;
    let mut found = false;
    for b in s.bytes() {
        if b.is_ascii_digit() {
            acc = acc.saturating_mul(10).saturating_add((b - b'0') as u64);
            found = true;
        }
    }
    if found { acc } else { 0 }
}

fn cmp_semver_desc(v1: &str, v2: &str) -> std::cmp::Ordering {
    let (core1, pre1) = match v1.split_once('-') {
        Some((a, b)) => (a, Some(b)),
        None => (v1, None),
    };
    let (core2, pre2) = match v2.split_once('-') {
        Some((a, b)) => (a, Some(b)),
        None => (v2, None),
    };
    let p1: Vec<&str> = core1.split('.').collect();
    let p2: Vec<&str> = core2.split('.').collect();
    let len = p1.len().max(p2.len());
    for i in 0..len {
        let n1 = p1.get(i).map(|s| parse_leading_digits(s)).unwrap_or(0);
        let n2 = p2.get(i).map(|s| parse_leading_digits(s)).unwrap_or(0);
        if n1 != n2 {
            return n2.cmp(&n1);
        }
    }
    match (pre1, pre2) {
        (None, Some(_)) => std::cmp::Ordering::Less,
        (Some(_), None) => std::cmp::Ordering::Greater,
        (Some(a), Some(b)) => b.to_ascii_lowercase().cmp(&a.to_ascii_lowercase()),
        (None, None) => std::cmp::Ordering::Equal,
    }
}

pub fn parse_fabric_loader_versions_json(raw_json: &str) -> String {
    let arr: Vec<Value> = match serde_json::from_str(raw_json) {
        Ok(v) => v,
        Err(_) => return "[]".to_string(),
    };
    let mut items: Vec<(String, bool)> = arr
        .iter()
        .filter_map(|el| {
            let loader = el.get("loader")?;
            let ver = loader.get("version")?.as_str()?.to_string();
            let stable = match loader.get("stable").and_then(|s| s.as_bool()) {
                Some(b) => b,
                None => !ver.contains("beta"),
            };
            Some((ver, stable))
        })
        .collect();
    items.sort_by(|a, b| cmp_semver_desc(&a.0, &b.0));

    let out: Vec<Value> = items
        .into_iter()
        .map(|(version, stable)| {
            let mut o = Map::new();
            o.insert("version".to_string(), Value::String(version));
            o.insert("stable".to_string(), Value::Bool(stable));
            Value::Object(o)
        })
        .collect();
    serde_json::to_string(&Value::Array(out)).unwrap_or_else(|_| "[]".to_string())
}

// -------------------------------------------------------------
// 7. Minecraft Wiki Cape Texture Hash Extractor
// -------------------------------------------------------------

fn is_hex_byte(b: u8) -> bool {
    b.is_ascii_hexdigit()
}

fn find_first_sha256_hash(text: &str) -> Option<&str> {
    let bytes = text.as_bytes();
    if bytes.len() < 64 {
        return None;
    }
    let mut i = 0usize;
    while i + 64 <= bytes.len() {
        let prev_ok = i == 0 || !is_hex_byte(bytes[i - 1]);
        if prev_ok && bytes[i..i + 64].iter().all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(b))
        {
            let next_ok = i + 64 == bytes.len() || !is_hex_byte(bytes[i + 64]);
            if next_ok {
                return std::str::from_utf8(&bytes[i..i + 64]).ok();
            }
        }
        i += 1;
    }
    None
}

pub fn extract_wiki_cape_hashes_json(pages_json: &str) -> String {
    let pages: Vec<Value> = match serde_json::from_str(pages_json) {
        Ok(v) => v,
        Err(_) => return "[]".to_string(),
    };
    let mut out = Vec::new();
    for page in &pages {
        let name = match page.get("title").and_then(|v| v.as_str()) {
            Some(t) => t,
            None => continue,
        };
        let content = page
            .get("revisions")
            .and_then(|r| r.as_array())
            .and_then(|a| a.first())
            .and_then(|rev| rev.get("slots"))
            .and_then(|s| s.get("main"))
            .and_then(|m| m.get("content"))
            .and_then(|c| c.as_str());
        if let Some(text) = content {
            if let Some(hash) = find_first_sha256_hash(text) {
                let mut o = Map::new();
                o.insert("name".to_string(), Value::String(name.to_string()));
                o.insert("hash".to_string(), Value::String(hash.to_string()));
                out.push(Value::Object(o));
            }
        }
    }
    serde_json::to_string(&Value::Array(out)).unwrap_or_else(|_| "[]".to_string())
}

// -------------------------------------------------------------
// 8. Fast Filesystem Helpers
// -------------------------------------------------------------

pub fn delete_path_fast(path: &str) -> bool {
    let p = Path::new(path);
    if !p.exists() {
        return true;
    }
    if p.is_dir() {
        fs::remove_dir_all(p).is_ok()
    } else {
        fs::remove_file(p).is_ok()
    }
}

pub fn escape_file_name(name: &str) -> String {
    name.trim()
        .chars()
        .map(|c| match c {
            '\\' | '/' | ':' | '*' | '?' | '"' | '<' | '>' | '|' | ' ' | '\t' | '\n' => '_',
            other => other,
        })
        .collect()
}

// -------------------------------------------------------------
// JNI Exports for org.libre.launcher.RustManifestParser
// -------------------------------------------------------------

fn jstr(env: &mut JNIEnv, s: JString) -> String {
    env.get_string(&s).map(|j| j.into()).unwrap_or_default()
}

fn to_jstring(env: &mut JNIEnv, s: String) -> jstring {
    env.new_string(s)
        .map(|j| j.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_exportLibrepack(
    mut env: JNIEnv,
    _class: JClass,
    instance_root: JString,
    game_dir: JString,
    output_path: JString,
) -> jstring {
    let ir = jstr(&mut env, instance_root);
    let gd = jstr(&mut env, game_dir);
    let op = jstr(&mut env, output_path);
    let out = export_librepack(&ir, &gd, &op);
    to_jstring(&mut env, out)
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_scanRuntimesJson(
    mut env: JNIEnv,
    _class: JClass,
    runtimes_dir: JString,
) -> jstring {
    let d = jstr(&mut env, runtimes_dir);
    to_jstring(&mut env, scan_runtimes_json(&d))
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_readRuntimeJson(
    mut env: JNIEnv,
    _class: JClass,
    runtimes_dir: JString,
    name: JString,
) -> jstring {
    let d = jstr(&mut env, runtimes_dir);
    let n = jstr(&mut env, name);
    to_jstring(&mut env, read_runtime_json(&d, &n))
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_scanVulkanDriversJson(
    mut env: JNIEnv,
    _class: JClass,
    packages_dir: JString,
) -> jstring {
    let d = jstr(&mut env, packages_dir);
    to_jstring(&mut env, scan_vulkan_drivers_json(&d))
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_readZipEntryText(
    mut env: JNIEnv,
    _class: JClass,
    zip_path: JString,
    entry_name: JString,
) -> jstring {
    let zp = jstr(&mut env, zip_path);
    let en = jstr(&mut env, entry_name);
    match read_zip_entry_text(&zp, &en) {
        Some(text) => to_jstring(&mut env, text),
        None => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_detectBtaHeuristicsJson(
    mut env: JNIEnv,
    _class: JClass,
    jar_path: JString,
) -> jstring {
    let jp = jstr(&mut env, jar_path);
    to_jstring(&mut env, detect_bta_heuristics_json(&jp))
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_parseForgelikeMavenXmlJson(
    mut env: JNIEnv,
    _class: JClass,
    xml: JString,
) -> jstring {
    let x = jstr(&mut env, xml);
    to_jstring(&mut env, parse_forgelike_maven_xml_json(&x))
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_parseFabricLoaderVersionsJson(
    mut env: JNIEnv,
    _class: JClass,
    raw_json: JString,
) -> jstring {
    let j = jstr(&mut env, raw_json);
    to_jstring(&mut env, parse_fabric_loader_versions_json(&j))
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_extractWikiCapeHashesJson(
    mut env: JNIEnv,
    _class: JClass,
    pages_json: JString,
) -> jstring {
    let p = jstr(&mut env, pages_json);
    to_jstring(&mut env, extract_wiki_cape_hashes_json(&p))
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_deletePathFast(
    mut env: JNIEnv,
    _class: JClass,
    path: JString,
) -> jboolean {
    let p = jstr(&mut env, path);
    if delete_path_fast(&p) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_escapeFileName(
    mut env: JNIEnv,
    _class: JClass,
    name: JString,
) -> jstring {
    let n = jstr(&mut env, name);
    to_jstring(&mut env, escape_file_name(&n))
}

// -------------------------------------------------------------
// Unit Tests
// -------------------------------------------------------------

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::{SystemTime, UNIX_EPOCH};

    fn make_temp_dir(label: &str) -> PathBuf {
        let nanos = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap()
            .as_nanos();
        let base = std::env::var("TMPDIR").unwrap_or_else(|_| ".".to_string());
        let dir = PathBuf::from(base).join(format!("libre_backend_{}_{}", label, nanos));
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

    fn build_synthetic_version_class(major: i32, minor: i32, rev: i32) -> Vec<u8> {
        // Minimal JVM classfile with ConstantValue fields VERSION_MAJOR/MINOR/REVISION
        let mut b = Vec::new();
        b.extend_from_slice(&0xCAFE_BABEu32.to_be_bytes());
        b.extend_from_slice(&0u16.to_be_bytes()); // minor
        b.extend_from_slice(&52u16.to_be_bytes()); // major (Java 8)
        // CP entries (1..=8):
        // 1: Utf8 "VERSION_MAJOR"
        // 2: Utf8 "VERSION_MINOR"
        // 3: Utf8 "VERSION_REVISION"
        // 4: Utf8 "ConstantValue"
        // 5: Utf8 "I"
        // 6: Integer major
        // 7: Integer minor
        // 8: Integer rev
        b.extend_from_slice(&9u16.to_be_bytes()); // cp_count
        for s in ["VERSION_MAJOR", "VERSION_MINOR", "VERSION_REVISION", "ConstantValue", "I"] {
            b.push(1);
            b.extend_from_slice(&(s.len() as u16).to_be_bytes());
            b.extend_from_slice(s.as_bytes());
        }
        for v in [major, minor, rev] {
            b.push(3);
            b.extend_from_slice(&(v as u32).to_be_bytes());
        }
        // access_flags, this_class, super_class, interfaces_count
        b.extend_from_slice(&[0u8; 8]);
        // 3 fields
        b.extend_from_slice(&3u16.to_be_bytes());
        for (name_idx, cv_idx) in [(1u16, 6u16), (2u16, 7u16), (3u16, 8u16)] {
            b.extend_from_slice(&0x0019u16.to_be_bytes()); // public static final
            b.extend_from_slice(&name_idx.to_be_bytes());
            b.extend_from_slice(&5u16.to_be_bytes()); // "I"
            b.extend_from_slice(&1u16.to_be_bytes()); // 1 attribute
            b.extend_from_slice(&4u16.to_be_bytes()); // "ConstantValue"
            b.extend_from_slice(&2u32.to_be_bytes()); // attr_len
            b.extend_from_slice(&cv_idx.to_be_bytes());
        }
        b
    }

    #[test]
    fn test_export_librepack_atomic_and_excludes() {
        let dir = make_temp_dir("librepack");
        let inst = dir.join("inst");
        let game = dir.join("game");
        fs::create_dir_all(game.join("mods")).unwrap();
        fs::create_dir_all(game.join("saves/world1")).unwrap();
        fs::create_dir_all(game.join("logs")).unwrap();
        fs::write(inst.join("mojo_instance.json"), r#"{"name":"Test"}"#).ok();
        fs::create_dir_all(&inst).unwrap();
        fs::write(inst.join("mojo_instance.json"), r#"{"name":"Test"}"#).unwrap();
        fs::write(inst.join("icon.webp"), b"WEBP").unwrap();
        fs::write(game.join("mods/sodium.jar"), b"JAR").unwrap();
        fs::write(game.join("saves/world1/level.dat"), b"SAVE").unwrap();
        fs::write(game.join("logs/latest.log"), b"LOG").unwrap();

        let out = dir.join("out.librepack");
        let err = export_librepack(
            inst.to_str().unwrap(),
            game.to_str().unwrap(),
            out.to_str().unwrap(),
        );
        assert_eq!(err, "");
        assert!(out.is_file());
        assert!(!PathBuf::from(format!("{}.tmp", out.display())).exists());

        let mut z = ZipArchive::new(File::open(&out).unwrap()).unwrap();
        assert!(z.by_name("instance.json").is_ok());
        assert!(z.by_name("icon.webp").is_ok());
        assert!(z.by_name("data/mods/sodium.jar").is_ok());
        assert!(z.by_name("data/saves/world1/level.dat").is_err());
        assert!(z.by_name("data/logs/latest.log").is_err());
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn test_scan_runtimes_and_validity() {
        let dir = make_temp_dir("runtimes");
        let rt8 = dir.join("Internal-8");
        let rt21 = dir.join("Internal-21");
        fs::create_dir_all(rt8.join("lib")).unwrap();
        fs::create_dir_all(rt21.join("lib")).unwrap();
        fs::write(rt8.join("release"), "JAVA_VERSION=\"1.8.0_402\"\nOS_ARCH=\"aarch64\"\n").unwrap();
        fs::write(rt8.join("lib/rt.jar"), b"RT").unwrap();
        fs::write(rt21.join("release"), "JAVA_VERSION=\"21.0.5\"\nOS_ARCH=\"aarch64\"\n").unwrap();
        fs::write(rt21.join("lib/modules"), b"MODS").unwrap();

        let raw = scan_runtimes_json(dir.to_str().unwrap());
        let arr: Vec<Value> = serde_json::from_str(&raw).unwrap();
        assert_eq!(arr.len(), 2);
        let j21 = arr.iter().find(|v| v["name"] == "Internal-21").unwrap();
        assert_eq!(j21["javaVersion"], 21);
        assert_eq!(j21["valid"], true);
        let j8 = arr.iter().find(|v| v["name"] == "Internal-8").unwrap();
        assert_eq!(j8["javaVersion"], 8);
        assert_eq!(j8["valid"], true);
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn test_scan_vulkan_drivers_and_zip_entry() {
        let dir = make_temp_dir("vulkan");
        fs::create_dir_all(dir.join("abc123")).unwrap();
        fs::write(dir.join("abc123/meta.json"), r#"{"name":"Turnip"}"#).unwrap();
        let arr: Vec<Value> =
            serde_json::from_str(&scan_vulkan_drivers_json(dir.to_str().unwrap())).unwrap();
        assert_eq!(arr.len(), 1);
        assert_eq!(arr[0]["dir"], "abc123");

        let zip_path = dir.join("driver.zip");
        write_zip(&zip_path, &[("meta.json", br#"{"name":"T"}"#)]);
        assert_eq!(
            read_zip_entry_text(zip_path.to_str().unwrap(), "meta.json").as_deref(),
            Some(r#"{"name":"T"}"#)
        );
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn test_detect_bta_heuristics() {
        let dir = make_temp_dir("bta");
        let jar = dir.join("bta.jar");
        let mc_cls = [0xCA, 0xFE, 0xBA, 0xBE, 0x00, 0x00, 0x00, 61u8]; // Java 17
        let ver_cls = build_synthetic_version_class(3, 3, 3);
        write_zip(
            &jar,
            &[
                ("net/minecraft/client/Minecraft.class", &mc_cls),
                ("org/lwjgl/Version.class", &ver_cls),
            ],
        );
        let v: Value =
            serde_json::from_str(&detect_bta_heuristics_json(jar.to_str().unwrap())).unwrap();
        assert_eq!(v["runtimeMajorVersion"], 17);
        assert_eq!(v["lwjglVersion"], "3.3.3");
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn test_xml_semver_capes_and_fs_helpers() {
        let xml = "<metadata><versions><version>1.20.1-47.2.0</version><version>1.21-51.0.0</version></versions></metadata>";
        let vers: Vec<String> = serde_json::from_str(&parse_forgelike_maven_xml_json(xml)).unwrap();
        assert_eq!(vers, vec!["1.20.1-47.2.0", "1.21-51.0.0"]);

        let fab_raw = r#"[
            {"loader":{"version":"0.15.0","stable":true}},
            {"loader":{"version":"0.16.0-beta.1"}},
            {"loader":{"version":"0.16.0","stable":true}}
        ]"#;
        let fab: Vec<Value> =
            serde_json::from_str(&parse_fabric_loader_versions_json(fab_raw)).unwrap();
        assert_eq!(fab[0]["version"], "0.16.0");
        assert_eq!(fab[1]["version"], "0.16.0-beta.1");
        assert_eq!(fab[1]["stable"], false);
        assert_eq!(fab[2]["version"], "0.15.0");

        let hash = "2340c0e03dd24a11b15a8b33c2a7e9e32abb2051b2481d0ba7defd635ca7a933";
        let wiki = format!(
            r#"[{{"title":"Migrator Cape","revisions":[{{"slots":{{"main":{{"content":"texture = {}"}}}}}}]}}]"#,
            hash
        );
        let capes: Vec<Value> =
            serde_json::from_str(&extract_wiki_cape_hashes_json(&wiki)).unwrap();
        assert_eq!(capes.len(), 1);
        assert_eq!(capes[0]["hash"], hash);

        assert_eq!(escape_file_name(" My:Pack/v1*? "), "My_Pack_v1__");

        let dir = make_temp_dir("del");
        fs::write(dir.join("x"), b"1").unwrap();
        assert!(delete_path_fast(dir.to_str().unwrap()));
        assert!(!dir.exists());
    }
}
