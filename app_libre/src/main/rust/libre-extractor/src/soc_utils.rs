fn lookup_exact(key: &str) -> Option<&'static str> {
    match key {
        // Snapdragon 8 series
        "SM8850" => Some("Snapdragon 8 Elite Gen 5 (SM8850)"),
        "SM8750" => Some("Snapdragon 8 Elite (SM8750)"),
        "SM8735" => Some("Snapdragon 8s Gen 4 (SM8735)"),
        "SM8650" => Some("Snapdragon 8 Gen 3 (SM8650)"),
        "SM8635" => Some("Snapdragon 8s Gen 3 (SM8635)"),
        "SM8550" => Some("Snapdragon 8 Gen 2 (SM8550)"),
        "SM8475" => Some("Snapdragon 8+ Gen 1 (SM8475)"),
        "SM8450" => Some("Snapdragon 8 Gen 1 (SM8450)"),
        "SM8350" => Some("Snapdragon 888 (SM8350)"),
        "SM8250" => Some("Snapdragon 865 (SM8250)"),
        "SM8150" => Some("Snapdragon 855 (SM8150)"),
        "SDM845" => Some("Snapdragon 845 (SDM845)"),
        "SDM850" => Some("Snapdragon 850 (SDM850)"),
        "MSM8998" => Some("Snapdragon 835 (MSM8998)"),
        "MSM8996" => Some("Snapdragon 820 (MSM8996)"),

        // Snapdragon 7 series
        "SM7675" => Some("Snapdragon 7+ Gen 3 (SM7675)"),
        "SM7635" => Some("Snapdragon 7s Gen 3 (SM7635)"),
        "SM7550" => Some("Snapdragon 7 Gen 3 (SM7550)"),
        "SM7475" => Some("Snapdragon 7+ Gen 2 (SM7475)"),
        "SM7450" => Some("Snapdragon 7 Gen 1 (SM7450)"),
        "SM7435" => Some("Snapdragon 7s Gen 2 (SM7435)"),
        "SM7325" => Some("Snapdragon 778G (SM7325)"),
        "SM7225" => Some("Snapdragon 750G (SM7225)"),
        "SM7150" => Some("Snapdragon 730G (SM7150)"),
        "SM7125" => Some("Snapdragon 720G (SM7125)"),

        // Snapdragon 6 & 4 series
        "SM6450" => Some("Snapdragon 6 Gen 1 (SM6450)"),
        "SM6375" => Some("Snapdragon 695 (SM6375)"),
        "SM6225" => Some("Snapdragon 680 (SM6225)"),
        "SM6125" => Some("Snapdragon 665 (SM6125)"),
        "SM6115" => Some("Snapdragon 662 (SM6115)"),
        "SDM660" => Some("Snapdragon 660 (SDM660)"),
        "SDM636" => Some("Snapdragon 636 (SDM636)"),
        "SM4450" => Some("Snapdragon 4 Gen 2 (SM4450)"),
        "SM4375" => Some("Snapdragon 4 Gen 1 (SM4375)"),
        "SM4350" => Some("Snapdragon 480 (SM4350)"),
        "SM4250" => Some("Snapdragon 460 (SM4250)"),

        // Qualcomm platforms
        "cape" => Some("Snapdragon 8+ Gen 1 (cape)"),
        "taro" => Some("Snapdragon 8 Gen 1 (taro)"),
        "kalama" => Some("Snapdragon 8 Gen 2 (kalama)"),
        "cliffs" => Some("Snapdragon 8s Gen 3 (cliffs)"),
        "volcano" => Some("Snapdragon 7s Gen 3 (volcano)"),
        "pineapple" => Some("Snapdragon 8 Gen 3 (pineapple)"),
        "tuna" => Some("Snapdragon 8s Gen 4 (tuna)"),
        "sun" => Some("Snapdragon 8 Elite (sun)"),
        "canoe" => Some("Snapdragon 8 Elite Gen 5 (canoe)"),
        "lahaina" => Some("Snapdragon 888 (lahaina)"),
        "kona" => Some("Snapdragon 865 (kona)"),
        "msmnile" => Some("Snapdragon 855 (msmnile)"),

        // MediaTek
        "MT6991" => Some("Dimensity 9400 (MT6991)"),
        "MT6989" => Some("Dimensity 9300 (MT6989)"),
        "MT6985" => Some("Dimensity 9200 (MT6985)"),
        "MT6983" => Some("Dimensity 9000 (MT6983)"),
        "MT6897" => Some("Dimensity 8300 (MT6897)"),
        "MT6895" => Some("Dimensity 8100 (MT6895)"),
        "MT6893" => Some("Dimensity 1200 (MT6893)"),
        "MT6891" => Some("Dimensity 1100 (MT6891)"),
        "MT6886" => Some("Dimensity 7200 (MT6886)"),
        "MT6877" => Some("Dimensity 900 (MT6877)"),
        "MT6875" => Some("Dimensity 820 (MT6875)"),
        "MT6853" => Some("Dimensity 720 (MT6853)"),
        "MT6833" => Some("Dimensity 700 (MT6833)"),
        "MT6789" => Some("Helio G99 (MT6789)"),
        "MT6785" => Some("Helio G90/G95 (MT6785)"),
        "MT6769" => Some("Helio G80/G85 (MT6769)"),

        // Google Tensor
        "GS101" => Some("Google Tensor G1 (GS101)"),
        "GS201" => Some("Google Tensor G2 (GS201)"),
        "G5300" => Some("Google Tensor G3 (G5300)"),
        "G5400" => Some("Google Tensor G4 (G5400)"),
        "zuma" => Some("Google Tensor G3 (zuma)"),
        "zumapro" => Some("Google Tensor G4 (zumapro)"),
        "whitechapel" => Some("Google Tensor G1"),

        // Samsung Exynos
        "s5e9945" => Some("Exynos 2400 (s5e9945)"),
        "s5e9925" => Some("Exynos 2200 (s5e9925)"),
        "s5e9840" => Some("Exynos 2100 (s5e9840)"),
        "s5e9830" => Some("Exynos 990 (s5e9830)"),
        "s5e9820" => Some("Exynos 9820 (s5e9820)"),
        "s5e8845" => Some("Exynos 1480 (s5e8845)"),
        "s5e8835" => Some("Exynos 1380 (s5e8835)"),
        "s5e8825" => Some("Exynos 1280 (s5e8825)"),
        _ => None,
    }
}

pub fn lookup_soc_name(raw: &str) -> String {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return "ARM64 Processor".to_string();
    }
    if let Some(m) = lookup_exact(trimmed) {
        return m.to_string();
    }
    let upper = trimmed.to_ascii_uppercase();
    if let Some(m) = lookup_exact(&upper) {
        return m.to_string();
    }
    let lower = trimmed.to_ascii_lowercase();
    if let Some(m) = lookup_exact(&lower) {
        return m.to_string();
    }
    trimmed.to_string()
}

pub fn format_fake_cpuinfo(existing: Option<&str>, soc: &str, cpus: usize) -> String {
    let mut out = String::new();
    if let Some(src) = existing {
        for line in src.lines() {
            if line.starts_with("processor\t") || line.starts_with("processor ") {
                out.push_str(line);
                out.push('\n');
                out.push_str("model name\t: ");
                out.push_str(soc);
                out.push('\n');
            } else if !line.starts_with("model name") && !line.starts_with("Hardware") {
                out.push_str(line);
                out.push('\n');
            }
        }
        out.push_str("Hardware\t: ");
        out.push_str(soc);
        out.push('\n');
    } else {
        let count = if cpus == 0 { 8 } else { cpus };
        for i in 0..count {
            out.push_str(&format!(
                "processor\t: {}\nmodel name\t: {}\nFeatures\t: fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics fphp asimdhp cpuid asimdrdm jscvt fcma lrcpc dcpop sha3 sm3 sm4 asimddp sha512 sve asimdfhm dit uscat ilrcpc flagm ssbs sb paca pacg dcpodp sve2 sveaes svepmull svesha3 svesm4 flagm2 frint i8mm bf16 bti\nCPU implementer\t: 0x51\nCPU architecture: 8\nCPU variant\t: 0x1\nCPU part\t: 0x001\nCPU revision\t: 1\n\n",
                i, soc
            ));
        }
        out.push_str("Hardware\t: ");
        out.push_str(soc);
        out.push('\n');
    }
    out
}

fn ensure_non_empty_file(path: &std::path::Path, content: &str) -> bool {
    if path.exists() {
        let valid = std::fs::metadata(path)
            .map(|m| m.is_file() && m.len() > 0)
            .unwrap_or(false);
        if valid {
            return true;
        }
        let _ = std::fs::remove_file(path);
    }
    std::fs::write(path, content).is_ok()
}

pub fn setup_fake_proc_files(
    fake_proc_dir: &str,
    soc: &str,
    kernel_ver: &str,
    cpus: usize,
    now_sec: u64,
    uptime_sec: u64,
) -> bool {
    if fake_proc_dir.is_empty() {
        return false;
    }
    let dir = std::path::Path::new(fake_proc_dir);
    if std::fs::create_dir_all(dir).is_err() {
        return false;
    }

    let cpu_count = if cpus == 0 { 8 } else { cpus };
    let kver = if kernel_ver.is_empty() { "5.10.0" } else { kernel_ver };

    let version_content = format!(
        "Linux version {}-android (android-build@google) (Android clang version 14.0.6) #1 SMP PREEMPT\n",
        kver
    );
    let mut ok = ensure_non_empty_file(&dir.join("version"), &version_content);

    let mut stat_content = String::from("cpu  100000 5000 20000 8000000 10000 1000 2000 0 0 0\n");
    let per_cpu_user = 100000 / cpu_count;
    let per_cpu_idle = 8000000 / cpu_count;
    for i in 0..cpu_count {
        stat_content.push_str(&format!(
            "cpu{} {} 500 2000 {} 1000 100 200 0 0 0\n",
            i, per_cpu_user, per_cpu_idle
        ));
    }
    let btime = now_sec.saturating_sub(3600);
    stat_content.push_str(&format!(
        "intr 10000000 0 0 0 0 0 0 0\nctxt 50000000\nbtime {}\nprocesses 10000\nprocs_running 1\nprocs_blocked 0\nsoftirq 500000 0 0 0 0 0 0 0 0 0 0\n",
        btime
    ));
    ok &= ensure_non_empty_file(&dir.join("stat"), &stat_content);

    let uptime_content = format!("{}.00 {}.00\n", uptime_sec, uptime_sec.saturating_mul(4));
    ok &= ensure_non_empty_file(&dir.join("uptime"), &uptime_content);

    let existing_cpuinfo = std::fs::read_to_string("/proc/cpuinfo").ok();
    let cpuinfo = format_fake_cpuinfo(existing_cpuinfo.as_deref(), soc, cpu_count);
    ok &= std::fs::write(dir.join("cpuinfo"), cpuinfo).is_ok();
    ok
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_lookup_soc_name() {
        assert_eq!(lookup_soc_name("SM8450"), "Snapdragon 8 Gen 1 (SM8450)");
        assert_eq!(lookup_soc_name("sm8450"), "Snapdragon 8 Gen 1 (SM8450)");
        assert_eq!(lookup_soc_name("TARO"), "Snapdragon 8 Gen 1 (taro)");
        assert_eq!(lookup_soc_name("MT6897"), "Dimensity 8300 (MT6897)");
        assert_eq!(lookup_soc_name("  "), "ARM64 Processor");
        assert_eq!(lookup_soc_name("CustomChip"), "CustomChip");
    }

    #[test]
    fn test_format_fake_cpuinfo() {
        let out = format_fake_cpuinfo(Some("processor\t: 0\nmodel name\t: old\nBogoMIPS\t: 38.4\n"), "Snapdragon 8 Gen 1 (SM8450)", 8);
        assert!(out.contains("model name\t: Snapdragon 8 Gen 1 (SM8450)"));
        assert!(!out.contains("model name\t: old"));
        assert!(out.contains("Hardware\t: Snapdragon 8 Gen 1 (SM8450)"));
    }

    #[test]
    fn test_setup_fake_proc_files() {
        let dir = std::env::temp_dir().join(format!("libre_fake_proc_{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        assert!(setup_fake_proc_files(dir.to_str().unwrap(), "Snapdragon 8 Gen 2 (SM8550)", "6.1.0", 4, 10000, 250));
        let version = std::fs::read_to_string(dir.join("version")).unwrap();
        let stat = std::fs::read_to_string(dir.join("stat")).unwrap();
        let uptime = std::fs::read_to_string(dir.join("uptime")).unwrap();
        let cpuinfo = std::fs::read_to_string(dir.join("cpuinfo")).unwrap();
        assert!(version.contains("6.1.0-android"));
        assert!(stat.contains("cpu3 "));
        assert!(stat.contains("btime 6400"));
        assert_eq!(uptime, "250.00 1000.00\n");
        assert!(cpuinfo.contains("Hardware\t: Snapdragon 8 Gen 2 (SM8550)"));
        let _ = std::fs::remove_dir_all(&dir);
    }
}
