use serde_json::Value;

const ALGO_SHA_1: i64 = 1;

pub fn check_required_file_fields(metadata_json: &str) -> Result<(), String> {
    let val: Value = serde_json::from_str(metadata_json)
        .map_err(|_| "File metadata is null or invalid JSON!".to_string())?;
    let Some(obj) = val.as_object() else {
        return Err("File metadata is null!".to_string());
    };
    let has_project_id = obj.contains_key("modId");
    let has_file_id = obj.contains_key("id");
    let has_length = obj.contains_key("fileLength");
    if !has_project_id || !has_file_id || !has_length {
        let mut msg = String::from("File metadata is mising the following fields:");
        if !has_project_id {
            msg.push_str(" modId");
        }
        if !has_file_id {
            msg.push_str(" id");
        }
        if !has_length {
            msg.push_str(" fileLength");
        }
        return Err(msg);
    }
    Ok(())
}

pub fn get_sha1_from_mod_data(metadata_json: &str) -> Option<String> {
    let val: Value = serde_json::from_str(metadata_json).ok()?;
    let hashes = val.get("hashes")?.as_array()?;
    for entry in hashes {
        let algo = entry.get("algo").and_then(|v| v.as_i64()).unwrap_or(-1);
        if algo == ALGO_SHA_1 {
            if let Some(s) = entry.get("value").and_then(|v| v.as_str()) {
                return Some(s.to_string());
            }
        }
    }
    None
}

pub fn verify_manifest(manifest_json: &str) -> bool {
    let Ok(val) = serde_json::from_str::<Value>(manifest_json) else {
        return false;
    };
    if val.get("manifestType").and_then(|v| v.as_str()) != Some("minecraftModpack") {
        return false;
    }
    if val.get("manifestVersion").and_then(|v| v.as_i64()) != Some(1) {
        return false;
    }
    let Some(mc) = val.get("minecraft").and_then(|v| v.as_object()) else {
        return false;
    };
    if mc.get("version").and_then(|v| v.as_str()).is_none() {
        return false;
    }
    mc.get("modLoaders")
        .and_then(|v| v.as_array())
        .map(|a| !a.is_empty())
        .unwrap_or(false)
}

pub fn build_edge_download_url(file_id: i64, file_name: &str) -> String {
    format!(
        "https://edge.forgecdn.net/files/{}/{}/{}",
        file_id / 1000,
        file_id % 1000,
        file_name
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_curseforge_helpers() {
        assert!(check_required_file_fields(r#"{"modId":1,"id":2,"fileLength":3}"#).is_ok());
        assert!(check_required_file_fields(r#"{"modId":1}"#).is_err());

        let sha1 = get_sha1_from_mod_data(
            r#"{"hashes":[{"algo":2,"value":"md5"},{"algo":1,"value":"abc123"}]}"#,
        );
        assert_eq!(sha1.as_deref(), Some("abc123"));

        assert!(verify_manifest(
            r#"{"manifestType":"minecraftModpack","manifestVersion":1,"minecraft":{"version":"1.20.1","modLoaders":[{"id":"forge-47.2.0"}]}}"#
        ));
        assert!(!verify_manifest(r#"{"manifestType":"other","manifestVersion":1}"#));

        assert_eq!(
            build_edge_download_url(4567890, "mod.jar"),
            "https://edge.forgecdn.net/files/4567/890/mod.jar"
        );
    }
}

use serde::Serialize;

#[derive(Debug, Serialize)]
pub struct CfDependency {
    pub mod_id: Option<String>,
    pub relation_type: Option<String>,
}

#[derive(Debug, Serialize)]
pub struct CfVersionEntry {
    pub version_name: String,
    pub version_id: String,
    pub mc_version: Option<String>,
    pub download_url: Option<String>,
    pub sha1: Option<String>,
    pub date: Option<String>,
    pub release_type: Option<String>,
    pub loaders: Option<String>,
    pub downloads: i64,
    pub dependencies: Vec<CfDependency>,
}

#[derive(Debug, Serialize)]
pub struct CfDetailsResult {
    pub all_restricted: bool,
    pub entries: Vec<CfVersionEntry>,
}

fn is_mc_version(s: &str) -> bool {
    let mut parts = s.split('.');
    let Some(a) = parts.next() else { return false };
    let Some(b) = parts.next() else { return false };
    let c = parts.next();
    if parts.next().is_some() {
        return false;
    }
    !a.is_empty()
        && a.bytes().all(|x| x.is_ascii_digit())
        && !b.is_empty()
        && b.bytes().all(|x| x.is_ascii_digit())
        && c.map_or(true, |p| !p.is_empty() && p.bytes().all(|x| x.is_ascii_digit()))
}

fn extract_sha1_from_value(v: &serde_json::Value) -> Option<String> {
    let hashes = v.get("hashes")?.as_array()?;
    for h in hashes {
        if h.get("algo").and_then(|a| a.as_i64()) == Some(1) {
            if let Some(val) = h.get("value").and_then(|s| s.as_str()) {
                return Some(val.to_string());
            }
        }
    }
    None
}

pub fn parse_mod_details(
    raw_array_json: &str,
    filter_mc_version: Option<&str>,
    filter_loader: Option<&str>,
) -> CfDetailsResult {
    let mut list: Vec<serde_json::Value> =
        serde_json::from_str(raw_array_json).unwrap_or_default();

    if let Some(mc) = filter_mc_version.filter(|s| !s.is_empty()) {
        list.retain(|v| {
            v.get("gameVersions")
                .and_then(|g| g.as_array())
                .map_or(false, |arr| arr.iter().any(|el| el.as_str() == Some(mc)))
        });
    }

    if let Some(loader) = filter_loader.filter(|s| !s.is_empty()) {
        list.retain(|v| {
            v.get("gameVersions")
                .and_then(|g| g.as_array())
                .map_or(false, |arr| {
                    arr.iter()
                        .any(|el| el.as_str().map_or(false, |s| s.eq_ignore_ascii_case(loader)))
                })
        });
    }

    if list.is_empty() {
        return CfDetailsResult {
            all_restricted: true,
            entries: Vec::new(),
        };
    }

    let all_restricted = list.iter().all(|v| {
        v.get("downloadUrl")
            .and_then(|u| u.as_str())
            .is_none()
    });
    if all_restricted {
        return CfDetailsResult {
            all_restricted: true,
            entries: Vec::new(),
        };
    }

    let mut entries = Vec::with_capacity(list.len());
    for v in &list {
        let version_name = v
            .get("displayName")
            .and_then(|x| x.as_str())
            .unwrap_or_default()
            .to_string();
        let version_id = v
            .get("id")
            .map(|x| {
                if let Some(s) = x.as_str() {
                    s.to_string()
                } else {
                    x.to_string()
                }
            })
            .unwrap_or_default();
        let download_url = v
            .get("downloadUrl")
            .and_then(|x| x.as_str())
            .map(|s| s.to_string());
        let date = v
            .get("fileDate")
            .and_then(|x| x.as_str())
            .map(|s| s.to_string());
        let downloads = v
            .get("downloadCount")
            .and_then(|x| x.as_i64())
            .unwrap_or(-1);
        let release_type = v.get("releaseType").and_then(|x| x.as_i64()).map(|id| {
            match id {
                1 => "release",
                2 => "beta",
                _ => "alpha",
            }
            .to_string()
        });

        let mut mc_version: Option<String> = None;
        let mut loaders = Vec::new();
        if let Some(gvs) = v.get("gameVersions").and_then(|x| x.as_array()) {
            for el in gvs {
                if let Some(gv) = el.as_str() {
                    if !is_mc_version(gv) {
                        if gv.eq_ignore_ascii_case("fabric")
                            || gv.eq_ignore_ascii_case("forge")
                            || gv.eq_ignore_ascii_case("quilt")
                            || gv.eq_ignore_ascii_case("neoforge")
                        {
                            loaders.push(gv.to_string());
                        }
                    } else if mc_version.is_none() {
                        mc_version = Some(gv.to_string());
                    }
                }
            }
        }
        let loaders = if loaders.is_empty() {
            None
        } else {
            Some(loaders.join(", "))
        };

        let mut dependencies = Vec::new();
        if let Some(deps) = v.get("dependencies").and_then(|x| x.as_array()) {
            for d in deps {
                let mod_id = d.get("modId").map(|x| {
                    x.as_str()
                        .map(|s| s.to_string())
                        .unwrap_or_else(|| x.to_string())
                });
                let relation_type = d.get("relationType").map(|x| {
                    x.as_str()
                        .map(|s| s.to_string())
                        .unwrap_or_else(|| x.to_string())
                });
                dependencies.push(CfDependency {
                    mod_id,
                    relation_type,
                });
            }
        }

        entries.push(CfVersionEntry {
            version_name,
            version_id,
            mc_version,
            download_url,
            sha1: extract_sha1_from_value(v),
            date,
            release_type,
            loaders,
            downloads,
            dependencies,
        });
    }

    CfDetailsResult {
        all_restricted: false,
        entries,
    }
}
