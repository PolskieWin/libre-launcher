use serde::{Deserialize, Serialize};

const INTERNAL_RUNTIMES: &[(i32, &str, &str)] = &[
    (8, "Internal", "components/jre"),
    (17, "Internal-17", "components/jre-new"),
    (21, "Internal-21", "components/jre-21"),
    (25, "Internal-25", "components/jre-25"),
];

pub fn mc_version_for_neoforge(neo_version: &str) -> String {
    let Some(first_index) = neo_version.find('.') else {
        return neo_version.to_string();
    };
    let second_index = neo_version[first_index + 1..]
        .find('.')
        .map(|i| first_index + 1 + i);

    let Ok(first_num) = neo_version[..first_index].parse::<i32>() else {
        return neo_version.to_string();
    };

    if first_num >= 26 {
        let Some(second_idx) = second_index else {
            let mut end = first_index + 1;
            let bytes = neo_version.as_bytes();
            while end < bytes.len() && bytes[end].is_ascii_digit() {
                end += 1;
            }
            return neo_version[..end].to_string();
        };
        let third_start = second_idx + 1;
        let bytes = neo_version.as_bytes();
        let mut third_end = third_start;
        while third_end < bytes.len() && bytes[third_end].is_ascii_digit() {
            third_end += 1;
        }
        let hotfix = &neo_version[third_start..third_end];
        let mut mc_version = neo_version[..second_idx].to_string();
        if let Ok(hf) = hotfix.parse::<i32>() {
            if hf != 0 {
                mc_version.push('.');
                mc_version.push_str(hotfix);
            }
        }
        return mc_version;
    }

    match second_index {
        None => format!("1.{}", neo_version),
        Some(second_idx) => format!("1.{}", &neo_version[..second_idx]),
    }
}

fn parse_leading_int(s: &str) -> i32 {
    let end = s
        .as_bytes()
        .iter()
        .position(|b| !b.is_ascii_digit())
        .unwrap_or(s.len());
    if end == 0 {
        0
    } else {
        s[..end].parse::<i32>().unwrap_or(0)
    }
}

fn parse_tag_number(s: &str) -> Option<i32> {
    let lower = s.to_ascii_lowercase();
    for tag in ["snapshot", "pre", "rc"] {
        let mut search_from = 0;
        while let Some(pos) = lower[search_from..].find(tag) {
            let start = search_from + pos + tag.len();
            let rest = lower[start..].trim_start_matches(|c: char| c.is_ascii_whitespace() || c == '-');
            let end = rest
                .as_bytes()
                .iter()
                .position(|b| !b.is_ascii_digit())
                .unwrap_or(rest.len());
            if end > 0 {
                if let Ok(num) = rest[..end].parse::<i32>() {
                    return Some(num);
                }
            }
            search_from = start;
        }
    }
    None
}

pub fn parse_comparable_version(raw: &str) -> Option<(i32, i32, i32)> {
    let trimmed = raw.trim();
    if trimmed.len() >= 6 {
        let b = trimmed.as_bytes();
        if b[0].is_ascii_digit()
            && b[1].is_ascii_digit()
            && (b[2] == b'w' || b[2] == b'W')
            && b[3].is_ascii_digit()
            && b[4].is_ascii_digit()
            && b[5].is_ascii_alphabetic()
        {
            let year = trimmed[0..2].parse::<i32>().ok()?;
            let week = trimmed[3..5].parse::<i32>().ok()?;
            let sub = (b[5].to_ascii_lowercase() - b'a') as i32 + 1;
            return Some((year, week, sub));
        }
    }

    let mut parts = trimmed.split('.');
    let p0 = parts.next()?;
    let p1 = parts.next()?;
    let p2 = parts.next();

    let major = parse_leading_int(p0);
    let minor = parse_leading_int(p1);
    let patch = if let Some(third) = p2 {
        parse_leading_int(third)
    } else {
        parse_tag_number(p1).unwrap_or(0)
    };
    Some((major, minor, patch))
}

fn matches_version_prefix(s: &str, prefixes: &[&str], contains: &[&str]) -> bool {
    prefixes.iter().any(|p| s.starts_with(p)) || contains.iter().any(|c| s.contains(c))
}

pub fn detect_required_java_version(version_id: &str, inherits_from: &str) -> i32 {
    let id = version_id.to_ascii_lowercase();
    let mut inherits = inherits_from.to_ascii_lowercase();
    if let Some(neo) = id.strip_prefix("neoforge-") {
        inherits = mc_version_for_neoforge(neo).to_ascii_lowercase();
    }

    const J25_PREFIXES: &[&str] = &["26.", "26w"];
    const J25_CONTAINS: &[&str] = &["26.4"];
    const J21_PREFIXES: &[&str] = &["25.", "25w", "24.", "24w", "1.21", "1.20.5", "1.20.6"];
    const J17_PREFIXES: &[&str] = &["1.18", "1.19", "1.20"];
    const J16_PREFIXES: &[&str] = &["1.17"];

    if matches_version_prefix(&id, J25_PREFIXES, J25_CONTAINS)
        || matches_version_prefix(&inherits, J25_PREFIXES, J25_CONTAINS)
    {
        25
    } else if matches_version_prefix(&id, J21_PREFIXES, &[])
        || matches_version_prefix(&inherits, J21_PREFIXES, &[])
    {
        21
    } else if matches_version_prefix(&id, J17_PREFIXES, &[])
        || matches_version_prefix(&inherits, J17_PREFIXES, &[])
    {
        17
    } else if matches_version_prefix(&id, J16_PREFIXES, &[])
        || matches_version_prefix(&inherits, J16_PREFIXES, &[])
    {
        16
    } else {
        8
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct InstalledRuntimeEntry {
    pub name: String,
    pub java_version: i32,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct JreSelectionRequest {
    pub version_id: String,
    pub inherits_from: String,
    pub has_java_version: bool,
    pub declared_java_major: i32,
    pub declared_component: String,
    pub profile_runtime_name: String,
    pub profile_runtime_major: i32,
    #[serde(default)]
    pub installed_runtimes: Vec<InstalledRuntimeEntry>,
    pub stripped_mode: bool,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct JreSelectionPlan {
    pub inferred_java_major: i32,
    pub action: String,
    pub selected_name: String,
    pub internal_path: String,
    pub internal_major: i32,
    pub required_major: i32,
}

fn find_internal_by_name(name: &str) -> Option<(i32, &'static str, &'static str)> {
    INTERNAL_RUNTIMES
        .iter()
        .copied()
        .find(|&(_, n, _)| n == name)
}

pub fn plan_jre_selection(req: &JreSelectionRequest) -> JreSelectionPlan {
    let mut inferred_java_major = 0;
    let required_major;
    let component;

    if !req.has_java_version || req.declared_java_major <= 0 {
        let detected = detect_required_java_version(&req.version_id, &req.inherits_from);
        if detected > 8 {
            inferred_java_major = detected;
            required_major = detected;
            component = "java-runtime-alpha";
        } else {
            required_major = 8;
            component = "jre-legacy";
        }
    } else {
        required_major = req.declared_java_major;
        component = req.declared_component.as_str();
    }

    if component.eq_ignore_ascii_case("jre-legacy") || required_major == 8 {
        if req.profile_runtime_major == 8 {
            let (internal_major, internal_path) = match find_internal_by_name(&req.profile_runtime_name) {
                Some((maj, _, path)) => (maj, path.to_string()),
                None => (0, String::new()),
            };
            return JreSelectionPlan {
                inferred_java_major,
                action: "keep_current".to_string(),
                selected_name: req.profile_runtime_name.clone(),
                internal_path,
                internal_major,
                required_major: 8,
            };
        }
        if let Some(inst) = req.installed_runtimes.iter().find(|r| r.java_version == 8) {
            let (internal_major, internal_path) = match find_internal_by_name(&inst.name) {
                Some((maj, _, path)) => (maj, path.to_string()),
                None => (0, String::new()),
            };
            return JreSelectionPlan {
                inferred_java_major,
                action: "select".to_string(),
                selected_name: inst.name.clone(),
                internal_path,
                internal_major,
                required_major: 8,
            };
        }
        if req.stripped_mode {
            return JreSelectionPlan {
                inferred_java_major,
                action: "fail".to_string(),
                selected_name: String::new(),
                internal_path: String::new(),
                internal_major: 0,
                required_major: 8,
            };
        }
        return JreSelectionPlan {
            inferred_java_major,
            action: "select".to_string(),
            selected_name: "Internal".to_string(),
            internal_path: "components/jre".to_string(),
            internal_major: 8,
            required_major: 8,
        };
    }

    if req.profile_runtime_major > 0 && req.profile_runtime_major >= required_major {
        let (internal_major, internal_path) = match find_internal_by_name(&req.profile_runtime_name) {
            Some((maj, _, path)) => (maj, path.to_string()),
            None => (0, String::new()),
        };
        return JreSelectionPlan {
            inferred_java_major,
            action: "keep_current".to_string(),
            selected_name: req.profile_runtime_name.clone(),
            internal_path,
            internal_major,
            required_major,
        };
    }

    let mut best_installed: Option<(&InstalledRuntimeEntry, i32)> = None;
    for r in &req.installed_runtimes {
        if r.java_version < required_major {
            continue;
        }
        let delta = r.java_version - required_major;
        if delta == 0 {
            best_installed = Some((r, 0));
            break;
        }
        if best_installed.map(|(_, d)| delta < d).unwrap_or(true) {
            best_installed = Some((r, delta));
        }
    }

    let mut best_internal: Option<((i32, &'static str, &'static str), i32)> = None;
    for &r in INTERNAL_RUNTIMES {
        if req.stripped_mode && r.0 < 21 {
            continue;
        }
        if r.0 < required_major {
            continue;
        }
        let delta = r.0 - required_major;
        if delta == 0 {
            best_internal = Some((r, 0));
            break;
        }
        if best_internal.map(|(_, d)| delta < d).unwrap_or(true) {
            best_internal = Some((r, delta));
        }
    }

    // Internal runtimes win ties, matching MathUtils.objectMin(nearestInternal, nearestInstalled)
    let pick_internal = match (best_internal, best_installed) {
        (Some((_, di)), Some((_, ds))) => Some(di <= ds),
        (Some(_), None) => Some(true),
        (None, Some(_)) => Some(false),
        (None, None) => None,
    };

    match pick_internal {
        None => JreSelectionPlan {
            inferred_java_major,
            action: "fail".to_string(),
            selected_name: String::new(),
            internal_path: String::new(),
            internal_major: 0,
            required_major,
        },
        Some(true) => {
            let (maj, name, path) = best_internal.unwrap().0;
            JreSelectionPlan {
                inferred_java_major,
                action: "select".to_string(),
                selected_name: name.to_string(),
                internal_path: path.to_string(),
                internal_major: maj,
                required_major,
            }
        }
        Some(false) => {
            let inst = best_installed.unwrap().0;
            let (internal_major, internal_path) = match find_internal_by_name(&inst.name) {
                Some((maj, _, path)) => (maj, path.to_string()),
                None => (0, String::new()),
            };
            JreSelectionPlan {
                inferred_java_major,
                action: "select".to_string(),
                selected_name: inst.name.clone(),
                internal_path,
                internal_major,
                required_major,
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn neoforge_mc_version_mapping() {
        assert_eq!(mc_version_for_neoforge("21.1.8"), "1.21.1");
        assert_eq!(mc_version_for_neoforge("20.4"), "1.20.4");
        assert_eq!(mc_version_for_neoforge("26.1.0.10-beta"), "26.1");
        assert_eq!(mc_version_for_neoforge("26.1.1.3"), "26.1.1");
        assert_eq!(mc_version_for_neoforge("26.2-beta"), "26.2");
        assert_eq!(mc_version_for_neoforge("invalid"), "invalid");
    }

    #[test]
    fn comparable_version_parsing() {
        assert_eq!(parse_comparable_version("24w14a"), Some((24, 14, 1)));
        assert_eq!(parse_comparable_version("25W02B"), Some((25, 2, 2)));
        assert_eq!(parse_comparable_version("1.21.4"), Some((1, 21, 4)));
        assert_eq!(parse_comparable_version("1.20.0"), Some((1, 20, 0)));
        assert_eq!(parse_comparable_version("26.1-rc-2"), Some((26, 1, 2)));
        assert_eq!(parse_comparable_version("26.1 snapshot 3"), Some((26, 1, 3)));
        assert_eq!(parse_comparable_version("alpha"), None);
    }

    #[test]
    fn detects_java_version_and_selects_runtime() {
        assert_eq!(detect_required_java_version("neoforge-21.1.8", ""), 21);
        assert_eq!(detect_required_java_version("neoforge-26.1.0.5", ""), 25);
        assert_eq!(detect_required_java_version("26.4", ""), 25);
        assert_eq!(detect_required_java_version("26w01a", ""), 25);
        assert_eq!(detect_required_java_version("1.19.4", ""), 17);
        assert_eq!(detect_required_java_version("1.17.1", ""), 16);
        assert_eq!(detect_required_java_version("1.16.5", ""), 8);

        let req = JreSelectionRequest {
            version_id: "1.21.1".to_string(),
            inherits_from: "".to_string(),
            has_java_version: false,
            declared_java_major: 0,
            declared_component: "".to_string(),
            profile_runtime_name: "Internal-17".to_string(),
            profile_runtime_major: 17,
            installed_runtimes: vec![InstalledRuntimeEntry {
                name: "Custom-21".to_string(),
                java_version: 21,
            }],
            stripped_mode: false,
        };
        let plan = plan_jre_selection(&req);
        assert_eq!(plan.inferred_java_major, 21);
        assert_eq!(plan.action, "select");
        assert_eq!(plan.selected_name, "Internal-21");
        assert_eq!(plan.internal_path, "components/jre-21");

        let stripped_req = JreSelectionRequest {
            version_id: "1.19.4".to_string(),
            inherits_from: "".to_string(),
            has_java_version: true,
            declared_java_major: 17,
            declared_component: "java-runtime-gamma".to_string(),
            profile_runtime_name: "".to_string(),
            profile_runtime_major: 0,
            installed_runtimes: vec![InstalledRuntimeEntry {
                name: "Custom-19".to_string(),
                java_version: 19,
            }],
            stripped_mode: true,
        };
        let stripped_plan = plan_jre_selection(&stripped_req);
        assert_eq!(stripped_plan.action, "select");
        assert_eq!(stripped_plan.selected_name, "Custom-19");
        assert_eq!(stripped_plan.internal_major, 0);
    }

    #[test]
    fn selects_or_fails_jre8_when_missing() {
        // noruntime: 0 runtimes + MC 1.12.2 (no declared javaVersion) -> downloads JRE 8
        let noruntime_req = JreSelectionRequest {
            version_id: "1.12.2".to_string(),
            inherits_from: "".to_string(),
            has_java_version: false,
            declared_java_major: 0,
            declared_component: "".to_string(),
            profile_runtime_name: "".to_string(),
            profile_runtime_major: 0,
            installed_runtimes: vec![],
            stripped_mode: false,
        };
        let plan = plan_jre_selection(&noruntime_req);
        assert_eq!(plan.action, "select");
        assert_eq!(plan.selected_name, "Internal");
        assert_eq!(plan.internal_path, "components/jre");
        assert_eq!(plan.internal_major, 8);
        assert_eq!(plan.required_major, 8);

        // noruntime: declared jre-legacy with no JRE 8 installed -> downloads JRE 8
        let legacy_req = JreSelectionRequest {
            version_id: "1.12.2".to_string(),
            inherits_from: "".to_string(),
            has_java_version: true,
            declared_java_major: 8,
            declared_component: "jre-legacy".to_string(),
            profile_runtime_name: "Internal-17".to_string(),
            profile_runtime_major: 17,
            installed_runtimes: vec![InstalledRuntimeEntry {
                name: "Internal-17".to_string(),
                java_version: 17,
            }],
            stripped_mode: false,
        };
        let legacy_plan = plan_jre_selection(&legacy_req);
        assert_eq!(legacy_plan.action, "select");
        assert_eq!(legacy_plan.selected_name, "Internal");
        assert_eq!(legacy_plan.internal_path, "components/jre");
        assert_eq!(legacy_plan.internal_major, 8);

        // stripped mode: 0 runtimes + MC 1.12.2 -> fails cleanly with required_major = 8
        let stripped_req = JreSelectionRequest {
            version_id: "1.12.2".to_string(),
            inherits_from: "".to_string(),
            has_java_version: false,
            declared_java_major: 0,
            declared_component: "".to_string(),
            profile_runtime_name: "".to_string(),
            profile_runtime_major: 0,
            installed_runtimes: vec![],
            stripped_mode: true,
        };
        let stripped_plan = plan_jre_selection(&stripped_req);
        assert_eq!(stripped_plan.action, "fail");
        assert_eq!(stripped_plan.required_major, 8);

        // profile already on Java 8 -> keep_current with internal metadata
        let already_j8 = JreSelectionRequest {
            version_id: "1.12.2".to_string(),
            inherits_from: "".to_string(),
            has_java_version: true,
            declared_java_major: 8,
            declared_component: "jre-legacy".to_string(),
            profile_runtime_name: "Internal".to_string(),
            profile_runtime_major: 8,
            installed_runtimes: vec![InstalledRuntimeEntry {
                name: "Internal".to_string(),
                java_version: 8,
            }],
            stripped_mode: true,
        };
        let already_j8_plan = plan_jre_selection(&already_j8);
        assert_eq!(already_j8_plan.action, "keep_current");
        assert_eq!(already_j8_plan.selected_name, "Internal");
        assert_eq!(already_j8_plan.internal_path, "components/jre");
        assert_eq!(already_j8_plan.internal_major, 8);

        // declared_java_major <= 0 falls back to detect_required_java_version
        let zero_declared = JreSelectionRequest {
            version_id: "26.4".to_string(),
            inherits_from: "".to_string(),
            has_java_version: true,
            declared_java_major: 0,
            declared_component: "".to_string(),
            profile_runtime_name: "".to_string(),
            profile_runtime_major: 0,
            installed_runtimes: vec![],
            stripped_mode: false,
        };
        let zero_plan = plan_jre_selection(&zero_declared);
        assert_eq!(zero_plan.inferred_java_major, 25);
        assert_eq!(zero_plan.action, "select");
        assert_eq!(zero_plan.selected_name, "Internal-25");
        assert_eq!(zero_plan.internal_major, 25);

        // custom Java 8 installed while profile is empty -> selects custom Java 8 even in stripped mode
        let custom_j8 = JreSelectionRequest {
            version_id: "1.12.2".to_string(),
            inherits_from: "".to_string(),
            has_java_version: false,
            declared_java_major: 0,
            declared_component: "".to_string(),
            profile_runtime_name: "".to_string(),
            profile_runtime_major: 0,
            installed_runtimes: vec![InstalledRuntimeEntry {
                name: "Custom-8".to_string(),
                java_version: 8,
            }],
            stripped_mode: true,
        };
        let custom_plan = plan_jre_selection(&custom_j8);
        assert_eq!(custom_plan.action, "select");
        assert_eq!(custom_plan.selected_name, "Custom-8");
        assert_eq!(custom_plan.internal_major, 0);
    }
}
