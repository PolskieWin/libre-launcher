use std::collections::BTreeMap;
use std::fs;
use std::path::Path;

pub fn resolve_minecraft_version(versions_dir: &str, version_id: &str) -> String {
    let json_path = Path::new(versions_dir)
        .join(version_id)
        .join(format!("{}.json", version_id));
    let Ok(raw) = fs::read_to_string(&json_path) else {
        return version_id.to_string();
    };
    let Ok(val) = serde_json::from_str::<serde_json::Value>(&raw) else {
        return version_id.to_string();
    };
    if let Some(inherits) = val.get("inheritsFrom").and_then(|v| v.as_str()) {
        if !inherits.is_empty() {
            return inherits.to_string();
        }
    }
    version_id.to_string()
}

pub fn detect_dependencies(versions_dir: &str, version_id: &str) -> BTreeMap<String, String> {
    let mut deps = BTreeMap::new();
    if version_id.is_empty()
        || version_id == "latest-release"
        || version_id == "latest-snapshot"
    {
        return deps;
    }

    let mc = resolve_minecraft_version(versions_dir, version_id);
    if !mc.is_empty() {
        deps.insert("minecraft".to_string(), mc);
    }

    if let Some(idx) = version_id.find("-forge-") {
        deps.insert(
            "forge".to_string(),
            version_id[idx + "-forge-".len()..].to_string(),
        );
    } else if let Some(rest) = version_id.strip_prefix("fabric-loader-") {
        if let Some(last_dash) = rest.rfind('-') {
            if last_dash > 0 {
                deps.insert("fabric-loader".to_string(), rest[..last_dash].to_string());
            }
        }
    } else if let Some(rest) = version_id.strip_prefix("quilt-loader-") {
        if let Some(last_dash) = rest.rfind('-') {
            if last_dash > 0 {
                deps.insert("quilt-loader".to_string(), rest[..last_dash].to_string());
            }
        }
    } else if let Some(neo) = version_id.strip_prefix("neoforge-") {
        deps.insert("neoforge".to_string(), neo.to_string());
    }

    deps
}

pub fn detect_dependencies_json(versions_dir: &str, version_id: &str) -> String {
    let deps = detect_dependencies(versions_dir, version_id);
    serde_json::to_string(&deps).unwrap_or_else(|_| "{}".to_string())
}


pub fn join_loaders(loaders_json: &str) -> Option<String> {
    let arr: Vec<serde_json::Value> = serde_json::from_str(loaders_json).ok()?;
    let mut out = Vec::new();
    for item in arr {
        if let Some(s) = item.as_str() {
            let mut chars = s.chars();
            if let Some(first) = chars.next() {
                let mut cap = first.to_uppercase().to_string();
                cap.push_str(chars.as_str());
                out.push(cap);
            }
        }
    }
    if out.is_empty() { None } else { Some(out.join(", ")) }
}

pub fn resolve_mrpack_loader_json(deps_json: &str) -> Option<String> {
    let deps: BTreeMap<String, String> = serde_json::from_str(deps_json).ok()?;
    let mc = deps.get("minecraft")?;
    let (loader, loader_ver) = if let Some(v) = deps.get("forge") {
        ("forge", v.as_str())
    } else if let Some(v) = deps.get("fabric-loader") {
        ("fabric", v.as_str())
    } else if let Some(v) = deps.get("quilt-loader") {
        ("quilt", v.as_str())
    } else if let Some(v) = deps.get("neoforge") {
        ("neoforge", v.as_str())
    } else if deps.len() == 1 {
        ("vanilla", "")
    } else {
        return None;
    };
    Some(
        serde_json::json!({
            "loader": loader,
            "mcVersion": mc,
            "loaderVersion": loader_ver,
        })
        .to_string(),
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_detect_dependencies() {
        assert!(detect_dependencies("/nonexistent", "latest-release").is_empty());

        let fabric = detect_dependencies("/nonexistent", "fabric-loader-0.16.9-1.21.4");
        assert_eq!(fabric.get("fabric-loader").map(String::as_str), Some("0.16.9"));

        let forge = detect_dependencies("/nonexistent", "1.20.1-forge-47.3.0");
        assert_eq!(forge.get("forge").map(String::as_str), Some("47.3.0"));

        let neo = detect_dependencies("/nonexistent", "neoforge-21.1.72");
        assert_eq!(neo.get("neoforge").map(String::as_str), Some("21.1.72"));
    }
}
