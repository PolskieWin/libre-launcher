use serde::Serialize;

#[derive(Debug, Serialize)]
pub struct ModrinthDependency {
    pub project_id: Option<String>,
    pub version_id: Option<String>,
    pub file_name: Option<String>,
    pub dependency_type: Option<String>,
}

#[derive(Debug, Serialize)]
pub struct ModrinthVersionEntry {
    pub name: String,
    pub id: String,
    pub mc_version: Option<String>,
    pub download_url: Option<String>,
    pub sha1: Option<String>,
    pub date: Option<String>,
    pub version_type: Option<String>,
    pub loaders: Option<String>,
    pub downloads: i64,
    pub dependencies: Vec<ModrinthDependency>,
}

fn capitalize_loader(s: &str) -> String {
    let mut chars = s.chars();
    match chars.next() {
        None => String::new(),
        Some(c) => c.to_uppercase().collect::<String>() + chars.as_str(),
    }
}

pub fn parse_mod_details(
    raw_array_json: &str,
    filter_mc_version: Option<&str>,
    filter_loader: Option<&str>,
) -> Vec<ModrinthVersionEntry> {
    let list: Vec<serde_json::Value> =
        serde_json::from_str(raw_array_json).unwrap_or_default();

    let mut entries = Vec::new();
    for v in &list {
        if let Some(mc) = filter_mc_version.filter(|s| !s.is_empty()) {
            let matches = v
                .get("game_versions")
                .and_then(|g| g.as_array())
                .map_or(false, |arr| arr.iter().any(|el| el.as_str() == Some(mc)));
            if !matches {
                continue;
            }
        }
        if let Some(loader) = filter_loader.filter(|s| !s.is_empty()) {
            let matches = v
                .get("loaders")
                .and_then(|g| g.as_array())
                .map_or(false, |arr| {
                    arr.iter()
                        .any(|el| el.as_str().map_or(false, |s| s.eq_ignore_ascii_case(loader)))
                });
            if !matches {
                continue;
            }
        }

        let name = v
            .get("name")
            .and_then(|x| x.as_str())
            .unwrap_or_default()
            .to_string();
        let id = v
            .get("id")
            .and_then(|x| x.as_str())
            .unwrap_or_default()
            .to_string();
        let date = v
            .get("date_published")
            .and_then(|x| x.as_str())
            .map(|s| s.to_string());
        let version_type = v
            .get("version_type")
            .and_then(|x| x.as_str())
            .map(|s| s.to_string());
        let downloads = v
            .get("downloads")
            .and_then(|x| x.as_i64())
            .unwrap_or(-1);

        let loaders = v
            .get("loaders")
            .and_then(|x| x.as_array())
            .and_then(|arr| {
                let items: Vec<String> = arr
                    .iter()
                    .filter_map(|el| el.as_str().map(capitalize_loader))
                    .collect();
                if items.is_empty() {
                    None
                } else {
                    Some(items.join(", "))
                }
            });

        let mc_version = v
            .get("game_versions")
            .and_then(|x| x.as_array())
            .and_then(|arr| arr.first())
            .and_then(|el| el.as_str())
            .map(|s| s.to_string());

        let first_file = v
            .get("files")
            .and_then(|x| x.as_array())
            .and_then(|arr| arr.first());
        let download_url = first_file
            .and_then(|f| f.get("url"))
            .and_then(|x| x.as_str())
            .map(|s| s.to_string());
        let sha1 = first_file
            .and_then(|f| f.get("hashes"))
            .and_then(|h| h.get("sha1"))
            .and_then(|x| x.as_str())
            .map(|s| s.to_string());

        let mut dependencies = Vec::new();
        if let Some(deps) = v.get("dependencies").and_then(|x| x.as_array()) {
            for d in deps {
                dependencies.push(ModrinthDependency {
                    project_id: d.get("project_id").and_then(|x| x.as_str()).map(|s| s.to_string()),
                    version_id: d.get("version_id").and_then(|x| x.as_str()).map(|s| s.to_string()),
                    file_name: d.get("file_name").and_then(|x| x.as_str()).map(|s| s.to_string()),
                    dependency_type: d.get("dependency_type").and_then(|x| x.as_str()).map(|s| s.to_string()),
                });
            }
        }

        entries.push(ModrinthVersionEntry {
            name,
            id,
            mc_version,
            download_url,
            sha1,
            date,
            version_type,
            loaders,
            downloads,
            dependencies,
        });
    }

    entries
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_parse_mod_details_filters_and_maps() {
        let raw = r#"[
            {
                "name": "Sodium 0.6",
                "id": "v1",
                "game_versions": ["1.21.1"],
                "loaders": ["fabric", "quilt"],
                "date_published": "2026-01-01",
                "version_type": "release",
                "downloads": 9001,
                "files": [{"url": "https://cdn.modrinth.com/s.jar", "hashes": {"sha1": "abc"}}],
                "dependencies": [{"project_id": "p1", "dependency_type": "required"}]
            },
            {
                "name": "Sodium Forge",
                "id": "v2",
                "game_versions": ["1.20.4"],
                "loaders": ["forge"],
                "files": []
            }
        ]"#;

        let res = parse_mod_details(raw, Some("1.21.1"), Some("FABRIC"));
        assert_eq!(res.len(), 1);
        assert_eq!(res[0].name, "Sodium 0.6");
        assert_eq!(res[0].loaders.as_deref(), Some("Fabric, Quilt"));
        assert_eq!(res[0].sha1.as_deref(), Some("abc"));
        assert_eq!(res[0].dependencies.len(), 1);
    }
}
