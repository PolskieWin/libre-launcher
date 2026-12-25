use std::collections::BTreeMap;
use std::fs;

/// Parses Minecraft `options.txt` key:value pairs, splitting on the first colon.
/// Lines without a colon are ignored.
pub fn parse_options_txt(path: &str) -> Result<BTreeMap<String, String>, String> {
    let content = fs::read_to_string(path).map_err(|e| e.to_string())?;
    let mut map = BTreeMap::new();
    for line in content.lines() {
        let trimmed = line.strip_suffix('\r').unwrap_or(line);
        if let Some(idx) = trimmed.find(':') {
            let key = &trimmed[..idx];
            let val = &trimmed[idx + 1..];
            map.insert(key.to_string(), val.to_string());
        }
    }
    Ok(map)
}

/// Writes `options.txt` as `key:value\n` lines.
pub fn save_options_txt(path: &str, entries: &BTreeMap<String, String>) -> Result<(), String> {
    let mut out = String::new();
    for (k, v) in entries {
        out.push_str(k);
        out.push(':');
        out.push_str(v);
        out.push('\n');
    }
    if let Some(parent) = std::path::Path::new(path).parent() {
        if !parent.as_os_str().is_empty() {
            let _ = fs::create_dir_all(parent);
        }
    }
    fs::write(path, out).map_err(|e| e.to_string())
}

/// Computes the effective Minecraft GUI scale, matching `MCOptionUtils.getMcScale()`.
pub fn compute_mc_scale(gui_scale_raw: Option<&str>, window_w: i32, window_h: i32) -> i32 {
    let mut gui_scale = gui_scale_raw
        .and_then(|s| s.trim().parse::<i32>().ok())
        .unwrap_or(0);
    if window_w <= 0 || window_h <= 0 {
        return if gui_scale > 0 { gui_scale } else { 4 };
    }
    let scale = (window_w / 320).min(window_h / 240).max(1);
    if scale < gui_scale || gui_scale == 0 {
        gui_scale = scale;
    }
    gui_scale
}

fn parse_int_default(raw: Option<&str>, default: i32) -> i32 {
    raw.and_then(|s| s.trim().parse::<i32>().ok())
        .unwrap_or(default)
}

/// Applies launcher compatibility fixes matching `GameOptionsUtils.fixOptions(isLtw)`.
pub fn fix_mc_options(entries: &mut BTreeMap<String, String>, is_ltw: bool, is_arm_gpu: bool) {
    if is_ltw && is_arm_gpu {
        let cloud_range = parse_int_default(entries.get("cloudRange").map(String::as_str), 128);
        if cloud_range > 64 {
            entries.insert("cloudRange".to_string(), "64".to_string());
        }
    }

    if let Some(fs_val) = entries.get("fullscreen").map(String::as_str) {
        match fs_val {
            "true" | "off" => {
                entries.insert("fullscreen".to_string(), "false".to_string());
            }
            "1" => {
                entries.insert("fullscreen".to_string(), "0".to_string());
            }
            _ => {}
        }
    }

    if parse_int_default(entries.get("narrator").map(String::as_str), 0) != 0 {
        entries.insert("narrator".to_string(), "0".to_string());
    }

    let gui_scale = match entries.get("guiScale").map(String::as_str) {
        None | Some("0") | Some("1") => {
            entries.insert("guiScale".to_string(), "4".to_string());
            "4".to_string()
        }
        Some(v) => v.to_string(),
    };
    entries.insert("debugGuiScale".to_string(), gui_scale.clone());
    entries.insert("debugScale".to_string(), gui_scale);
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::{SystemTime, UNIX_EPOCH};

    fn temp_path(label: &str) -> std::path::PathBuf {
        let nanos = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap()
            .as_nanos();
        std::env::temp_dir().join(format!("libre_opts_{}_{}", label, nanos))
    }

    #[test]
    fn roundtrip_options_txt() {
        let path = temp_path("rt");
        let p = path.to_str().unwrap();
        fs::write(p, "fov:0.5\nkey_use:key.mouse.right:extra\ninvalid_line\nguiScale:2\n").unwrap();

        let parsed = parse_options_txt(p).unwrap();
        assert_eq!(parsed.len(), 3);
        assert_eq!(parsed.get("fov").map(String::as_str), Some("0.5"));
        assert_eq!(
            parsed.get("key_use").map(String::as_str),
            Some("key.mouse.right:extra")
        );
        assert_eq!(parsed.get("guiScale").map(String::as_str), Some("2"));

        save_options_txt(p, &parsed).unwrap();
        let reparsed = parse_options_txt(p).unwrap();
        assert_eq!(parsed, reparsed);
        let _ = fs::remove_file(&path);
    }

    #[test]
    fn computes_mc_scale_properly() {
        assert_eq!(compute_mc_scale(None, 0, 0), 4);
        assert_eq!(compute_mc_scale(Some("3"), 0, 0), 3);
        assert_eq!(compute_mc_scale(Some("0"), 1280, 720), 3);
        assert_eq!(compute_mc_scale(Some("5"), 1280, 720), 3);
        assert_eq!(compute_mc_scale(Some("2"), 1280, 720), 2);
        assert_eq!(compute_mc_scale(Some("0"), 100, 100), 1);
    }

    #[test]
    fn fixes_mc_options_all_branches() {
        let mut map = BTreeMap::new();
        map.insert("cloudRange".to_string(), "128".to_string());
        map.insert("fullscreen".to_string(), "true".to_string());
        map.insert("narrator".to_string(), "2".to_string());
        map.insert("guiScale".to_string(), "1".to_string());

        fix_mc_options(&mut map, true, true);
        assert_eq!(map.get("cloudRange").map(String::as_str), Some("64"));
        assert_eq!(map.get("fullscreen").map(String::as_str), Some("false"));
        assert_eq!(map.get("narrator").map(String::as_str), Some("0"));
        assert_eq!(map.get("guiScale").map(String::as_str), Some("4"));
        assert_eq!(map.get("debugGuiScale").map(String::as_str), Some("4"));
        assert_eq!(map.get("debugScale").map(String::as_str), Some("4"));

        let mut map2 = BTreeMap::new();
        map2.insert("cloudRange".to_string(), "128".to_string());
        map2.insert("fullscreen".to_string(), "1".to_string());
        map2.insert("guiScale".to_string(), "3".to_string());
        fix_mc_options(&mut map2, true, false);
        assert_eq!(map2.get("cloudRange").map(String::as_str), Some("128"));
        assert_eq!(map2.get("fullscreen").map(String::as_str), Some("0"));
        assert_eq!(map2.get("guiScale").map(String::as_str), Some("3"));
        assert_eq!(map2.get("debugGuiScale").map(String::as_str), Some("3"));
        assert_eq!(map2.get("debugScale").map(String::as_str), Some("3"));
    }
}
