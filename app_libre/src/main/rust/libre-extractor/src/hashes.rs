use sha1::{Digest as Sha1Digest, Sha1};
use sha2::Sha512;
use std::fs::File;
use std::io::Read;

const MURMUR2_SEED: u32 = 1;
const MURMUR2_M: u32 = 0x5bd1_e995;
const MURMUR2_R: u32 = 24;

/// CurseForge-normalized Murmur2 (32-bit): strips 0x09, 0x0A, 0x0D, 0x20 bytes first.
pub fn murmur2_bytes(data: &[u8]) -> u32 {
    let filtered: Vec<u8> = data
        .iter()
        .copied()
        .filter(|&b| b != 0x09 && b != 0x0A && b != 0x0D && b != 0x20)
        .collect();

    let mut len = filtered.len() as u32;
    let mut h = MURMUR2_SEED ^ len;
    let mut i = 0usize;

    while len >= 4 {
        let mut k = (filtered[i] as u32)
            | ((filtered[i + 1] as u32) << 8)
            | ((filtered[i + 2] as u32) << 16)
            | ((filtered[i + 3] as u32) << 24);
        k = k.wrapping_mul(MURMUR2_M);
        k ^= k >> MURMUR2_R;
        k = k.wrapping_mul(MURMUR2_M);

        h = h.wrapping_mul(MURMUR2_M);
        h ^= k;

        i += 4;
        len -= 4;
    }

    match len {
        3 => {
            h ^= (filtered[i + 2] as u32) << 16;
            h ^= (filtered[i + 1] as u32) << 8;
            h ^= filtered[i] as u32;
            h = h.wrapping_mul(MURMUR2_M);
        }
        2 => {
            h ^= (filtered[i + 1] as u32) << 8;
            h ^= filtered[i] as u32;
            h = h.wrapping_mul(MURMUR2_M);
        }
        1 => {
            h ^= filtered[i] as u32;
            h = h.wrapping_mul(MURMUR2_M);
        }
        _ => {}
    }

    h ^= h >> 13;
    h = h.wrapping_mul(MURMUR2_M);
    h ^= h >> 15;
    h
}

pub fn murmur2_file(path: &str) -> Result<u32, String> {
    let mut file = File::open(path).map_err(|e| e.to_string())?;
    let mut buf = Vec::new();
    file.read_to_end(&mut buf).map_err(|e| e.to_string())?;
    Ok(murmur2_bytes(&buf))
}

fn sha1_file_bytes(path: &str) -> Result<Vec<u8>, String> {
    let mut file = File::open(path).map_err(|e| e.to_string())?;
    let mut hasher = Sha1::new();
    let mut buf = [0u8; 16 * 1024];
    loop {
        let n = file.read(&mut buf).map_err(|e| e.to_string())?;
        if n == 0 {
            break;
        }
        hasher.update(&buf[..n]);
    }
    Ok(hasher.finalize().to_vec())
}

fn sha512_file_bytes(path: &str) -> Result<Vec<u8>, String> {
    let mut file = File::open(path).map_err(|e| e.to_string())?;
    let mut hasher = Sha512::new();
    let mut buf = [0u8; 16 * 1024];
    loop {
        let n = file.read(&mut buf).map_err(|e| e.to_string())?;
        if n == 0 {
            break;
        }
        hasher.update(&buf[..n]);
    }
    Ok(hasher.finalize().to_vec())
}

pub fn sha512_hex(path: &str) -> Result<String, String> {
    Ok(hex::encode(sha512_file_bytes(path)?))
}

/// Compares a file's digest against `expected_hex`.
/// Returns `1` on match, `0` on mismatch, `-1` on invalid algorithm/hex or I/O error.
pub fn compare_file_hash(path: &str, expected_hex: &str, algo: &str) -> i32 {
    let wanted = match hex::decode(expected_hex.trim()) {
        Ok(b) => b,
        Err(_) => return -1,
    };
    let actual = match algo.to_ascii_uppercase().as_str() {
        "SHA-1" | "SHA1" => sha1_file_bytes(path),
        "SHA-512" | "SHA512" => sha512_file_bytes(path),
        _ => return -1,
    };
    match actual {
        Ok(bytes) => {
            if bytes == wanted {
                1
            } else {
                0
            }
        }
        Err(_) => -1,
    }
}

const B64_URL_TABLE: &[u8; 64] =
    b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";

fn encode_base64_url_no_pad(bytes: &[u8]) -> String {
    let mut out = String::with_capacity((bytes.len() * 4 + 2) / 3);
    let mut i = 0;
    while i < bytes.len() {
        let b0 = bytes[i] as u32;
        let has_b1 = i + 1 < bytes.len();
        let has_b2 = i + 2 < bytes.len();
        let b1 = if has_b1 { bytes[i + 1] as u32 } else { 0 };
        let b2 = if has_b2 { bytes[i + 2] as u32 } else { 0 };
        let triple = (b0 << 16) | (b1 << 8) | b2;

        out.push(B64_URL_TABLE[((triple >> 18) & 0x3F) as usize] as char);
        out.push(B64_URL_TABLE[((triple >> 12) & 0x3F) as usize] as char);
        if has_b1 {
            out.push(B64_URL_TABLE[((triple >> 6) & 0x3F) as usize] as char);
        }
        if has_b2 {
            out.push(B64_URL_TABLE[(triple & 0x3F) as usize] as char);
        }
        i += 3;
    }
    out
}

/// SHA-1 digest encoded with RFC 4648 URL-safe Base64 without padding (matches HashUtils.longHash).
pub fn sha1_url_safe_base64(input: &str) -> String {
    let mut hasher = Sha1::new();
    hasher.update(input.as_bytes());
    let digest = hasher.finalize();
    encode_base64_url_no_pad(&digest)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Write;
    use std::time::{SystemTime, UNIX_EPOCH};

    fn temp_path(label: &str) -> std::path::PathBuf {
        let nanos = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap()
            .as_nanos();
        std::env::temp_dir().join(format!("libre_hashes_{}_{}", label, nanos))
    }

    #[test]
    fn murmur2_strips_curseforge_whitespace() {
        let clean = murmur2_bytes(b"hello world");
        let dirty = murmur2_bytes(b"he\tll\no\r world ");
        assert_eq!(clean, dirty);
        assert_eq!(murmur2_bytes(b"helloworld"), clean);
        assert_eq!(murmur2_bytes(b""), 1_540_447_798u32);
    }

    #[test]
    fn murmur2_handles_tail_lengths() {
        assert_eq!(murmur2_bytes(b"a"), 626_045_324u32);
        assert_eq!(murmur2_bytes(b"ab"), 1_692_487_918u32);
        assert_eq!(murmur2_bytes(b"abc"), 1_621_425_345u32);
        assert_eq!(murmur2_bytes(b"abcd"), 3_376_380_438u32);
        assert_eq!(murmur2_bytes(b"test"), 0x9EF9_D837u32);
    }

    #[test]
    fn sha1_sha512_and_compare_file() {
        let path = temp_path("digest");
        {
            let mut f = File::create(&path).unwrap();
            f.write_all(b"abc").unwrap();
        }
        let p = path.to_str().unwrap();
        let sha1_abc = "a9993e364706816aba3e25717850c26c9cd0d89d";
        let sha512_abc = "ddaf35a193617abacc417349ae20413112e6fa4e89a97ea20a9eeee64b55d39a\
2192992a274fc1a836ba3c23a3feebbd454d4423643ce80e2a9ac94fa54ca49f";

        assert_eq!(sha512_hex(p).unwrap(), sha512_abc);
        assert_eq!(compare_file_hash(p, sha1_abc, "SHA-1"), 1);
        assert_eq!(compare_file_hash(p, sha512_abc, "SHA-512"), 1);
        assert_eq!(compare_file_hash(p, "0000", "SHA-1"), 0);
        assert_eq!(compare_file_hash(p, "not_hex!", "SHA-1"), -1);
        assert_eq!(compare_file_hash(p, sha1_abc, "MD5"), -1);
        assert_eq!(compare_file_hash("/nonexistent/path/xyz", sha1_abc, "SHA-1"), -1);

        let _ = std::fs::remove_file(&path);
    }

    #[test]
    fn sha1_url_safe_base64_matches_rfc4648() {
        // SHA-1("abc") = a9993e364706816aba3e25717850c26c9cd0d89d (20 bytes -> 27 chars no pad)
        assert_eq!(sha1_url_safe_base64("abc"), "qZk-NkcGgWq6PiVxeFDCbJzQ2J0");
        assert_eq!(sha1_url_safe_base64("abc").len(), 27);
        assert!(!sha1_url_safe_base64("abc").contains('='));
    }
}
