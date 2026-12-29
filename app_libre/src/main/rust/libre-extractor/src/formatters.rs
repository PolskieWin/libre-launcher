use serde::Serialize;

const GLES_VERSION_PREFIX: &str = "OpenGL ES ";

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct GpuClassification {
    pub gles_major_version: i32,
    pub is_adreno: bool,
    pub is_adreno_500_lower: bool,
    pub is_arm: bool,
}

/// Short counts for downloads and favorites: 950, 1.2K, 159M, 2.3B.
pub fn format_compact_count(count: i64) -> String {
    if count < 1_000 {
        return count.to_string();
    }
    let (value, suffix) = if count < 1_000_000 {
        (count as f64 / 1_000.0, 'K')
    } else if count < 1_000_000_000 {
        (count as f64 / 1_000_000.0, 'M')
    } else {
        (count as f64 / 1_000_000_000.0, 'B')
    };
    if value >= 100.0 {
        return format!("{:.0}{}", value, suffix);
    }
    let text = format!("{:.1}", value);
    let trimmed = text.strip_suffix(".0").unwrap_or(&text);
    format!("{}{}", trimmed, suffix)
}

/// Human-readable play duration matching `PlayTimeTracker.formatDuration`.
pub fn format_play_duration(total_seconds: i64) -> String {
    if total_seconds < 60 {
        return "0m".to_string();
    }
    let minutes = total_seconds / 60;
    if minutes < 60 {
        return format!("{}m", minutes);
    }
    let hours = minutes / 60;
    let rem_minutes = minutes % 60;
    if rem_minutes == 0 {
        format!("{}h", hours)
    } else {
        format!("{}h {}m", hours, rem_minutes)
    }
}

/// Parses GLES major version and classifies vendor/renderer matching `GpuUtils`.
pub fn classify_gpu(
    vendor: &str,
    renderer: &str,
    version_str: &str,
    context_gl_version: i32,
) -> GpuClassification {
    let trimmed = version_str
        .strip_prefix(GLES_VERSION_PREFIX)
        .unwrap_or(version_str);
    let parsed_major = trimmed
        .find('.')
        .map(|dot| trimmed[..dot].trim())
        .and_then(|s| s.parse::<i32>().ok())
        .unwrap_or(2);
    let gles_major_version = parsed_major.min(context_gl_version);

    let vendor_l = vendor.to_ascii_lowercase();
    let renderer_l = renderer.to_ascii_lowercase();
    let is_adreno = renderer_l.contains("adreno")
        || renderer_l.contains("turnip")
        || renderer_l.contains("freedreno")
        || vendor_l.contains("qualcomm");
    let is_adreno_500_lower = is_adreno
        && (renderer_l.contains("adreno (tm) 5")
            || renderer_l.contains("adreno (tm) 4")
            || renderer_l.contains("adreno (tm) 3")
            || renderer_l.contains("adreno (tm) 2"));
    let is_arm = (renderer_l.contains("mali") || renderer_l.contains("immortalis"))
        && vendor_l.contains("arm");

    GpuClassification {
        gles_major_version,
        is_adreno,
        is_adreno_500_lower,
        is_arm,
    }
}

/// Compares an ISO date/datetime (`YYYY-MM-DD...`) against `(year, month_zero_based, day)`.
/// Returns `false` if parsing fails.
pub fn is_iso_date_before(release_time: &str, year: i32, month_zero_based: i32, day: i32) -> bool {
    let date_part = release_time
        .split('T')
        .next()
        .unwrap_or(release_time)
        .trim();
    let mut parts = date_part.split('-');
    let (Some(y_s), Some(m_s), Some(d_s), None) =
        (parts.next(), parts.next(), parts.next(), parts.next())
    else {
        return false;
    };
    let (Ok(y), Ok(m), Ok(d)) = (
        y_s.parse::<i32>(),
        m_s.parse::<i32>(),
        d_s.parse::<i32>(),
    ) else {
        return false;
    };
    if !(1..=12).contains(&m) || !(1..=31).contains(&d) {
        return false;
    }
    (y, m - 1, d) < (year, month_zero_based, day)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn compact_count_formatting() {
        assert_eq!(format_compact_count(0), "0");
        assert_eq!(format_compact_count(950), "950");
        assert_eq!(format_compact_count(1_000), "1K");
        assert_eq!(format_compact_count(1_200), "1.2K");
        assert_eq!(format_compact_count(125_400), "125K");
        assert_eq!(format_compact_count(275_000_000), "275M");
        assert_eq!(format_compact_count(1_500_000_000), "1.5B");
    }

    #[test]
    fn play_duration_formatting() {
        assert_eq!(format_play_duration(0), "0m");
        assert_eq!(format_play_duration(59), "0m");
        assert_eq!(format_play_duration(60), "1m");
        assert_eq!(format_play_duration(3599), "59m");
        assert_eq!(format_play_duration(3600), "1h");
        assert_eq!(format_play_duration(3660), "1h 1m");
        assert_eq!(format_play_duration(7380), "2h 3m");
    }

    #[test]
    fn gpu_classification_cases() {
        let adreno530 = classify_gpu("Qualcomm", "Adreno (TM) 530", "OpenGL ES 3.2 V@145", 3);
        assert_eq!(adreno530.gles_major_version, 3);
        assert!(adreno530.is_adreno);
        assert!(adreno530.is_adreno_500_lower);
        assert!(!adreno530.is_arm);

        let adreno740 = classify_gpu("Qualcomm", "Adreno (TM) 740", "OpenGL ES 3.2", 2);
        assert_eq!(adreno740.gles_major_version, 2);
        assert!(adreno740.is_adreno);
        assert!(!adreno740.is_adreno_500_lower);

        let mali = classify_gpu("ARM", "Mali-G710", "OpenGL ES 3.2", 3);
        assert!(mali.is_arm);
        assert!(!mali.is_adreno);

        let unknown = classify_gpu("<Unknown>", "<Unknown>", "invalid", 3);
        assert_eq!(unknown.gles_major_version, 2);
        assert!(!unknown.is_adreno);
        assert!(!unknown.is_arm);
    }

    #[test]
    fn iso_date_comparison() {
        assert!(is_iso_date_before("2013-07-01T12:00:00+00:00", 2013, 7, 1)); // month 7 == August
        assert!(!is_iso_date_before("2013-08-01T00:00:00Z", 2013, 7, 1));
        assert!(is_iso_date_before("2013-07-31", 2013, 7, 1));
        assert!(!is_iso_date_before("invalid-date", 2020, 0, 1));
    }
}
