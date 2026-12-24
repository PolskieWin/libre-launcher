use serde::{Deserialize, Serialize};
use sha1::{Digest as Sha1Digest, Sha1};
use sha2::Sha512;
use std::collections::{BTreeMap, HashMap};
use std::fs::{self, File};
use std::io::{self, Read, Write};
use std::path::Path;
use zip::write::SimpleFileOptions;
use zip::{CompressionMethod, ZipWriter};

#[derive(Debug, Serialize, Deserialize)]
pub struct HashPair {
    pub rel_path: String,
    pub sha1: String,
    pub sha512: String,
    pub file_size: u64,
}

#[derive(Debug, Serialize)]
pub struct IndexHashes {
    pub sha1: String,
    pub sha512: String,
}

#[derive(Debug, Serialize)]
pub struct IndexEnv {
    pub client: String,
    pub server: String,
}

#[derive(Debug, Serialize)]
pub struct IndexFile {
    pub path: String,
    pub hashes: IndexHashes,
    pub env: IndexEnv,
    pub downloads: Vec<String>,
    #[serde(rename = "fileSize")]
    pub file_size: u64,
}

#[derive(Debug, Serialize)]
pub struct ModrinthIndex {
    #[serde(rename = "formatVersion")]
    pub format_version: u32,
    pub game: String,
    #[serde(rename = "versionId")]
    pub version_id: String,
    pub name: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub summary: Option<String>,
    pub files: Vec<IndexFile>,
    pub dependencies: BTreeMap<String, String>,
}

#[derive(Debug, Serialize)]
pub struct ExportPlan {
    pub index_json: String,
    pub matched_count: usize,
    pub unmatched_rel_paths: Vec<String>,
}

/// Computes SHA-1 and SHA-512 of a file in a single streaming read pass.
pub fn hash_file_sha1_sha512(path: &Path) -> io::Result<(String, String, u64)> {
    let mut file = File::open(path)?;
    let mut sha1 = Sha1::new();
    let mut sha512 = Sha512::new();
    let mut buf = [0u8; 32 * 1024];
    let mut total = 0u64;
    loop {
        let n = file.read(&mut buf)?;
        if n == 0 {
            break;
        }
        sha1.update(&buf[..n]);
        sha512.update(&buf[..n]);
        total += n as u64;
    }
    Ok((
        hex::encode(sha1.finalize()),
        hex::encode(sha512.finalize()),
        total,
    ))
}

fn find_matching_file_url(version: &serde_json::Value, sha1_lower: &str) -> Option<String> {
    let files = version.get("files")?.as_array()?;
    let mut first_url: Option<String> = None;
    for entry in files {
        let url = entry.get("url").and_then(|v| v.as_str()).map(|s| s.to_string());
        if first_url.is_none() {
            first_url = url.clone();
        }
        if let Some(h) = entry
            .get("hashes")
            .and_then(|h| h.get("sha1"))
            .and_then(|v| v.as_str())
        {
            if h.eq_ignore_ascii_case(sha1_lower) {
                return url;
            }
        }
    }
    first_url
}

pub fn build_export_plan(
    pack_name: &str,
    pack_version: &str,
    pack_summary: Option<&str>,
    dependencies_json: &str,
    jars: &[HashPair],
    version_files_json: &str,
    projects_json: &str,
) -> ExportPlan {
    let versions_map: HashMap<String, serde_json::Value> =
        serde_json::from_str::<serde_json::Map<String, serde_json::Value>>(version_files_json)
            .map(|m| m.into_iter().map(|(k, v)| (k.to_lowercase(), v)).collect())
            .unwrap_or_default();

    let mut projects_map: HashMap<String, (String, String)> = HashMap::new();
    if let Ok(arr) = serde_json::from_str::<Vec<serde_json::Value>>(projects_json) {
        for p in arr {
            if let Some(id) = p.get("id").and_then(|v| v.as_str()) {
                let client = p
                    .get("client_side")
                    .and_then(|v| v.as_str())
                    .unwrap_or("required")
                    .to_string();
                let server = p
                    .get("server_side")
                    .and_then(|v| v.as_str())
                    .unwrap_or("required")
                    .to_string();
                projects_map.insert(id.to_string(), (client, server));
            }
        }
    }

    let dependencies: BTreeMap<String, String> =
        serde_json::from_str(dependencies_json).unwrap_or_default();

    let mut files = Vec::new();
    let mut unmatched_rel_paths = Vec::new();
    let mut matched_count = 0usize;

    for jar in jars {
        let sha1_lower = jar.sha1.to_lowercase();
        let version = versions_map.get(&sha1_lower);
        let url = version.and_then(|v| find_matching_file_url(v, &sha1_lower));

        match (version, url) {
            (Some(ver), Some(download_url)) => {
                matched_count += 1;
                let (client, server) = ver
                    .get("project_id")
                    .and_then(|v| v.as_str())
                    .and_then(|id| projects_map.get(id))
                    .cloned()
                    .unwrap_or_else(|| ("required".to_string(), "required".to_string()));

                files.push(IndexFile {
                    path: jar.rel_path.clone(),
                    hashes: IndexHashes {
                        sha1: jar.sha1.clone(),
                        sha512: jar.sha512.clone(),
                    },
                    env: IndexEnv { client, server },
                    downloads: vec![download_url],
                    file_size: jar.file_size,
                });
            }
            _ => unmatched_rel_paths.push(jar.rel_path.clone()),
        }
    }

    let version_id = {
        let t = pack_version.trim();
        if t.is_empty() {
            "1.0.0".to_string()
        } else {
            t.to_string()
        }
    };
    let summary = pack_summary
        .map(|s| s.trim())
        .filter(|s| !s.is_empty())
        .map(|s| s.to_string());

    let index = ModrinthIndex {
        format_version: 1,
        game: "minecraft".to_string(),
        version_id,
        name: pack_name.to_string(),
        summary,
        files,
        dependencies,
    };

    ExportPlan {
        index_json: serde_json::to_string(&index).unwrap_or_else(|_| "{}".to_string()),
        matched_count,
        unmatched_rel_paths,
    }
}

pub fn write_mrpack_zip(
    output_path: &Path,
    index_json: &str,
    overrides: &[(String, String)], // (rel_path, abs_path)
) -> io::Result<()> {
    if let Some(parent) = output_path.parent() {
        fs::create_dir_all(parent)?;
    }
    let file = File::create(output_path)?;
    let mut zip = ZipWriter::new(file);
    let opts = SimpleFileOptions::default().compression_method(CompressionMethod::Deflated);

    zip.start_file("modrinth.index.json", opts)
        .map_err(|e| io::Error::new(io::ErrorKind::Other, e))?;
    zip.write_all(index_json.as_bytes())?;

    let mut buf = [0u8; 32 * 1024];
    for (rel_path, abs_path) in overrides {
        let entry_name = format!("overrides/{}", rel_path.trim_start_matches('/'));
        zip.start_file(entry_name, opts)
            .map_err(|e| io::Error::new(io::ErrorKind::Other, e))?;
        let mut src = File::open(abs_path)?;
        loop {
            let n = src.read(&mut buf)?;
            if n == 0 {
                break;
            }
            zip.write_all(&buf[..n])?;
        }
    }

    zip.finish()
        .map_err(|e| io::Error::new(io::ErrorKind::Other, e))?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_build_export_plan_matches_and_falls_back() {
        let jars = vec![
            HashPair {
                rel_path: "mods/a.jar".to_string(),
                sha1: "aaa".to_string(),
                sha512: "a512".to_string(),
                file_size: 123,
            },
            HashPair {
                rel_path: "mods/local.jar".to_string(),
                sha1: "bbb".to_string(),
                sha512: "b512".to_string(),
                file_size: 456,
            },
        ];
        let version_files = r#"{
            "aaa": {
                "project_id": "proj1",
                "files": [
                    { "url": "https://cdn.modrinth.com/a.jar", "hashes": { "sha1": "AAA" } }
                ]
            }
        }"#;
        let projects = r#"[{"id":"proj1","client_side":"required","server_side":"optional"}]"#;
        let deps = r#"{"minecraft":"1.21.1"}"#;

        let plan = build_export_plan(
            "MyPack",
            "",
            Some("  cool pack "),
            deps,
            &jars,
            version_files,
            projects,
        );
        assert_eq!(plan.matched_count, 1);
        assert_eq!(plan.unmatched_rel_paths, vec!["mods/local.jar"]);
        assert!(plan.index_json.contains("\"versionId\":\"1.0.0\""));
        assert!(plan.index_json.contains("\"summary\":\"cool pack\""));
        assert!(plan.index_json.contains("\"server\":\"optional\""));
    }
}
