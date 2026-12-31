pub mod home_tiles;
pub mod perf_core;
pub mod backend_core;
pub mod formatters;
pub mod options;
pub mod hashes;
pub mod world;
pub mod jre_select;
pub mod render_env;
pub mod modrinth;
pub mod mrpack_export;
pub mod soc_utils;
pub mod markdown;
pub mod cursor;
pub mod mod_meta;
pub mod curseforge;
pub mod mrpack;
mod launch_args;
pub mod manifest;
pub mod verifier;
pub mod controls;

use jni::objects::{JClass, JString};
use jni::sys::jint;
use jni::JNIEnv;
use rayon::prelude::*;
use std::fs::{self, File};
use std::io::{self, BufWriter, Read, Write};
use std::path::{Component, Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicI32, AtomicU64, Ordering};
use zip::ZipArchive;

const MAX_EXTRACTED_BYTES: u64 = 2 * 1024 * 1024 * 1024; // 2 GiB zip-bomb guard
const S_IFMT: u32 = 0o170000;
const S_IFLNK: u32 = 0o120000;
pub const ERR_UNSAFE_PATH: i32 = -10;
pub const ERR_ZIP_BOMB: i32 = -11;

pub fn safe_join(dest_root: &Path, entry_name: &str) -> Option<PathBuf> {
    if entry_name.is_empty() || entry_name.contains('\0') {
        return None;
    }
    let normalized = entry_name.replace('\\', "/");
    if normalized.starts_with('/') {
        return None;
    }
    let mut out = dest_root.to_path_buf();
    let mut has_normal = false;
    for comp in Path::new(&normalized).components() {
        match comp {
            Component::Normal(p) => {
                out.push(p);
                has_normal = true;
            }
            Component::CurDir => {}
            _ => return None, // Block Zip-Slip (.., root, prefix)
        }
    }
    if has_normal {
        Some(out)
    } else {
        None
    }
}

fn copy_bounded<R: Read, W: Write>(
    reader: &mut R,
    writer: &mut W,
    total_written: &AtomicU64,
    abort: &AtomicBool,
    security_code: &AtomicI32,
    limit: u64,
) -> io::Result<()> {
    let mut buf = [0u8; 64 * 1024];
    loop {
        if abort.load(Ordering::Relaxed) {
            return Err(io::Error::new(io::ErrorKind::Interrupted, "Extraction aborted"));
        }
        let n = reader.read(&mut buf)?;
        if n == 0 {
            break;
        }
        let prev = total_written.fetch_add(n as u64, Ordering::Relaxed);
        if prev.saturating_add(n as u64) > limit {
            let _ = security_code.compare_exchange(
                0,
                ERR_ZIP_BOMB,
                Ordering::Relaxed,
                Ordering::Relaxed,
            );
            abort.store(true, Ordering::Relaxed);
            return Err(io::Error::new(
                io::ErrorKind::InvalidData,
                "Archive exceeds extraction byte budget",
            ));
        }
        writer.write_all(&buf[..n])?;
    }
    writer.flush()
}

pub fn extract_zip_filtered(zip_str: &str, prefix: &str, dest_str: &str) -> i32 {
    let dest_root = PathBuf::from(dest_str);
    if fs::create_dir_all(&dest_root).is_err() {
        return -3;
    }
    let file = match File::open(zip_str) {
        Ok(f) => f,
        Err(_) => return -4,
    };
    let total = match ZipArchive::new(file) {
        Ok(a) => a.len(),
        Err(_) => return -5,
    };

    let raw_prefix = prefix.replace('\\', "/");
    let trimmed_prefix = raw_prefix.trim_start_matches('/').trim_end_matches('/');
    let normalized_prefix = if trimmed_prefix.is_empty() {
        String::new()
    } else {
        format!("{}/", trimmed_prefix)
    };
    let total_written = AtomicU64::new(0);
    let abort = AtomicBool::new(false);
    let security_code = AtomicI32::new(0);

    let errors: usize = (0..total)
        .into_par_iter()
        .map_init(
            || File::open(zip_str).ok().and_then(|f| ZipArchive::new(f).ok()),
            |archive_opt, idx| {
                if abort.load(Ordering::Relaxed) {
                    return Some(0usize);
                }
                let archive = archive_opt.as_mut()?;
                let mut entry = archive.by_index(idx).ok()?;
                let raw_name = entry.name().replace('\\', "/");

                if !normalized_prefix.is_empty() {
                    if !raw_name.starts_with(&normalized_prefix) {
                        return Some(0usize);
                    }
                }
                let relative = if normalized_prefix.is_empty() {
                    raw_name.as_str()
                } else {
                    &raw_name[normalized_prefix.len()..]
                };
                if relative.is_empty() {
                    return Some(0usize);
                }

                // Reject symlink entries for safety
                if let Some(mode) = entry.unix_mode() {
                    if (mode & S_IFMT) == S_IFLNK {
                        let _ = security_code.compare_exchange(
                            0,
                            ERR_UNSAFE_PATH,
                            Ordering::Relaxed,
                            Ordering::Relaxed,
                        );
                        abort.store(true, Ordering::Relaxed);
                        return None;
                    }
                }

                let Some(out_path) = safe_join(&dest_root, relative) else {
                    let _ = security_code.compare_exchange(
                        0,
                        ERR_UNSAFE_PATH,
                        Ordering::Relaxed,
                        Ordering::Relaxed,
                    );
                    abort.store(true, Ordering::Relaxed);
                    return None;
                };
                if entry.is_dir() {
                    fs::create_dir_all(&out_path).ok()?;
                    return Some(0usize);
                }
                if let Some(parent) = out_path.parent() {
                    fs::create_dir_all(parent).ok()?;
                }
                let out_file = File::create(&out_path).ok()?;
                let mut writer = BufWriter::with_capacity(64 * 1024, out_file);
                copy_bounded(
                    &mut entry,
                    &mut writer,
                    &total_written,
                    &abort,
                    &security_code,
                    MAX_EXTRACTED_BYTES,
                )
                .ok()?;
                Some(0usize)
            },
        )
        .map(|r| if r.is_some() { 0usize } else { 1usize })
        .sum();

    let sec = security_code.load(Ordering::Relaxed);
    if sec != 0 {
        return sec;
    }
    errors as i32
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustExtractor_extractZip(
    mut env: JNIEnv,
    _class: JClass,
    zip_path: JString,
    dest_dir: JString,
) -> jint {
    let zip_str: String = match env.get_string(&zip_path) {
        Ok(s) => s.into(),
        Err(_) => return -1,
    };
    let dest_str: String = match env.get_string(&dest_dir) {
        Ok(s) => s.into(),
        Err(_) => return -2,
    };
    extract_zip_filtered(&zip_str, "", &dest_str) as jint
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustExtractor_extractSubdir(
    mut env: JNIEnv,
    _class: JClass,
    zip_path: JString,
    prefix: JString,
    dest_dir: JString,
) -> jint {
    let zip_str: String = match env.get_string(&zip_path) {
        Ok(s) => s.into(),
        Err(_) => return -1,
    };
    let prefix_str: String = match env.get_string(&prefix) {
        Ok(s) => s.into(),
        Err(_) => return -6,
    };
    let dest_str: String = match env.get_string(&dest_dir) {
        Ok(s) => s.into(),
        Err(_) => return -2,
    };
    extract_zip_filtered(&zip_str, &prefix_str, &dest_str) as jint
}

#[cfg(test)]
mod tests {
    use super::*;
    use zip::write::SimpleFileOptions;
    use zip::ZipWriter;

    #[test]
    fn blocks_zip_slip_paths() {
        let root = Path::new("/data/test");
        assert!(safe_join(root, "../evil.txt").is_none());
        assert!(safe_join(root, "a/../../evil.txt").is_none());
        assert!(safe_join(root, "/etc/passwd").is_none());
        assert!(safe_join(root, "..\\evil.txt").is_none());
        assert_eq!(
            safe_join(root, "mods/sodium.jar"),
            Some(PathBuf::from("/data/test/mods/sodium.jar"))
        );
    }

    #[test]
    fn extracts_zip_and_subdir_in_parallel() {
        let base = std::env::temp_dir().join(format!("libre_ext_test_{}", std::process::id()));
        let _ = fs::remove_dir_all(&base);
        fs::create_dir_all(&base).unwrap();
        let zip_file = base.join("pack.mrpack");
        {
            let f = File::create(&zip_file).unwrap();
            let mut zw = ZipWriter::new(f);
            let opts = SimpleFileOptions::default();
            zw.start_file("overrides/config/test.txt", opts).unwrap();
            zw.write_all(b"hello libre").unwrap();
            zw.start_file("modrinth.index.json", opts).unwrap();
            zw.write_all(b"{}").unwrap();
            zw.finish().unwrap();
        }
        let out_dir = base.join("out");
        let rc = extract_zip_filtered(
            zip_file.to_str().unwrap(),
            "overrides/",
            out_dir.to_str().unwrap(),
        );
        assert_eq!(rc, 0);
        assert_eq!(
            fs::read_to_string(out_dir.join("config/test.txt")).unwrap(),
            "hello libre"
        );
        assert!(!out_dir.join("modrinth.index.json").exists());
        let _ = fs::remove_dir_all(&base);
    }

    #[test]
    fn normalizes_prefix_without_trailing_slash_and_blocks_zip_slip() {
        let base = std::env::temp_dir().join(format!("libre_ext_cf_{}", std::process::id()));
        let _ = fs::remove_dir_all(&base);
        fs::create_dir_all(&base).unwrap();

        let cf_zip = base.join("curseforge.zip");
        {
            let f = File::create(&cf_zip).unwrap();
            let mut zw = ZipWriter::new(f);
            let opts = SimpleFileOptions::default();
            zw.start_file("overrides/mods/test.txt", opts).unwrap();
            zw.write_all(b"ok").unwrap();
            zw.start_file("overrides_extra/junk.txt", opts).unwrap();
            zw.write_all(b"skip").unwrap();
            zw.finish().unwrap();
        }
        let out_cf = base.join("out_cf");
        let rc = extract_zip_filtered(
            cf_zip.to_str().unwrap(),
            "overrides",
            out_cf.to_str().unwrap(),
        );
        assert_eq!(rc, 0);
        assert_eq!(fs::read_to_string(out_cf.join("mods/test.txt")).unwrap(), "ok");
        assert!(!out_cf.join("_extra/junk.txt").exists());

        let evil_zip = base.join("evil.zip");
        {
            let f = File::create(&evil_zip).unwrap();
            let mut zw = ZipWriter::new(f);
            let opts = SimpleFileOptions::default();
            zw.start_file("../escape.txt", opts).unwrap();
            zw.write_all(b"nope").unwrap();
            zw.finish().unwrap();
        }
        let rc_evil = extract_zip_filtered(
            evil_zip.to_str().unwrap(),
            "",
            base.join("out_evil").to_str().unwrap(),
        );
        assert_eq!(rc_evil, ERR_UNSAFE_PATH);

        let _ = fs::remove_dir_all(&base);
    }
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_detectMrpackDependenciesJson(
    mut env: jni::JNIEnv,
    _class: jni::objects::JClass,
    versions_dir: jni::objects::JString,
    version_id: jni::objects::JString,
) -> jni::sys::jstring {
    let dir: String = env.get_string(&versions_dir).map(|s| s.into()).unwrap_or_default();
    let vid: String = env.get_string(&version_id).map(|s| s.into()).unwrap_or_default();
    let json = crate::mrpack::detect_dependencies_json(&dir, &vid);
    env.new_string(json).map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_curseforgeCheckRequiredFields(
    mut env: jni::JNIEnv,
    _class: jni::objects::JClass,
    metadata_json: jni::objects::JString,
) -> jni::sys::jstring {
    let raw: String = env.get_string(&metadata_json).map(|s| s.into()).unwrap_or_default();
    let res = match crate::curseforge::check_required_file_fields(&raw) {
        Ok(()) => String::new(),
        Err(e) => e,
    };
    env.new_string(res).map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_curseforgeGetSha1(
    mut env: jni::JNIEnv,
    _class: jni::objects::JClass,
    metadata_json: jni::objects::JString,
) -> jni::sys::jstring {
    let raw: String = env.get_string(&metadata_json).map(|s| s.into()).unwrap_or_default();
    match crate::curseforge::get_sha1_from_mod_data(&raw) {
        Some(s) => env.new_string(s).map(|j| j.into_raw()).unwrap_or(std::ptr::null_mut()),
        None => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_curseforgeVerifyManifest(
    mut env: jni::JNIEnv,
    _class: jni::objects::JClass,
    manifest_json: jni::objects::JString,
) -> jni::sys::jboolean {
    let raw: String = env.get_string(&manifest_json).map(|s| s.into()).unwrap_or_default();
    if crate::curseforge::verify_manifest(&raw) { 1 } else { 0 }
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_curseforgeEdgeUrl(
    mut env: jni::JNIEnv,
    _class: jni::objects::JClass,
    file_id: jni::sys::jlong,
    file_name: jni::objects::JString,
) -> jni::sys::jstring {
    let name: String = env.get_string(&file_name).map(|s| s.into()).unwrap_or_default();
    let url = crate::curseforge::build_edge_download_url(file_id, &name);
    env.new_string(url).map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_joinLoaders(
    mut env: jni::JNIEnv,
    _class: jni::objects::JClass,
    loaders_json: jni::objects::JString,
) -> jni::sys::jstring {
    let raw: String = env.get_string(&loaders_json).map(|s| s.into()).unwrap_or_default();
    match crate::mrpack::join_loaders(&raw) {
        Some(s) => env.new_string(s).map(|j| j.into_raw()).unwrap_or(std::ptr::null_mut()),
        None => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_resolveMrpackLoaderJson(
    mut env: jni::JNIEnv,
    _class: jni::objects::JClass,
    deps_json: jni::objects::JString,
) -> jni::sys::jstring {
    let raw: String = env.get_string(&deps_json).map(|s| s.into()).unwrap_or_default();
    match crate::mrpack::resolve_mrpack_loader_json(&raw) {
        Some(s) => env.new_string(s).map(|j| j.into_raw()).unwrap_or(std::ptr::null_mut()),
        None => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_sha1Hex(
    mut env: jni::JNIEnv,
    _class: jni::objects::JClass,
    path: jni::objects::JString,
) -> jni::sys::jstring {
    let p: String = env.get_string(&path).map(|s| s.into()).unwrap_or_default();
    match crate::mod_meta::sha1_hex(&p) {
        Some(s) => env.new_string(s).map(|j| j.into_raw()).unwrap_or(std::ptr::null_mut()),
        None => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_extractModMetaJson(
    mut env: jni::JNIEnv,
    _class: jni::objects::JClass,
    jar_path: jni::objects::JString,
) -> jni::sys::jstring {
    let p: String = env.get_string(&jar_path).map(|s| s.into()).unwrap_or_default();
    let json = crate::mod_meta::extract_mod_meta_json(&p);
    env.new_string(json).map(|j| j.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_parseAniIndexJson(
    env: jni::JNIEnv,
    _class: jni::objects::JClass,
    ani_bytes: jni::objects::JByteArray,
) -> jni::sys::jstring {
    let bytes = env.convert_byte_array(ani_bytes).unwrap_or_default();
    let json = crate::cursor::parse_ani_index_json(&bytes);
    env.new_string(json).map(|j| j.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_extractFirstAniFrame(
    env: jni::JNIEnv,
    _class: jni::objects::JClass,
    ani_bytes: jni::objects::JByteArray,
) -> jni::sys::jbyteArray {
    let bytes = env.convert_byte_array(ani_bytes).unwrap_or_default();
    match crate::cursor::extract_first_ani_frame(&bytes) {
        Some(slice) => env.byte_array_from_slice(slice).map(|a| a.into_raw()).unwrap_or(std::ptr::null_mut()),
        None => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_markdownToHtml(
    mut env: jni::JNIEnv,
    _class: jni::objects::JClass,
    markdown: jni::objects::JString,
) -> jni::sys::jstring {
    let md: String = env.get_string(&markdown).map(|s| s.into()).unwrap_or_default();
    let html = crate::markdown::to_html(&md);
    env.new_string(html).map(|j| j.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_lookupSocName(
    mut env: jni::JNIEnv,
    _class: jni::objects::JClass,
    raw: jni::objects::JString,
) -> jni::sys::jstring {
    let s: String = env.get_string(&raw).map(|j| j.into()).unwrap_or_default();
    let res = crate::soc_utils::lookup_soc_name(&s);
    env.new_string(res).map(|j| j.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_buildMrpackExportPlanJson(
    mut env: jni::JNIEnv,
    _class: jni::objects::JClass,
    pack_name: jni::objects::JString,
    pack_version: jni::objects::JString,
    pack_summary: jni::objects::JString,
    dependencies_json: jni::objects::JString,
    jars_json: jni::objects::JString,
    version_files_json: jni::objects::JString,
    projects_json: jni::objects::JString,
) -> jni::sys::jstring {
    let gs = |e: &mut jni::JNIEnv, s: &jni::objects::JString| -> String {
        e.get_string(s).map(|j| j.into()).unwrap_or_default()
    };
    let name = gs(&mut env, &pack_name);
    let ver = gs(&mut env, &pack_version);
    let summary = gs(&mut env, &pack_summary);
    let deps = gs(&mut env, &dependencies_json);
    let jars_raw = gs(&mut env, &jars_json);
    let vfiles = gs(&mut env, &version_files_json);
    let projs = gs(&mut env, &projects_json);
    let jars: Vec<crate::mrpack_export::HashPair> =
        serde_json::from_str(&jars_raw).unwrap_or_default();
    let plan = crate::mrpack_export::build_export_plan(
        &name,
        &ver,
        if summary.is_empty() { None } else { Some(&summary) },
        &deps,
        &jars,
        &vfiles,
        &projs,
    );
    let out = serde_json::to_string(&plan).unwrap_or_else(|_| "{}".to_string());
    env.new_string(out).map(|j| j.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_parseCurseforgeModDetailsJson(
    mut env: jni::JNIEnv,
    _class: jni::objects::JClass,
    raw_array_json: jni::objects::JString,
    filter_mc_version: jni::objects::JString,
    filter_loader: jni::objects::JString,
) -> jni::sys::jstring {
    let gs = |e: &mut jni::JNIEnv, s: &jni::objects::JString| -> String {
        e.get_string(s).map(|j| j.into()).unwrap_or_default()
    };
    let raw = gs(&mut env, &raw_array_json);
    let mc = gs(&mut env, &filter_mc_version);
    let loader = gs(&mut env, &filter_loader);
    let res = crate::curseforge::parse_mod_details(
        &raw,
        if mc.is_empty() { None } else { Some(&mc) },
        if loader.is_empty() { None } else { Some(&loader) },
    );
    let out = serde_json::to_string(&res).unwrap_or_else(|_| "{}".to_string());
    env.new_string(out).map(|j| j.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_parseModrinthModDetailsJson(
    mut env: jni::JNIEnv,
    _class: jni::objects::JClass,
    raw_array_json: jni::objects::JString,
    filter_mc_version: jni::objects::JString,
    filter_loader: jni::objects::JString,
) -> jni::sys::jstring {
    let gs = |e: &mut jni::JNIEnv, s: &jni::objects::JString| -> String {
        e.get_string(s).map(|j| j.into()).unwrap_or_default()
    };
    let raw = gs(&mut env, &raw_array_json);
    let mc = gs(&mut env, &filter_mc_version);
    let loader = gs(&mut env, &filter_loader);
    let res = crate::modrinth::parse_mod_details(
        &raw,
        if mc.is_empty() { None } else { Some(&mc) },
        if loader.is_empty() { None } else { Some(&loader) },
    );
    let out = serde_json::to_string(&res).unwrap_or_else(|_| "[]".to_string());
    env.new_string(out).map(|j| j.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_isPreferredVulkanBackend(
    mut env: jni::JNIEnv,
    _class: jni::objects::JClass,
    game_dir_path: jni::objects::JString,
) -> jni::sys::jboolean {
    let dir: String = env.get_string(&game_dir_path).map(|s| s.into()).unwrap_or_default();
    if crate::render_env::is_preferred_vulkan_backend(&dir) { 1 } else { 0 }
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_planLibreMobileEnvJson(
    mut env: jni::JNIEnv,
    _class: jni::objects::JClass,
    request_json: jni::objects::JString,
) -> jni::sys::jstring {
    let raw: String = env.get_string(&request_json).map(|s| s.into()).unwrap_or_default();
    let out = match serde_json::from_str::<crate::render_env::RenderEnvRequest>(&raw) {
        Ok(req) => {
            let plan = crate::render_env::plan_libre_mobile_env(&req);
            serde_json::to_string(&plan).unwrap_or_else(|_| "{}".to_string())
        }
        Err(_) => "{}".to_string(),
    };
    env.new_string(out).map(|j| j.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_selectBestTurnipDriver(
    mut env: jni::JNIEnv,
    _class: jni::objects::JClass,
    candidates_json: jni::objects::JString,
    sdk_int: jni::sys::jint,
) -> jni::sys::jint {
    let raw: String = env.get_string(&candidates_json).map(|s| s.into()).unwrap_or_default();
    let candidates: Vec<crate::render_env::DriverCandidate> =
        serde_json::from_str(&raw).unwrap_or_default();
    crate::render_env::select_best_turnip_driver(&candidates, sdk_int)
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_mcVersionForNeoforge(
    mut env: jni::JNIEnv,
    _class: jni::objects::JClass,
    neo_version: jni::objects::JString,
) -> jni::sys::jstring {
    let raw: String = env.get_string(&neo_version).map(|s| s.into()).unwrap_or_default();
    let res = crate::jre_select::mc_version_for_neoforge(&raw);
    env.new_string(res).map(|j| j.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_parseComparableVersion(
    mut env: jni::JNIEnv,
    _class: jni::objects::JClass,
    raw_version: jni::objects::JString,
) -> jni::sys::jstring {
    let raw: String = env.get_string(&raw_version).map(|s| s.into()).unwrap_or_default();
    let res = match crate::jre_select::parse_comparable_version(&raw) {
        Some((major, minor, patch)) => format!("{}:{}:{}", major, minor, patch),
        None => String::new(),
    };
    env.new_string(res).map(|j| j.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_planJreSelectionJson(
    mut env: jni::JNIEnv,
    _class: jni::objects::JClass,
    request_json: jni::objects::JString,
) -> jni::sys::jstring {
    let raw: String = env.get_string(&request_json).map(|s| s.into()).unwrap_or_default();
    let out = match serde_json::from_str::<crate::jre_select::JreSelectionRequest>(&raw) {
        Ok(req) => {
            let plan = crate::jre_select::plan_jre_selection(&req);
            serde_json::to_string(&plan).unwrap_or_else(|_| "{}".to_string())
        }
        Err(_) => "{}".to_string(),
    };
    env.new_string(out).map(|j| j.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_sanitizeWorldName(
    mut env: jni::JNIEnv,
    _class: jni::objects::JClass,
    name: jni::objects::JString,
) -> jni::sys::jstring {
    let raw: String = env.get_string(&name).map(|s| s.into()).unwrap_or_default();
    let res = crate::world::sanitize_name(&raw);
    env.new_string(res).map(|j| j.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_extractWorldZipJson(
    mut env: jni::JNIEnv,
    _class: jni::objects::JClass,
    zip_path: jni::objects::JString,
    saves_dir: jni::objects::JString,
    fallback_name: jni::objects::JString,
) -> jni::sys::jstring {
    let gs = |e: &mut jni::JNIEnv, s: &jni::objects::JString| -> String {
        e.get_string(s).map(|j| j.into()).unwrap_or_default()
    };
    let z = gs(&mut env, &zip_path);
    let s = gs(&mut env, &saves_dir);
    let f = gs(&mut env, &fallback_name);
    let json = match crate::world::extract_world_zip(&z, &s, &f) {
        Ok(path) => serde_json::json!({ "path": path }).to_string(),
        Err(err) => serde_json::json!({ "error": err }).to_string(),
    };
    env.new_string(json).map(|j| j.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_zipWorld(
    mut env: jni::JNIEnv,
    _class: jni::objects::JClass,
    world_dir: jni::objects::JString,
    zip_path: jni::objects::JString,
) -> jni::sys::jstring {
    let w: String = env.get_string(&world_dir).map(|s| s.into()).unwrap_or_default();
    let z: String = env.get_string(&zip_path).map(|s| s.into()).unwrap_or_default();
    let res = match crate::world::zip_world(&w, &z) {
        Ok(()) => String::new(),
        Err(err) => err,
    };
    env.new_string(res).map(|j| j.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_folderSize(
    mut env: jni::JNIEnv,
    _class: jni::objects::JClass,
    dir_path: jni::objects::JString,
) -> jni::sys::jlong {
    let d: String = env.get_string(&dir_path).map(|s| s.into()).unwrap_or_default();
    crate::world::folder_size(&d) as jni::sys::jlong
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_setupFakeProcFiles(
    mut env: jni::JNIEnv,
    _class: jni::objects::JClass,
    fake_proc_dir: jni::objects::JString,
    soc: jni::objects::JString,
    kernel_ver: jni::objects::JString,
    cpus: jni::sys::jint,
    now_sec: jni::sys::jlong,
    uptime_sec: jni::sys::jlong,
) -> jni::sys::jboolean {
    let gs = |e: &mut jni::JNIEnv, s: &jni::objects::JString| -> String {
        e.get_string(s).map(|j| j.into()).unwrap_or_default()
    };
    let dir = gs(&mut env, &fake_proc_dir);
    let soc_name = gs(&mut env, &soc);
    let kver = gs(&mut env, &kernel_ver);
    let ok = crate::soc_utils::setup_fake_proc_files(
        &dir,
        &soc_name,
        &kver,
        cpus.max(0) as usize,
        now_sec.max(0) as u64,
        uptime_sec.max(0) as u64,
    );
    if ok { 1 } else { 0 }
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_murmur2File(
    mut env: jni::JNIEnv,
    _class: jni::objects::JClass,
    path: jni::objects::JString,
) -> jni::sys::jlong {
    let p: String = env.get_string(&path).map(|s| s.into()).unwrap_or_default();
    match crate::hashes::murmur2_file(&p) {
        Ok(h) => h as jni::sys::jlong,
        Err(_) => -1,
    }
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_sha512Hex(
    mut env: jni::JNIEnv,
    _class: jni::objects::JClass,
    path: jni::objects::JString,
) -> jni::sys::jstring {
    let p: String = env.get_string(&path).map(|s| s.into()).unwrap_or_default();
    match crate::hashes::sha512_hex(&p) {
        Ok(h) => env.new_string(h).map(|j| j.into_raw()).unwrap_or(std::ptr::null_mut()),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_compareFileHash(
    mut env: jni::JNIEnv,
    _class: jni::objects::JClass,
    path: jni::objects::JString,
    expected_hex: jni::objects::JString,
    algo: jni::objects::JString,
) -> jni::sys::jint {
    let gs = |e: &mut jni::JNIEnv, s: &jni::objects::JString| -> String {
        e.get_string(s).map(|j| j.into()).unwrap_or_default()
    };
    let p = gs(&mut env, &path);
    let expected = gs(&mut env, &expected_hex);
    let alg = gs(&mut env, &algo);
    crate::hashes::compare_file_hash(&p, &expected, &alg)
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_sha1UrlSafeBase64(
    mut env: jni::JNIEnv,
    _class: jni::objects::JClass,
    input: jni::objects::JString,
) -> jni::sys::jstring {
    let s: String = env.get_string(&input).map(|j| j.into()).unwrap_or_default();
    let res = crate::hashes::sha1_url_safe_base64(&s);
    env.new_string(res).map(|j| j.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_parseOptionsTxtJson(
    mut env: jni::JNIEnv,
    _class: jni::objects::JClass,
    path: jni::objects::JString,
) -> jni::sys::jstring {
    let p: String = env.get_string(&path).map(|s| s.into()).unwrap_or_default();
    match crate::options::parse_options_txt(&p) {
        Ok(map) => {
            let out = serde_json::to_string(&map).unwrap_or_else(|_| "{}".to_string());
            env.new_string(out).map(|j| j.into_raw()).unwrap_or(std::ptr::null_mut())
        }
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_saveOptionsTxtJson(
    mut env: jni::JNIEnv,
    _class: jni::objects::JClass,
    path: jni::objects::JString,
    entries_json: jni::objects::JString,
) -> jni::sys::jboolean {
    let p: String = env.get_string(&path).map(|s| s.into()).unwrap_or_default();
    let raw: String = env.get_string(&entries_json).map(|s| s.into()).unwrap_or_default();
    let map: std::collections::BTreeMap<String, String> = match serde_json::from_str(&raw) {
        Ok(m) => m,
        Err(_) => return 0,
    };
    if crate::options::save_options_txt(&p, &map).is_ok() { 1 } else { 0 }
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_computeMcScale(
    mut env: jni::JNIEnv,
    _class: jni::objects::JClass,
    gui_scale_raw: jni::objects::JString,
    window_w: jni::sys::jint,
    window_h: jni::sys::jint,
) -> jni::sys::jint {
    let raw: String = env.get_string(&gui_scale_raw).map(|s| s.into()).unwrap_or_default();
    let opt = if raw.is_empty() { None } else { Some(raw.as_str()) };
    crate::options::compute_mc_scale(opt, window_w, window_h)
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_fixMcOptionsJson(
    mut env: jni::JNIEnv,
    _class: jni::objects::JClass,
    entries_json: jni::objects::JString,
    is_ltw: jni::sys::jboolean,
    is_arm_gpu: jni::sys::jboolean,
) -> jni::sys::jstring {
    let raw: String = env.get_string(&entries_json).map(|s| s.into()).unwrap_or_default();
    let mut map: std::collections::BTreeMap<String, String> =
        serde_json::from_str(&raw).unwrap_or_default();
    crate::options::fix_mc_options(&mut map, is_ltw != 0, is_arm_gpu != 0);
    let out = serde_json::to_string(&map).unwrap_or_else(|_| "{}".to_string());
    env.new_string(out).map(|j| j.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_formatCompactCount(
    env: jni::JNIEnv,
    _class: jni::objects::JClass,
    count: jni::sys::jlong,
) -> jni::sys::jstring {
    let out = crate::formatters::format_compact_count(count);
    env.new_string(out).map(|j| j.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_formatPlayDuration(
    env: jni::JNIEnv,
    _class: jni::objects::JClass,
    total_seconds: jni::sys::jlong,
) -> jni::sys::jstring {
    let out = crate::formatters::format_play_duration(total_seconds);
    env.new_string(out).map(|j| j.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_classifyGpuJson(
    mut env: jni::JNIEnv,
    _class: jni::objects::JClass,
    vendor: jni::objects::JString,
    renderer: jni::objects::JString,
    version_str: jni::objects::JString,
    context_gl_version: jni::sys::jint,
) -> jni::sys::jstring {
    let gs = |e: &mut jni::JNIEnv, s: &jni::objects::JString| -> String {
        e.get_string(s).map(|j| j.into()).unwrap_or_default()
    };
    let v = gs(&mut env, &vendor);
    let r = gs(&mut env, &renderer);
    let ver = gs(&mut env, &version_str);
    let info = crate::formatters::classify_gpu(&v, &r, &ver, context_gl_version);
    let out = serde_json::to_string(&info).unwrap_or_else(|_| "{}".to_string());
    env.new_string(out).map(|j| j.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_isIsoDateBefore(
    mut env: jni::JNIEnv,
    _class: jni::objects::JClass,
    release_time: jni::objects::JString,
    year: jni::sys::jint,
    month_zero_based: jni::sys::jint,
    day: jni::sys::jint,
) -> jni::sys::jboolean {
    let raw: String = env.get_string(&release_time).map(|s| s.into()).unwrap_or_default();
    if crate::formatters::is_iso_date_before(&raw, year, month_zero_based, day) {
        1
    } else {
        0
    }
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_sanitizeHomeTilesJson(
    mut env: jni::JNIEnv,
    _class: jni::objects::JClass,
    tiles_json: jni::objects::JString,
    columns: jni::sys::jint,
) -> jni::sys::jstring {
    let raw: String = env.get_string(&tiles_json).map(|s| s.into()).unwrap_or_default();
    let loaded: Vec<crate::home_tiles::HomeTile> = match serde_json::from_str(&raw) {
        Ok(v) => v,
        Err(_) => return std::ptr::null_mut(),
    };
    let sanitized = crate::home_tiles::sanitize_tiles(loaded, columns);
    let out = serde_json::to_string(&sanitized).unwrap_or_else(|_| "[]".to_string());
    env.new_string(out).map(|j| j.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_parseHomeLayoutJson(
    mut env: jni::JNIEnv,
    _class: jni::objects::JClass,
    raw_json: jni::objects::JString,
) -> jni::sys::jstring {
    let raw: String = env.get_string(&raw_json).map(|s| s.into()).unwrap_or_default();
    match crate::home_tiles::parse_layout(&raw) {
        Some(layout) => {
            let out = serde_json::to_string(&layout).unwrap_or_else(|_| "{}".to_string());
            env.new_string(out).map(|j| j.into_raw()).unwrap_or(std::ptr::null_mut())
        }
        None => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustManifestParser_exportHomeLayoutJson(
    mut env: jni::JNIEnv,
    _class: jni::objects::JClass,
    tiles_json: jni::objects::JString,
    sidebar_json: jni::objects::JString,
) -> jni::sys::jstring {
    let gs = |e: &mut jni::JNIEnv, s: &jni::objects::JString| -> String {
        e.get_string(s).map(|j| j.into()).unwrap_or_default()
    };
    let t = gs(&mut env, &tiles_json);
    let s = gs(&mut env, &sidebar_json);
    let out = crate::home_tiles::export_layout_pretty(&t, &s);
    env.new_string(out).map(|j| j.into_raw()).unwrap_or(std::ptr::null_mut())
}
