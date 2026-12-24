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
