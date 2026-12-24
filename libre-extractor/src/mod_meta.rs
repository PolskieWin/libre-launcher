use serde_json::{json, Value};
use sha1::{Digest, Sha1};
use std::fs::File;
use std::io::{Read, BufReader};
use zip::ZipArchive;

pub fn sha1_hex(path: &str) -> Option<String> {
    let file = File::open(path).ok()?;
    let mut reader = BufReader::with_capacity(16 * 1024, file);
    let mut hasher = Sha1::new();
    let mut buf = [0u8; 16 * 1024];
    loop {
        let n = reader.read(&mut buf).ok()?;
        if n == 0 {
            break;
        }
        hasher.update(&buf[..n]);
    }
    Some(format!("{:x}", hasher.finalize()))
}

fn read_zip_entry(archive: &mut ZipArchive<File>, name: &str) -> Option<String> {
    let mut entry = archive.by_name(name).ok()?;
    let mut out = String::new();
    entry.read_to_string(&mut out).ok()?;
    Some(out)
}

pub fn toml_string_field(toml: &str, field: &str) -> Option<String> {
    let prefix_space = format!("{} ", field);
    let prefix_eq = format!("{}=", field);
    for line in toml.lines() {
        let trimmed = line.trim();
        if trimmed.starts_with(&prefix_space) || trimmed.starts_with(&prefix_eq) {
            if let Some(eq) = trimmed.find('=') {
                let mut val = trimmed[eq + 1..].trim();
                if val.starts_with('"') && val.ends_with('"') && val.len() >= 2 {
                    val = &val[1..val.len() - 1];
                }
                if !val.is_empty() {
                    return Some(val.to_string());
                }
            }
        }
    }
    None
}

fn parse_name(archive: &mut ZipArchive<File>) -> Option<String> {
    if let Some(raw) = read_zip_entry(archive, "fabric.mod.json") {
        if let Ok(val) = serde_json::from_str::<Value>(&raw) {
            if let Some(name) = val.get("name").and_then(|v| v.as_str()) {
                let t = name.trim();
                if !t.is_empty() {
                    return Some(t.to_string());
                }
            }
        }
    }
    if let Some(raw) = read_zip_entry(archive, "quilt.mod.json") {
        if let Ok(val) = serde_json::from_str::<Value>(&raw) {
            if let Some(name) = val
                .get("quilt_loader")
                .and_then(|v| v.get("metadata"))
                .and_then(|v| v.get("name"))
                .and_then(|v| v.as_str())
            {
                let t = name.trim();
                if !t.is_empty() {
                    return Some(t.to_string());
                }
            }
        }
    }
    if let Some(raw) = read_zip_entry(archive, "mcmod.info") {
        if let Ok(Value::Array(arr)) = serde_json::from_str::<Value>(&raw) {
            if let Some(name) = arr
                .first()
                .and_then(|v| v.get("name"))
                .and_then(|v| v.as_str())
            {
                let t = name.trim();
                if !t.is_empty() {
                    return Some(t.to_string());
                }
            }
        }
    }
    for toml_path in ["META-INF/neoforge.mods.toml", "META-INF/mods.toml"] {
        if let Some(raw) = read_zip_entry(archive, toml_path) {
            if let Some(name) = toml_string_field(&raw, "displayName") {
                return Some(name);
            }
        }
    }
    None
}

fn parse_icon_path(archive: &mut ZipArchive<File>) -> Option<String> {
    if let Some(raw) = read_zip_entry(archive, "fabric.mod.json") {
        if let Ok(val) = serde_json::from_str::<Value>(&raw) {
            if let Some(icon) = val.get("icon") {
                if let Some(s) = icon.as_str() {
                    return Some(s.to_string());
                }
                if let Some(map) = icon.as_object() {
                    let mut best: Option<String> = None;
                    let mut best_size: i64 = 0;
                    for (k, v) in map {
                        if let Some(s) = v.as_str() {
                            if let Ok(sz) = k.parse::<i64>() {
                                if sz > best_size {
                                    best_size = sz;
                                    best = Some(s.to_string());
                                }
                            } else {
                                best = Some(s.to_string());
                            }
                        }
                    }
                    if best.is_some() {
                        return best;
                    }
                }
            }
        }
    }
    if let Some(raw) = read_zip_entry(archive, "quilt.mod.json") {
        if let Ok(val) = serde_json::from_str::<Value>(&raw) {
            if let Some(icon) = val
                .get("quilt_loader")
                .and_then(|v| v.get("metadata"))
                .and_then(|v| v.get("icon"))
                .and_then(|v| v.as_str())
            {
                return Some(icon.to_string());
            }
        }
    }
    if let Some(raw) = read_zip_entry(archive, "mcmod.info") {
        if let Ok(Value::Array(arr)) = serde_json::from_str::<Value>(&raw) {
            if let Some(logo) = arr
                .first()
                .and_then(|v| v.get("logoFile"))
                .and_then(|v| v.as_str())
            {
                if !logo.is_empty() {
                    return Some(logo.to_string());
                }
            }
        }
    }
    for toml_path in ["META-INF/neoforge.mods.toml", "META-INF/mods.toml"] {
        if let Some(raw) = read_zip_entry(archive, toml_path) {
            if let Some(logo) = toml_string_field(&raw, "logoFile") {
                return Some(logo);
            }
        }
    }
    None
}

pub fn extract_mod_meta_json(jar_path: &str) -> String {
    let Ok(file) = File::open(jar_path) else {
        return "{}".to_string();
    };
    let Ok(mut archive) = ZipArchive::new(file) else {
        return "{}".to_string();
    };
    let name = parse_name(&mut archive);
    let icon_path = parse_icon_path(&mut archive);
    json!({
        "name": name,
        "iconPath": icon_path,
    })
    .to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_toml_string_field() {
        let sample = "modId=\"sodium\"\ndisplayName = \"Sodium\"\nlogoFile=\"assets/icon.png\"\n";
        assert_eq!(toml_string_field(sample, "displayName").as_deref(), Some("Sodium"));
        assert_eq!(toml_string_field(sample, "logoFile").as_deref(), Some("assets/icon.png"));
        assert!(toml_string_field(sample, "missing").is_none());
    }
}
