use std::fs::{self, File};
use std::io::{self, BufWriter, Read, Write};
use std::path::{Path, PathBuf};
use zip::write::SimpleFileOptions;
use zip::{CompressionMethod, ZipArchive, ZipWriter};

const LEVEL_DAT: &str = "level.dat";
const S_IFMT: u32 = 0o170000;
const S_IFLNK: u32 = 0o120000;

pub fn sanitize_name(name: &str) -> String {
    let mut cleaned: String = name
        .chars()
        .map(|c| match c {
            '\\' | '/' | ':' | '*' | '?' | '"' | '<' | '>' | '|' => '_',
            c if c.is_control() => '_',
            other => other,
        })
        .collect();
    cleaned = cleaned.trim().to_string();
    while cleaned.starts_with('.') {
        cleaned.remove(0);
    }
    if cleaned.is_empty() {
        "World".to_string()
    } else {
        cleaned
    }
}

pub fn unique_directory_path(parent: &Path, name: &str) -> PathBuf {
    let mut candidate = parent.join(name);
    let mut count = 1u32;
    while candidate.exists() {
        candidate = parent.join(format!("{} ({})", name, count));
        count += 1;
    }
    candidate
}

fn normalize_entry_name(name: &str) -> String {
    name.replace('\\', "/").trim_start_matches('/').to_string()
}

fn find_world_root(archive: &mut ZipArchive<File>) -> Option<String> {
    let mut best: Option<String> = None;
    let mut best_depth = usize::MAX;

    for i in 0..archive.len() {
        let Ok(entry) = archive.by_index(i) else {
            continue;
        };
        let name = normalize_entry_name(entry.name());
        if entry.is_dir() || name.starts_with("__MACOSX/") {
            continue;
        }
        if name != LEVEL_DAT && !name.ends_with("/level.dat") {
            continue;
        }
        let root = &name[..name.len() - LEVEL_DAT.len()];
        let depth = root.bytes().filter(|&b| b == b'/').count();
        if depth < best_depth {
            best = Some(root.to_string());
            best_depth = depth;
        }
    }
    best
}

pub fn extract_world_zip(zip_path: &str, saves_dir: &str, fallback_name: &str) -> Result<String, String> {
    let file = File::open(zip_path).map_err(|e| format!("Failed to open zip: {}", e))?;
    let mut archive = ZipArchive::new(file).map_err(|e| format!("Invalid zip archive: {}", e))?;

    let root = find_world_root(&mut archive)
        .ok_or_else(|| "The zip has no world in it, level.dat is missing".to_string())?;

    let raw_name = if root.is_empty() {
        fallback_name.to_string()
    } else {
        let trimmed = root.trim_end_matches('/');
        match trimmed.rfind('/') {
            Some(idx) => trimmed[idx + 1..].to_string(),
            None => trimmed.to_string(),
        }
    };

    let saves_path = Path::new(saves_dir);
    fs::create_dir_all(saves_path).map_err(|e| format!("Failed to create saves dir: {}", e))?;
    let destination = unique_directory_path(saves_path, &sanitize_name(&raw_name));
    fs::create_dir_all(&destination).map_err(|e| format!("Failed to create world dir: {}", e))?;

    let result = (|| -> Result<(), String> {
        let mut buf = [0u8; 64 * 1024];
        for i in 0..archive.len() {
            let mut entry = archive.by_index(i).map_err(|e| format!("Zip entry error: {}", e))?;
            let name = normalize_entry_name(entry.name());
            if !name.starts_with(&root) || name.starts_with("__MACOSX/") {
                continue;
            }
            let relative = &name[root.len()..];
            if relative.is_empty() {
                continue;
            }
            if let Some(mode) = entry.unix_mode() {
                if (mode & S_IFMT) == S_IFLNK {
                    return Err(format!("Unsafe symlink in the zip: {}", entry.name()));
                }
            }
            let Some(out_path) = crate::safe_join(&destination, relative) else {
                return Err(format!("Unsafe path in the zip: {}", entry.name()));
            };
            if entry.is_dir() {
                fs::create_dir_all(&out_path).map_err(|e| format!("Failed to create dir: {}", e))?;
                continue;
            }
            if let Some(parent) = out_path.parent() {
                fs::create_dir_all(parent).map_err(|e| format!("Failed to create parent dir: {}", e))?;
            }
            let out_file = File::create(&out_path).map_err(|e| format!("Failed to create file: {}", e))?;
            let mut writer = BufWriter::new(out_file);
            loop {
                let n = entry.read(&mut buf).map_err(|e| format!("Read error: {}", e))?;
                if n == 0 {
                    break;
                }
                writer.write_all(&buf[..n]).map_err(|e| format!("Write error: {}", e))?;
            }
            writer.flush().map_err(|e| format!("Flush error: {}", e))?;
        }
        Ok(())
    })();

    if let Err(err) = result {
        let _ = fs::remove_dir_all(&destination);
        return Err(err);
    }

    Ok(destination.to_string_lossy().into_owned())
}

fn zip_folder(zip: &mut ZipWriter<File>, folder: &Path, prefix: &str, opts: SimpleFileOptions) -> io::Result<()> {
    let entries = match fs::read_dir(folder) {
        Ok(e) => e,
        Err(_) => return Ok(()),
    };
    let mut buf = [0u8; 64 * 1024];
    for entry in entries.flatten() {
        let path = entry.path();
        let file_name = entry.file_name().to_string_lossy().into_owned();
        let meta = match fs::symlink_metadata(&path) {
            Ok(m) => m,
            Err(_) => continue,
        };
        if meta.file_type().is_symlink() {
            continue;
        }
        if meta.is_dir() {
            let next_prefix = format!("{}{}/", prefix, file_name);
            zip.add_directory(&next_prefix, opts)?;
            zip_folder(zip, &path, &next_prefix, opts)?;
        } else if file_name != "session.lock" {
            let entry_name = format!("{}{}", prefix, file_name);
            zip.start_file(entry_name, opts)?;
            let mut input = File::open(&path)?;
            loop {
                let n = input.read(&mut buf)?;
                if n == 0 {
                    break;
                }
                zip.write_all(&buf[..n])?;
            }
        }
    }
    Ok(())
}

pub fn zip_world(world_dir: &str, zip_path: &str) -> Result<(), String> {
    let world_path = Path::new(world_dir);
    let dir_name = world_path
        .file_name()
        .map(|n| n.to_string_lossy().into_owned())
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| "World".to_string());
    let file = File::create(zip_path).map_err(|e| format!("Failed to create zip: {}", e))?;
    let mut zip = ZipWriter::new(file);
    let opts = SimpleFileOptions::default().compression_method(CompressionMethod::Deflated);
    let prefix = format!("{}/", dir_name);
    zip_folder(&mut zip, world_path, &prefix, opts).map_err(|e| format!("Failed to zip world: {}", e))?;
    zip.finish().map_err(|e| format!("Failed to finalize zip: {}", e))?;
    Ok(())
}

pub fn folder_size(dir_path: &str) -> u64 {
    let mut total: u64 = 0;
    let mut stack = vec![PathBuf::from(dir_path)];
    while let Some(dir) = stack.pop() {
        let Ok(entries) = fs::read_dir(&dir) else {
            continue;
        };
        for entry in entries.flatten() {
            let path = entry.path();
            let Ok(meta) = fs::symlink_metadata(&path) else {
                continue;
            };
            let ft = meta.file_type();
            if ft.is_symlink() {
                continue;
            }
            if ft.is_dir() {
                stack.push(path);
            } else if ft.is_file() {
                total = total.saturating_add(meta.len());
            }
        }
    }
    total
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sanitizes_world_names() {
        assert_eq!(sanitize_name("My:World/1?"), "My_World_1_");
        assert_eq!(sanitize_name("...hidden"), "hidden");
        assert_eq!(sanitize_name("  ...  "), "World");
        assert_eq!(sanitize_name(""), "World");
    }

    #[test]
    fn zips_extracts_and_measures_world() {
        let base = std::env::temp_dir().join(format!("libre_world_test_{}", std::process::id()));
        let _ = fs::remove_dir_all(&base);
        let src_world = base.join("src").join("CoolWorld");
        fs::create_dir_all(src_world.join("region")).unwrap();
        fs::write(src_world.join("level.dat"), b"level-bytes").unwrap();
        fs::write(src_world.join("session.lock"), b"locked").unwrap();
        fs::write(src_world.join("region/r.0.0.mca"), b"chunkdata").unwrap();

        let zip_file = base.join("world.zip");
        zip_world(src_world.to_str().unwrap(), zip_file.to_str().unwrap()).unwrap();

        let saves = base.join("saves");
        let extracted1 = extract_world_zip(zip_file.to_str().unwrap(), saves.to_str().unwrap(), "Fallback").unwrap();
        let extracted2 = extract_world_zip(zip_file.to_str().unwrap(), saves.to_str().unwrap(), "Fallback").unwrap();

        assert!(extracted1.ends_with("CoolWorld"));
        assert!(extracted2.ends_with("CoolWorld (1)"));
        assert!(Path::new(&extracted1).join("level.dat").is_file());
        assert!(!Path::new(&extracted1).join("session.lock").exists());
        assert_eq!(folder_size(&extracted1), (b"level-bytes".len() + b"chunkdata".len()) as u64);

        let _ = fs::remove_dir_all(&base);
    }

    #[test]
    fn rejects_zip_without_level_dat_and_zip_slip() {
        let base = std::env::temp_dir().join(format!("libre_world_bad_{}", std::process::id()));
        let _ = fs::remove_dir_all(&base);
        fs::create_dir_all(&base).unwrap();

        let no_level = base.join("nolevel.zip");
        {
            let f = File::create(&no_level).unwrap();
            let mut zw = ZipWriter::new(f);
            zw.start_file("readme.txt", SimpleFileOptions::default()).unwrap();
            zw.write_all(b"hi").unwrap();
            zw.finish().unwrap();
        }
        assert!(extract_world_zip(no_level.to_str().unwrap(), base.join("saves").to_str().unwrap(), "W").is_err());

        let slip = base.join("slip.zip");
        {
            let f = File::create(&slip).unwrap();
            let mut zw = ZipWriter::new(f);
            zw.start_file("world/level.dat", SimpleFileOptions::default()).unwrap();
            zw.write_all(b"ok").unwrap();
            zw.start_file("world/../../evil.txt", SimpleFileOptions::default()).unwrap();
            zw.write_all(b"bad").unwrap();
            zw.finish().unwrap();
        }
        assert!(extract_world_zip(slip.to_str().unwrap(), base.join("saves").to_str().unwrap(), "W").is_err());
        assert!(!base.join("saves/world").exists());

        let _ = fs::remove_dir_all(&base);
    }
}
