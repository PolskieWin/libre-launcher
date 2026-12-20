use jni::objects::{JClass, JObjectArray, JString};
use jni::sys::jintArray;
use jni::JNIEnv;
use rayon::prelude::*;
use sha1::{Digest, Sha1};
use sha2::{Sha256, Sha512};
use std::fs::File;
use std::io::Read;
use std::panic::{catch_unwind, AssertUnwindSafe};

#[derive(Debug, Clone)]
pub struct VerifyEntry {
    pub path: String,
    pub expected_hash: String,
    pub algorithm: String,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum HashAlgo {
    Sha1,
    Sha256,
    Sha512,
}

fn parse_algo(raw: &str) -> Option<HashAlgo> {
    match raw.trim().to_ascii_lowercase().as_str() {
        "sha1" | "sha-1" => Some(HashAlgo::Sha1),
        "sha256" | "sha-256" => Some(HashAlgo::Sha256),
        "sha512" | "sha-512" => Some(HashAlgo::Sha512),
        _ => None,
    }
}

fn verify_one(entry: &VerifyEntry) -> bool {
    if entry.path.is_empty() || entry.expected_hash.is_empty() {
        return false;
    }
    let Some(algo) = parse_algo(&entry.algorithm) else {
        return false;
    };
    let Ok(mut file) = File::open(&entry.path) else {
        return false;
    };
    let mut buf = [0u8; 64 * 1024];
    let computed_hex = match algo {
        HashAlgo::Sha1 => {
            let mut hasher = Sha1::new();
            loop {
                match file.read(&mut buf) {
                    Ok(0) => break,
                    Ok(n) => hasher.update(&buf[..n]),
                    Err(_) => return false,
                }
            }
            hex::encode(hasher.finalize())
        }
        HashAlgo::Sha256 => {
            let mut hasher = Sha256::new();
            loop {
                match file.read(&mut buf) {
                    Ok(0) => break,
                    Ok(n) => hasher.update(&buf[..n]),
                    Err(_) => return false,
                }
            }
            hex::encode(hasher.finalize())
        }
        HashAlgo::Sha512 => {
            let mut hasher = Sha512::new();
            loop {
                match file.read(&mut buf) {
                    Ok(0) => break,
                    Ok(n) => hasher.update(&buf[..n]),
                    Err(_) => return false,
                }
            }
            hex::encode(hasher.finalize())
        }
    };
    computed_hex.eq_ignore_ascii_case(entry.expected_hash.trim())
}

pub fn verify_batch_rust(entries: &[VerifyEntry]) -> Vec<i32> {
    if entries.is_empty() {
        return Vec::new();
    }
    let mut failed: Vec<i32> = entries
        .par_iter()
        .enumerate()
        .filter_map(|(idx, entry)| {
            if verify_one(entry) {
                None
            } else {
                Some(idx as i32)
            }
        })
        .collect();
    failed.sort_unstable();
    failed
}

fn read_string_array(env: &mut JNIEnv, arr: &JObjectArray) -> Option<Vec<String>> {
    let len = env.get_array_length(arr).ok()?;
    if len < 0 {
        return None;
    }
    let mut out = Vec::with_capacity(len as usize);
    for i in 0..len {
        let obj = env.get_object_array_element(arr, i).ok()?;
        if obj.is_null() {
            out.push(String::new());
            continue;
        }
        let jstr: JString = obj.into();
        let s: String = env.get_string(&jstr).ok()?.into();
        out.push(s);
    }
    Some(out)
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustVerifier_verifyBatch(
    mut env: JNIEnv,
    _class: JClass,
    paths: JObjectArray,
    expected_hashes: JObjectArray,
    algorithms: JObjectArray,
) -> jintArray {
    let result = catch_unwind(AssertUnwindSafe(|| {
        if paths.is_null() || expected_hashes.is_null() || algorithms.is_null() {
            return None;
        }
        let path_vec = read_string_array(&mut env, &paths)?;
        let hash_vec = read_string_array(&mut env, &expected_hashes)?;
        let algo_vec = read_string_array(&mut env, &algorithms)?;
        if path_vec.len() != hash_vec.len() || path_vec.len() != algo_vec.len() {
            return None;
        }
        let entries: Vec<VerifyEntry> = path_vec
            .into_iter()
            .zip(hash_vec)
            .zip(algo_vec)
            .map(|((path, expected_hash), algorithm)| VerifyEntry {
                path,
                expected_hash,
                algorithm,
            })
            .collect();
        let failed = verify_batch_rust(&entries);
        let jarr = env.new_int_array(failed.len() as i32).ok()?;
        if !failed.is_empty() {
            env.set_int_array_region(&jarr, 0, &failed).ok()?;
        }
        Some(jarr.into_raw())
    }));

    match result {
        Ok(Some(raw)) => raw,
        _ => std::ptr::null_mut(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::fs;
    use std::io::Write;

    #[test]
    fn verifies_sha1_sha256_sha512_corrupt_missing_and_bad_algo() {
        let base = std::env::temp_dir().join(format!("libre_verify_test_{}", std::process::id()));
        let _ = fs::remove_dir_all(&base);
        fs::create_dir_all(&base).unwrap();

        let payload = b"Libre Launcher integrity check payload";
        let valid_path = base.join("valid.bin");
        let corrupt_path = base.join("corrupt.bin");
        let missing_path = base.join("missing.bin");

        {
            let mut f = File::create(&valid_path).unwrap();
            f.write_all(payload).unwrap();
        }
        {
            let mut f = File::create(&corrupt_path).unwrap();
            f.write_all(b"tampered payload").unwrap();
        }

        let sha1_hex = hex::encode(Sha1::digest(payload));
        let sha256_hex = hex::encode(Sha256::digest(payload));
        let sha512_hex = hex::encode(Sha512::digest(payload));

        let entries = vec![
            VerifyEntry {
                path: valid_path.to_string_lossy().to_string(),
                expected_hash: sha1_hex.to_uppercase(),
                algorithm: "SHA-1".to_string(),
            },
            VerifyEntry {
                path: valid_path.to_string_lossy().to_string(),
                expected_hash: sha256_hex,
                algorithm: "sha256".to_string(),
            },
            VerifyEntry {
                path: valid_path.to_string_lossy().to_string(),
                expected_hash: sha512_hex,
                algorithm: "SHA-512".to_string(),
            },
            VerifyEntry {
                path: corrupt_path.to_string_lossy().to_string(),
                expected_hash: sha1_hex.clone(),
                algorithm: "sha1".to_string(),
            },
            VerifyEntry {
                path: missing_path.to_string_lossy().to_string(),
                expected_hash: sha1_hex.clone(),
                algorithm: "sha1".to_string(),
            },
            VerifyEntry {
                path: valid_path.to_string_lossy().to_string(),
                expected_hash: sha1_hex,
                algorithm: "md5".to_string(),
            },
        ];

        let failed = verify_batch_rust(&entries);
        assert_eq!(failed, vec![3, 4, 5]);

        let _ = fs::remove_dir_all(&base);
    }

    #[test]
    fn empty_batch_returns_empty() {
        assert!(verify_batch_rust(&[]).is_empty());
    }
}
