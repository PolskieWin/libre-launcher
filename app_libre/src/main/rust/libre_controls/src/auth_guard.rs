//! Native fail-closed authentication guard for Libre Launcher.
//! Implements SHA-256, HMAC-SHA256, per-install key derivation, account sealing/verification,
//! hardened Minecraft JWT validation, keyed single-use launch tickets, and forbidden JVM arg
//! blocking with zero external crate dependencies.

use std::ffi::CStr;
use std::fs::{self, File, OpenOptions};
use std::io::{Read, Write};
use std::os::raw::c_char;
use std::os::unix::fs::OpenOptionsExt;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::path::Path;
use std::ptr;
use std::sync::atomic::{compiler_fence, Ordering};
use std::sync::Mutex;
use std::thread;
use std::time::{Duration, Instant};

const AUTH_KEY_LEN: usize = 32;
const AUTH_TICKET_TTL: Duration = Duration::from_secs(120);
const AUTH_KEY_FILE_NAME: &str = ".libre_auth.key";
const AUTH_JWT_MIN_LEN: usize = 100;
const AUTH_JWT_MAX_LEN: usize = 8192;
const AUTH_EXP_MIN: i64 = 1_700_000_000;
const AUTH_EXP_MAX: i64 = 4_102_444_800;

// Masked AUTH_PEPPER: byte[i] ^ (((i * 0x5d) + 0xa3) & 0xff).
// Keeps the literal 32-byte domain separation pepper out of contiguous .rodata.
const MASKED_PEPPER: [u8; 32] = [
    0xdf, 0x31, 0xc7, 0x5e, 0x45, 0x7f, 0xbe, 0xf6,
    0x98, 0x4f, 0x00, 0x6c, 0x76, 0x7c, 0x4a, 0x4c,
    0xc2, 0xb4, 0x23, 0x17, 0xcf, 0x83, 0xe0, 0x04,
    0x6d, 0x3a, 0x48, 0x92, 0xd6, 0x58, 0x22, 0x85,
];

const SHA256_K: [u32; 64] = [
    0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
    0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
    0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
    0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
    0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
    0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
    0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
    0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2,
];

// ------------------------------------------------------------------ Zeroization & Constant-Time Helpers

#[inline(never)]
pub fn zeroize_bytes(buf: &mut [u8]) {
    for b in buf.iter_mut() {
        unsafe {
            ptr::write_volatile(b, 0);
        }
    }
    compiler_fence(Ordering::SeqCst);
}

pub struct SecretBuf<const N: usize>([u8; N]);

impl<const N: usize> SecretBuf<N> {
    pub const fn zeroed() -> Self {
        Self([0u8; N])
    }

    pub const fn from_array(arr: [u8; N]) -> Self {
        Self(arr)
    }

    pub fn as_slice(&self) -> &[u8] {
        &self.0
    }

    pub fn as_mut_slice(&mut self) -> &mut [u8] {
        &mut self.0
    }

    pub fn clear(&mut self) {
        zeroize_bytes(&mut self.0);
    }
}

impl<const N: usize> Drop for SecretBuf<N> {
    fn drop(&mut self) {
        self.clear();
    }
}

#[inline(never)]
pub fn ct_eq(a: &[u8], b: &[u8]) -> bool {
    if a.len() != b.len() {
        return false;
    }
    let mut diff: u8 = 0;
    for i in 0..a.len() {
        diff |= a[i] ^ b[i];
    }
    diff == 0
}

fn unmask_pepper() -> SecretBuf<32> {
    let mut out = SecretBuf::zeroed();
    for (i, slot) in out.as_mut_slice().iter_mut().enumerate() {
        let mask = (i as u8).wrapping_mul(0x5d).wrapping_add(0xa3);
        *slot = MASKED_PEPPER[i] ^ mask;
    }
    out
}

pub fn to_hex_lower(bytes: &[u8]) -> String {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut out = String::with_capacity(bytes.len() * 2);
    for &b in bytes {
        out.push(HEX[(b >> 4) as usize] as char);
        out.push(HEX[(b & 0x0f) as usize] as char);
    }
    out
}

fn read_os_random(out: &mut [u8]) -> bool {
    let mut file = match File::open("/dev/urandom") {
        Ok(f) => f,
        Err(_) => return false,
    };
    file.read_exact(out).is_ok()
}

// ------------------------------------------------------------------ SHA-256 & HMAC-SHA256

struct Sha256 {
    state: [u32; 8],
    bitlen: u64,
    data: [u8; 64],
    datalen: usize,
}

impl Sha256 {
    fn new() -> Self {
        Self {
            state: [
                0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a,
                0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19,
            ],
            bitlen: 0,
            data: [0u8; 64],
            datalen: 0,
        }
    }

    fn transform(&mut self, block: &[u8; 64]) {
        let mut w = [0u32; 64];
        for i in 0..16 {
            w[i] = u32::from_be_bytes([
                block[i * 4],
                block[i * 4 + 1],
                block[i * 4 + 2],
                block[i * 4 + 3],
            ]);
        }
        for i in 16..64 {
            let s0 = w[i - 15].rotate_right(7) ^ w[i - 15].rotate_right(18) ^ (w[i - 15] >> 3);
            let s1 = w[i - 2].rotate_right(17) ^ w[i - 2].rotate_right(19) ^ (w[i - 2] >> 10);
            w[i] = w[i - 16]
                .wrapping_add(s0)
                .wrapping_add(w[i - 7])
                .wrapping_add(s1);
        }

        let mut a = self.state[0];
        let mut b = self.state[1];
        let mut c = self.state[2];
        let mut d = self.state[3];
        let mut e = self.state[4];
        let mut f = self.state[5];
        let mut g = self.state[6];
        let mut h = self.state[7];

        for i in 0..64 {
            let s1 = e.rotate_right(6) ^ e.rotate_right(11) ^ e.rotate_right(25);
            let ch = (e & f) ^ ((!e) & g);
            let t1 = h
                .wrapping_add(s1)
                .wrapping_add(ch)
                .wrapping_add(SHA256_K[i])
                .wrapping_add(w[i]);
            let s0 = a.rotate_right(2) ^ a.rotate_right(13) ^ a.rotate_right(22);
            let maj = (a & b) ^ (a & c) ^ (b & c);
            let t2 = s0.wrapping_add(maj);

            h = g;
            g = f;
            f = e;
            e = d.wrapping_add(t1);
            d = c;
            c = b;
            b = a;
            a = t1.wrapping_add(t2);
        }

        self.state[0] = self.state[0].wrapping_add(a);
        self.state[1] = self.state[1].wrapping_add(b);
        self.state[2] = self.state[2].wrapping_add(c);
        self.state[3] = self.state[3].wrapping_add(d);
        self.state[4] = self.state[4].wrapping_add(e);
        self.state[5] = self.state[5].wrapping_add(f);
        self.state[6] = self.state[6].wrapping_add(g);
        self.state[7] = self.state[7].wrapping_add(h);
    }

    fn update(&mut self, bytes: &[u8]) {
        for &byte in bytes {
            self.data[self.datalen] = byte;
            self.datalen += 1;
            if self.datalen == 64 {
                let block = self.data;
                self.transform(&block);
                self.bitlen = self.bitlen.wrapping_add(512);
                self.datalen = 0;
            }
        }
    }

    fn finalize(mut self) -> [u8; 32] {
        let mut i = self.datalen;
        self.data[i] = 0x80;
        i += 1;
        if i > 56 {
            while i < 64 {
                self.data[i] = 0;
                i += 1;
            }
            let block = self.data;
            self.transform(&block);
            i = 0;
        }
        while i < 56 {
            self.data[i] = 0;
            i += 1;
        }

        let total_bits = self.bitlen.wrapping_add((self.datalen as u64) * 8);
        self.data[56..64].copy_from_slice(&total_bits.to_be_bytes());
        let block = self.data;
        self.transform(&block);

        let mut out = [0u8; 32];
        for j in 0..8 {
            out[j * 4..j * 4 + 4].copy_from_slice(&self.state[j].to_be_bytes());
        }
        zeroize_bytes(&mut self.data);
        out
    }
}

pub fn sha256(data: &[u8]) -> [u8; 32] {
    let mut ctx = Sha256::new();
    ctx.update(data);
    ctx.finalize()
}

pub fn hmac_sha256(key: &[u8], msg: &[u8]) -> [u8; 32] {
    let mut kblock = SecretBuf::<64>::zeroed();
    if key.len() > 64 {
        let hashed = sha256(key);
        kblock.as_mut_slice()[..32].copy_from_slice(&hashed);
    } else {
        kblock.as_mut_slice()[..key.len()].copy_from_slice(key);
    }

    let mut ipad = SecretBuf::<64>::zeroed();
    let mut opad = SecretBuf::<64>::zeroed();
    for i in 0..64 {
        let kb = kblock.as_slice()[i];
        ipad.as_mut_slice()[i] = kb ^ 0x36;
        opad.as_mut_slice()[i] = kb ^ 0x5c;
    }

    let mut inner_ctx = Sha256::new();
    inner_ctx.update(ipad.as_slice());
    inner_ctx.update(msg);
    let mut inner = SecretBuf::from_array(inner_ctx.finalize());

    let mut outer_ctx = Sha256::new();
    outer_ctx.update(opad.as_slice());
    outer_ctx.update(inner.as_slice());
    let out = outer_ctx.finalize();

    inner.clear();
    ipad.clear();
    opad.clear();
    kblock.clear();
    out
}

pub fn compute_handshake(nonce: &[u8; 32]) -> [u8; 32] {
    let pepper = unmask_pepper();
    let mut hs_input = Vec::with_capacity(32 + 20);
    hs_input.extend_from_slice(pepper.as_slice());
    hs_input.extend_from_slice(b"libre-auth-hs-key-v1");
    let mut hs_key = SecretBuf::from_array(sha256(&hs_input));
    zeroize_bytes(&mut hs_input);

    let mut msg = Vec::with_capacity(17 + 32);
    msg.extend_from_slice(b"libre-auth-hs-v1|");
    msg.extend_from_slice(nonce);
    let mac = hmac_sha256(hs_key.as_slice(), &msg);
    zeroize_bytes(&mut msg);
    hs_key.clear();
    mac
}

// ------------------------------------------------------------------ Base64URL & JSON JWT Validation

fn b64url_val(c: u8) -> Option<u8> {
    match c {
        b'A'..=b'Z' => Some(c - b'A'),
        b'a'..=b'z' => Some(c - b'a' + 26),
        b'0'..=b'9' => Some(c - b'0' + 52),
        b'-' => Some(62),
        b'_' => Some(63),
        _ => None,
    }
}

fn b64url_decode(input: &[u8], out_cap: usize) -> Option<Vec<u8>> {
    if input.is_empty() {
        return None;
    }
    let mut end = input.len();
    let mut pad_count = 0usize;
    while end > 0 && input[end - 1] == b'=' {
        end -= 1;
        pad_count += 1;
        if pad_count > 2 {
            return None;
        }
    }
    let trimmed = &input[..end];
    if trimmed.is_empty() || trimmed.len() % 4 == 1 {
        return None;
    }

    let max_decoded = (trimmed.len() * 3) / 4;
    if max_decoded > out_cap {
        return None;
    }
    let mut out = Vec::with_capacity(max_decoded);
    let mut i = 0usize;
    while i < trimmed.len() {
        let v0 = b64url_val(trimmed[i])?;
        let v1 = b64url_val(*trimmed.get(i + 1)?)?;
        if out.len() >= out_cap {
            return None;
        }
        out.push((v0 << 2) | (v1 >> 4));
        i += 2;

        if i < trimmed.len() {
            let v2 = b64url_val(trimmed[i])?;
            if out.len() >= out_cap {
                return None;
            }
            out.push(((v1 & 0x0f) << 4) | (v2 >> 2));
            i += 1;

            if i < trimmed.len() {
                let v3 = b64url_val(trimmed[i])?;
                if out.len() >= out_cap {
                    return None;
                }
                out.push(((v2 & 0x03) << 6) | v3);
                i += 1;
            }
        }
    }
    Some(out)
}

fn skip_json_ws(bytes: &[u8], mut i: usize) -> usize {
    while i < bytes.len() && matches!(bytes[i], b' ' | b'\t' | b'\r' | b'\n') {
        i += 1;
    }
    i
}

/// Scans a JSON string literal starting at opening `"`. Returns index immediately after closing `"`.
fn scan_json_string(bytes: &[u8], start: usize) -> Option<usize> {
    if bytes.get(start) != Some(&b'"') {
        return None;
    }
    let mut i = start + 1;
    while i < bytes.len() {
        match bytes[i] {
            b'\\' => {
                i += 1;
                if i >= bytes.len() {
                    return None;
                }
                i += 1;
            }
            b'"' => return Some(i + 1),
            b => {
                if b < 0x20 {
                    return None;
                }
                i += 1;
            }
        }
    }
    None
}

/// Finds a top-level key inside a JSON object, ignoring strings and nested objects/arrays.
fn json_find_value<'a>(json: &'a [u8], key: &str) -> Option<&'a [u8]> {
    let key_bytes = key.as_bytes();
    let mut i = skip_json_ws(json, 0);
    if json.get(i) != Some(&b'{') {
        return None;
    }
    i += 1;
    let mut depth: usize = 1;

    while i < json.len() {
        i = skip_json_ws(json, i);
        if i >= json.len() {
            return None;
        }
        match json[i] {
            b'"' => {
                let end = scan_json_string(json, i)?;
                let content = &json[i + 1..end - 1];
                i = end;
                if depth == 1 {
                    let after_ws = skip_json_ws(json, i);
                    if json.get(after_ws) == Some(&b':') {
                        let val_start = skip_json_ws(json, after_ws + 1);
                        if val_start >= json.len() {
                            return None;
                        }
                        if content == key_bytes {
                            return Some(&json[val_start..]);
                        }
                        i = val_start;
                    }
                }
            }
            b'{' | b'[' => {
                depth += 1;
                i += 1;
            }
            b'}' | b']' => {
                depth = depth.checked_sub(1)?;
                i += 1;
                if depth == 0 {
                    return None;
                }
            }
            _ => {
                i += 1;
            }
        }
    }
    None
}

fn json_parse_quoted_ascii_str<'a>(val: &'a [u8]) -> Option<&'a str> {
    if val.first() != Some(&b'"') {
        return None;
    }
    let end = scan_json_string(val, 0)?;
    let inner = &val[1..end - 1];
    if inner.contains(&b'\\') || !inner.is_ascii() {
        return None;
    }
    std::str::from_utf8(inner).ok()
}

fn json_parse_positive_i64(json: &[u8], key: &str) -> Option<i64> {
    let val = json_find_value(json, key)?;
    let first = *val.first()?;
    if !first.is_ascii_digit() {
        return None;
    }
    let mut acc: i64 = 0;
    for &b in val {
        if !b.is_ascii_digit() {
            break;
        }
        acc = acc.checked_mul(10)?.checked_add((b - b'0') as i64)?;
    }
    Some(acc)
}

fn trim_ascii_bytes(mut bytes: &[u8]) -> &[u8] {
    while let Some(&b) = bytes.first() {
        if matches!(b, b' ' | b'\t' | b'\r' | b'\n') {
            bytes = &bytes[1..];
        } else {
            break;
        }
    }
    while let Some(&b) = bytes.last() {
        if matches!(b, b' ' | b'\t' | b'\r' | b'\n') {
            bytes = &bytes[..bytes.len() - 1];
        } else {
            break;
        }
    }
    bytes
}

fn is_allowed_jwt_alg(alg: &str) -> bool {
    matches!(
        alg,
        "RS256"
            | "RS384"
            | "RS512"
            | "ES256"
            | "ES384"
            | "ES512"
            | "PS256"
            | "PS384"
            | "PS512"
            | "EdDSA"
    )
}

fn has_sufficient_sig_entropy(sig: &[u8]) -> bool {
    if sig.len() < 32 {
        return false;
    }
    let mut seen = [false; 256];
    let mut distinct = 0usize;
    for &b in sig {
        let idx = b as usize;
        if !seen[idx] {
            seen[idx] = true;
            distinct += 1;
            if distinct >= 16 {
                return true;
            }
        }
    }
    false
}

pub fn validate_mc_jwt(token: &str, check_expiry: bool, now_sec: i64) -> bool {
    let bytes = token.as_bytes();
    if bytes.len() < AUTH_JWT_MIN_LEN || bytes.len() > AUTH_JWT_MAX_LEN {
        return false;
    }
    if bytes.iter().any(|&b| b <= 0x20 || b >= 0x7f) {
        return false;
    }

    let mut parts = bytes.split(|&b| b == b'.');
    let h_b64 = match parts.next() {
        Some(p) if !p.is_empty() => p,
        _ => return false,
    };
    let p_b64 = match parts.next() {
        Some(p) if !p.is_empty() => p,
        _ => return false,
    };
    let s_b64 = match parts.next() {
        Some(p) if !p.is_empty() => p,
        _ => return false,
    };
    if parts.next().is_some() {
        return false;
    }

    let header = match b64url_decode(h_b64, 1024) {
        Some(v) => v,
        None => return false,
    };
    let payload = match b64url_decode(p_b64, 6144) {
        Some(v) => v,
        None => return false,
    };
    let sig = match b64url_decode(s_b64, 1024) {
        Some(v) => v,
        None => return false,
    };

    if header.len() < 8 || payload.len() < 16 || !has_sufficient_sig_entropy(&sig) {
        return false;
    }

    let header_t = trim_ascii_bytes(&header);
    let payload_t = trim_ascii_bytes(&payload);
    if header_t.first() != Some(&b'{') || header_t.last() != Some(&b'}') {
        return false;
    }
    if payload_t.first() != Some(&b'{') || payload_t.last() != Some(&b'}') {
        return false;
    }

    let alg_val = match json_find_value(header_t, "alg") {
        Some(v) => v,
        None => return false,
    };
    let alg = match json_parse_quoted_ascii_str(alg_val) {
        Some(s) => s,
        None => return false,
    };
    if !is_allowed_jwt_alg(alg) {
        return false;
    }

    if let Some(typ_val) = json_find_value(header_t, "typ") {
        match json_parse_quoted_ascii_str(typ_val) {
            Some(typ) if typ.eq_ignore_ascii_case("JWT") => {}
            _ => return false,
        }
    }

    let exp = match json_parse_positive_i64(payload_t, "exp") {
        Some(v) => v,
        None => return false,
    };
    if !(AUTH_EXP_MIN..=AUTH_EXP_MAX).contains(&exp) {
        return false;
    }

    let has_mc_claim = json_find_value(payload_t, "xuid").is_some()
        || json_find_value(payload_t, "yggt").is_some()
        || json_find_value(payload_t, "auth").is_some()
        || json_find_value(payload_t, "pfd").is_some();
    if !has_mc_claim {
        return false;
    }

    if check_expiry {
        if now_sec >= exp.saturating_add(60) {
            return false;
        }
        if let Some(nbf) = json_parse_positive_i64(payload_t, "nbf") {
            if now_sec.saturating_add(300) < nbf {
                return false;
            }
        }
        if let Some(iat) = json_parse_positive_i64(payload_t, "iat") {
            if iat > now_sec.saturating_add(300) || iat > exp {
                return false;
            }
        }
    }

    true
}

// ------------------------------------------------------------------ Profile Validation

pub fn is_valid_username(name: &str) -> bool {
    let bytes = name.as_bytes();
    if bytes.len() < 3 || bytes.len() > 16 {
        return false;
    }
    if !bytes
        .iter()
        .all(|&b| b.is_ascii_alphanumeric() || b == b'_')
    {
        return false;
    }
    const BLOCKLIST: &[&str] = &[
        "steve",
        "alex",
        "player",
        "demo.player",
        "cracked",
        "offline",
        "null",
    ];
    !BLOCKLIST.iter().any(|&blocked| name.eq_ignore_ascii_case(blocked))
}

pub fn normalize_uuid32(uuid: &str) -> Option<String> {
    let bytes = uuid.as_bytes();
    let mut out = String::with_capacity(32);
    let mut all_zero = true;

    match bytes.len() {
        32 => {
            for &b in bytes {
                if !b.is_ascii_hexdigit() {
                    return None;
                }
                let lc = b.to_ascii_lowercase();
                if lc != b'0' {
                    all_zero = false;
                }
                out.push(lc as char);
            }
        }
        36 => {
            for (i, &b) in bytes.iter().enumerate() {
                if matches!(i, 8 | 13 | 18 | 23) {
                    if b != b'-' {
                        return None;
                    }
                    continue;
                }
                if !b.is_ascii_hexdigit() {
                    return None;
                }
                let lc = b.to_ascii_lowercase();
                if lc != b'0' {
                    all_zero = false;
                }
                out.push(lc as char);
            }
        }
        _ => return None,
    }

    if out.len() != 32 || all_zero {
        return None;
    }
    Some(out)
}

pub fn is_valid_uuid(uuid: &str) -> bool {
    normalize_uuid32(uuid).is_some()
}

// ------------------------------------------------------------------ Stateful Key, Seal & Launch Ticket

struct AuthState {
    data_dir: String,
    game_home: String,
    hmac_key: SecretBuf<32>,
    hmac_key_ready: bool,
    process_salt: SecretBuf<32>,
    process_salt_ready: bool,
    launch_ticket: SecretBuf<32>,
    ticket_valid: bool,
    ticket_issued_at: Option<Instant>,
}

impl AuthState {
    const fn new() -> Self {
        Self {
            data_dir: String::new(),
            game_home: String::new(),
            hmac_key: SecretBuf::zeroed(),
            hmac_key_ready: false,
            process_salt: SecretBuf::zeroed(),
            process_salt_ready: false,
            launch_ticket: SecretBuf::zeroed(),
            ticket_valid: false,
            ticket_issued_at: None,
        }
    }

    fn set_paths(&mut self, data_dir: Option<&str>, game_home: Option<&str>) {
        if let Some(dir) = data_dir {
            if self.data_dir != dir {
                self.data_dir.clear();
                self.data_dir.push_str(dir);
                self.hmac_key_ready = false;
                self.hmac_key.clear();
            }
        }
        if let Some(home) = game_home {
            self.game_home.clear();
            self.game_home.push_str(home);
        }
    }

    fn clear_ticket(&mut self) {
        self.launch_ticket.clear();
        self.ticket_valid = false;
        self.ticket_issued_at = None;
    }

    fn ensure_process_salt(&mut self) -> bool {
        if self.process_salt_ready {
            return true;
        }
        if !read_os_random(self.process_salt.as_mut_slice()) {
            self.process_salt.clear();
            return false;
        }
        self.process_salt_ready = true;
        true
    }

    fn ensure_hmac_key(&mut self) -> bool {
        if self.hmac_key_ready {
            return true;
        }
        if self.data_dir.is_empty() {
            return false;
        }

        let key_path = Path::new(&self.data_dir).join(AUTH_KEY_FILE_NAME);
        let mut install_key = SecretBuf::<AUTH_KEY_LEN>::zeroed();
        let mut loaded = false;

        match fs::symlink_metadata(&key_path) {
            Ok(meta) => {
                if meta.file_type().is_symlink() || !meta.file_type().is_file() {
                    return false;
                }
                if let Ok(mut f) = File::open(&key_path) {
                    loaded = f.read_exact(install_key.as_mut_slice()).is_ok();
                }
            }
            Err(_) => {}
        }

        if !loaded {
            for attempt in 0..2 {
                if loaded {
                    break;
                }
                match OpenOptions::new()
                    .write(true)
                    .create_new(true)
                    .mode(0o600)
                    .open(&key_path)
                {
                    Ok(mut f) => {
                        let ok = read_os_random(install_key.as_mut_slice())
                            && f.write_all(install_key.as_slice()).is_ok()
                            && f.sync_all().is_ok();
                        drop(f);
                        if ok {
                            loaded = true;
                        } else {
                            let _ = fs::remove_file(&key_path);
                        }
                    }
                    Err(e) if e.kind() == std::io::ErrorKind::AlreadyExists => {
                        for _ in 0..20 {
                            match fs::symlink_metadata(&key_path) {
                                Ok(meta)
                                    if !meta.file_type().is_symlink()
                                        && meta.file_type().is_file() =>
                                {
                                    if let Ok(mut f) = File::open(&key_path) {
                                        if f.read_exact(install_key.as_mut_slice()).is_ok() {
                                            loaded = true;
                                            break;
                                        }
                                    }
                                }
                                Ok(_) => return false,
                                Err(_) => {}
                            }
                            thread::sleep(Duration::from_millis(5));
                        }
                        if !loaded && attempt == 0 {
                            if let Ok(meta) = fs::symlink_metadata(&key_path) {
                                if !meta.file_type().is_symlink() && meta.file_type().is_file() {
                                    let _ = fs::remove_file(&key_path);
                                } else {
                                    return false;
                                }
                            }
                        }
                    }
                    Err(_) => break,
                }
            }
        }

        if !loaded {
            install_key.clear();
            return false;
        }

        let pepper = unmask_pepper();
        let mut combined = SecretBuf::<64>::zeroed();
        combined.as_mut_slice()[..32].copy_from_slice(pepper.as_slice());
        combined.as_mut_slice()[32..64].copy_from_slice(install_key.as_slice());
        let derived = sha256(combined.as_slice());
        self.hmac_key.as_mut_slice().copy_from_slice(&derived);
        combined.clear();
        install_key.clear();
        self.hmac_key_ready = true;
        true
    }

    fn compute_account_hmac(
        &mut self,
        profile_id: &str,
        username: &str,
        xuid: &str,
        expires_at: i64,
        access_token: &str,
        refresh_token: &str,
    ) -> Option<[u8; 32]> {
        let uuid32 = normalize_uuid32(profile_id)?;
        if !is_valid_username(username) {
            return None;
        }
        if !self.ensure_hmac_key() {
            return None;
        }

        let access_hex = to_hex_lower(&sha256(access_token.as_bytes()));
        let refresh_hex = to_hex_lower(&sha256(refresh_token.as_bytes()));

        let mut msg = format!(
            "libre-auth-v1|{}|{}|{}|{}|{}|{}",
            uuid32, username, xuid, expires_at, access_hex, refresh_hex
        )
        .into_bytes();
        let mac = hmac_sha256(self.hmac_key.as_slice(), &msg);
        zeroize_bytes(&mut msg);
        Some(mac)
    }

    fn compute_ticket_mac(
        &mut self,
        username: &str,
        uuid: &str,
        access_token: &str,
    ) -> Option<[u8; 32]> {
        let uuid32 = normalize_uuid32(uuid)?;
        if !self.ensure_hmac_key() || !self.ensure_process_salt() {
            return None;
        }
        let salt_hex = to_hex_lower(self.process_salt.as_slice());
        let access_hex = to_hex_lower(&sha256(access_token.as_bytes()));
        let mut msg = format!(
            "libre-ticket-v2|{}|{}|{}|{}",
            salt_hex, username, uuid32, access_hex
        )
        .into_bytes();
        let mac = hmac_sha256(self.hmac_key.as_slice(), &msg);
        zeroize_bytes(&mut msg);
        Some(mac)
    }
}

static AUTH_STATE: Mutex<AuthState> = Mutex::new(AuthState::new());

// ------------------------------------------------------------------ JVM Arg & Launch Inspection

fn starts_with_ascii_ci(s: &str, prefix: &str) -> bool {
    let sb = s.as_bytes();
    let pb = prefix.as_bytes();
    sb.len() >= pb.len() && sb[..pb.len()].eq_ignore_ascii_case(pb)
}

fn is_allowed_agent_path(path: &str, data_dir: &str, game_home: &str) -> bool {
    if path.is_empty() || path.contains('=') || path.contains("..") {
        return false;
    }
    if path
        .bytes()
        .any(|b| b < 0x20 || b == 0x7f || b.is_ascii_whitespace())
    {
        return false;
    }

    let env_home;
    let effective_home = if !game_home.is_empty() {
        game_home
    } else {
        env_home = std::env::var("HOME").unwrap_or_default();
        &env_home
    };

    if !effective_home.is_empty() {
        let prefix = format!("{}/caciocavallo17/", effective_home);
        if path.starts_with(&prefix) && path.len() > prefix.len() + 4 && path.ends_with(".jar") {
            return true;
        }
    }

    if !data_dir.is_empty() {
        let patcher = format!("{}/libre-lib-patcher.jar", data_dir);
        if path == patcher {
            return true;
        }
    }

    false
}

pub fn is_forbidden_jvm_arg(arg: &str, data_dir: &str, game_home: &str) -> bool {
    if arg.is_empty() {
        return false;
    }

    const FORBIDDEN_PREFIXES: &[&str] = &[
        "-agentlib:",
        "-agentpath:",
        "-Dminecraft.api.",
        "-Dyggdrasil.",
        "-Dauthlibinjector.",
        "-Dauthlib.",
        "-Dcom.mojang.authlib.",
        "-Dauthserver.",
        "-Dsessionserver.",
        "-Daccountserver.",
        "-Djava.system.class.loader=",
        "-Xrunjdwp:",
        "-Xdebug",
    ];
    if FORBIDDEN_PREFIXES
        .iter()
        .any(|&p| starts_with_ascii_ci(arg, p))
    {
        return true;
    }

    if starts_with_ascii_ci(arg, "-javaagent:") {
        let agent_path = &arg["-javaagent:".len()..];
        return !is_allowed_agent_path(agent_path, data_dir, game_home);
    }

    false
}

fn arg_matches_flag(arg: &str, flag: &str) -> bool {
    arg == flag || (arg.starts_with(flag) && arg.as_bytes().get(flag.len()) == Some(&b'='))
}

pub fn is_minecraft_launch(main_class: Option<&str>, app_args: &[&str]) -> bool {
    if let Some(mc) = main_class {
        const MC_TOKENS: &[&str] = &[
            "net.minecraft",
            "net/minecraft",
            "KnotClient",
            "BootstrapLauncher",
            "LaunchWrapper",
            "quiltmc",
            "modlauncher",
            "legacywrapper",
            "babric",
            "ornithe",
            "net.fabricmc.loader",
        ];
        if MC_TOKENS.iter().any(|&tok| mc.contains(tok)) {
            return true;
        }
    }
    for &a in app_args {
        if arg_matches_flag(a, "--accessToken")
            || arg_matches_flag(a, "--username")
            || arg_matches_flag(a, "--uuid")
            || arg_matches_flag(a, "--userType")
            || arg_matches_flag(a, "--session")
        {
            return true;
        }
    }
    false
}

struct ExtractedAuthArgs<'a> {
    username: Option<&'a str>,
    uuid: Option<&'a str>,
    access_token: Option<&'a str>,
    user_type: Option<&'a str>,
    duplicate_detected: bool,
}

fn extract_auth_args<'a>(app_args: &[&'a str]) -> ExtractedAuthArgs<'a> {
    let mut username = None;
    let mut uuid = None;
    let mut access_token = None;
    let mut user_type = None;
    let mut session_seen = false;
    let mut duplicate = false;

    let mut i = 0usize;
    while i < app_args.len() {
        let a = app_args[i];
        let mut take_flag = |flag: &str, slot: &mut Option<&'a str>| -> bool {
            if a == flag {
                if slot.is_some() {
                    duplicate = true;
                }
                if i + 1 < app_args.len() {
                    *slot = Some(app_args[i + 1]);
                    i += 1;
                } else {
                    *slot = Some("");
                }
                return true;
            }
            if a.starts_with(flag) && a.as_bytes().get(flag.len()) == Some(&b'=') {
                if slot.is_some() {
                    duplicate = true;
                }
                *slot = Some(&a[flag.len() + 1..]);
                return true;
            }
            false
        };

        if take_flag("--username", &mut username)
            || take_flag("--uuid", &mut uuid)
            || take_flag("--accessToken", &mut access_token)
            || take_flag("--userType", &mut user_type)
        {
            i += 1;
            continue;
        }

        if a == "--session" {
            if session_seen {
                duplicate = true;
            }
            session_seen = true;
            if i + 1 < app_args.len() {
                i += 1;
            }
        } else if a.starts_with("--session=") {
            if session_seen {
                duplicate = true;
            }
            session_seen = true;
        }
        i += 1;
    }

    ExtractedAuthArgs {
        username,
        uuid,
        access_token,
        user_type,
        duplicate_detected: duplicate,
    }
}

fn verify_launch_args_impl(app_args: &[&str], now_sec: i64) -> Result<(), &'static str> {
    let extracted = extract_auth_args(app_args);

    let consume_ticket = |state: &mut AuthState| {
        state.clear_ticket();
    };

    if extracted.duplicate_detected {
        if let Ok(mut state) = AUTH_STATE.lock() {
            consume_ticket(&mut state);
        }
        return Err("Duplicate authentication argument blocked");
    }

    let username = match extracted.username {
        Some(u) if is_valid_username(u) => u,
        _ => {
            if let Ok(mut state) = AUTH_STATE.lock() {
                consume_ticket(&mut state);
            }
            return Err("Invalid Minecraft username");
        }
    };
    let uuid = match extracted.uuid {
        Some(u) if is_valid_uuid(u) => u,
        _ => {
            if let Ok(mut state) = AUTH_STATE.lock() {
                consume_ticket(&mut state);
            }
            return Err("Invalid Minecraft profile UUID");
        }
    };
    if let Some(ut) = extracted.user_type {
        if !ut.eq_ignore_ascii_case("msa") && !ut.eq_ignore_ascii_case("mojang") {
            if let Ok(mut state) = AUTH_STATE.lock() {
                consume_ticket(&mut state);
            }
            return Err("Unsupported account type");
        }
    }
    let access_token = match extracted.access_token {
        Some(t) if validate_mc_jwt(t, true, now_sec) => t,
        _ => {
            if let Ok(mut state) = AUTH_STATE.lock() {
                consume_ticket(&mut state);
            }
            return Err("Valid non-expired Microsoft access token required");
        }
    };

    let mut state = match AUTH_STATE.lock() {
        Ok(s) => s,
        Err(_) => return Err("Native auth state unavailable"),
    };

    let expected_mac = match state.compute_ticket_mac(username, uuid, access_token) {
        Some(m) => SecretBuf::from_array(m),
        None => {
            consume_ticket(&mut state);
            return Err("Launch ticket computation failed");
        }
    };

    let valid = state.ticket_valid
        && state
            .ticket_issued_at
            .map(|t| t.elapsed() <= AUTH_TICKET_TTL)
            .unwrap_or(false)
        && ct_eq(expected_mac.as_slice(), state.launch_ticket.as_slice());

    // Single-use ticket: always consume immediately regardless of match.
    consume_ticket(&mut state);

    if !valid {
        return Err("Missing or invalid native launch authorization");
    }
    Ok(())
}

// ------------------------------------------------------------------ FFI Helpers

unsafe fn cstr_to_str<'a>(p: *const c_char) -> Option<&'a str> {
    if p.is_null() {
        return None;
    }
    CStr::from_ptr(p).to_str().ok()
}

unsafe fn write_c_err(err_buf: *mut c_char, err_buf_cap: usize, msg: &str) {
    if err_buf.is_null() || err_buf_cap == 0 {
        return;
    }
    let bytes = msg.as_bytes();
    let copy_len = bytes.len().min(err_buf_cap - 1);
    ptr::copy_nonoverlapping(bytes.as_ptr(), err_buf as *mut u8, copy_len);
    *(err_buf as *mut u8).add(copy_len) = 0;
}

unsafe fn collect_c_args<'a>(args: *const *const c_char, count: i32) -> Option<Vec<&'a str>> {
    if count < 0 {
        return None;
    }
    if count == 0 {
        return Some(Vec::new());
    }
    if args.is_null() {
        return None;
    }
    let mut out = Vec::with_capacity(count as usize);
    for i in 0..(count as usize) {
        let p = *args.add(i);
        if p.is_null() {
            continue;
        }
        let s = CStr::from_ptr(p).to_str().ok()?;
        out.push(s);
    }
    Some(out)
}

// ------------------------------------------------------------------ C ABI FFI Exports

#[no_mangle]
pub extern "C" fn libre_auth_handshake(nonce32: *const u8, out_mac32: *mut u8) -> bool {
    catch_unwind(AssertUnwindSafe(|| {
        if nonce32.is_null() || out_mac32.is_null() {
            return false;
        }
        let mut nonce = [0u8; 32];
        unsafe {
            ptr::copy_nonoverlapping(nonce32, nonce.as_mut_ptr(), 32);
        }
        let mut mac = compute_handshake(&nonce);
        unsafe {
            ptr::copy_nonoverlapping(mac.as_ptr(), out_mac32, 32);
        }
        zeroize_bytes(&mut mac);
        true
    }))
    .unwrap_or(false)
}

#[no_mangle]
pub extern "C" fn libre_auth_sha256(data: *const u8, len: usize, out32: *mut u8) {
    if out32.is_null() {
        return;
    }
    let _ = catch_unwind(AssertUnwindSafe(|| {
        let slice = if data.is_null() || len == 0 {
            &[]
        } else {
            unsafe { std::slice::from_raw_parts(data, len) }
        };
        let digest = sha256(slice);
        unsafe {
            ptr::copy_nonoverlapping(digest.as_ptr(), out32, 32);
        }
    }));
}

#[no_mangle]
pub extern "C" fn libre_auth_hmac_sha256(
    key: *const u8,
    key_len: usize,
    msg: *const u8,
    msg_len: usize,
    out32: *mut u8,
) {
    if out32.is_null() {
        return;
    }
    let _ = catch_unwind(AssertUnwindSafe(|| {
        let key_slice = if key.is_null() || key_len == 0 {
            &[]
        } else {
            unsafe { std::slice::from_raw_parts(key, key_len) }
        };
        let msg_slice = if msg.is_null() || msg_len == 0 {
            &[]
        } else {
            unsafe { std::slice::from_raw_parts(msg, msg_len) }
        };
        let mac = hmac_sha256(key_slice, msg_slice);
        unsafe {
            ptr::copy_nonoverlapping(mac.as_ptr(), out32, 32);
        }
    }));
}

#[no_mangle]
pub extern "C" fn libre_auth_init(data_dir: *const c_char, game_home: *const c_char) -> bool {
    catch_unwind(AssertUnwindSafe(|| {
        let dir = unsafe { cstr_to_str(data_dir) };
        let home = unsafe { cstr_to_str(game_home) };
        if let Ok(mut state) = AUTH_STATE.lock() {
            state.set_paths(dir, home);
            true
        } else {
            false
        }
    }))
    .unwrap_or(false)
}

#[no_mangle]
pub extern "C" fn libre_auth_is_valid_username(name: *const c_char) -> bool {
    catch_unwind(AssertUnwindSafe(|| {
        match unsafe { cstr_to_str(name) } {
            Some(s) => is_valid_username(s),
            None => false,
        }
    }))
    .unwrap_or(false)
}

#[no_mangle]
pub extern "C" fn libre_auth_is_valid_uuid(uuid: *const c_char) -> bool {
    catch_unwind(AssertUnwindSafe(|| {
        match unsafe { cstr_to_str(uuid) } {
            Some(s) => is_valid_uuid(s),
            None => false,
        }
    }))
    .unwrap_or(false)
}

#[no_mangle]
pub extern "C" fn libre_auth_validate_mc_jwt(
    token: *const c_char,
    check_expiry: bool,
    now_sec: i64,
) -> bool {
    catch_unwind(AssertUnwindSafe(|| {
        match unsafe { cstr_to_str(token) } {
            Some(s) => validate_mc_jwt(s, check_expiry, now_sec),
            None => false,
        }
    }))
    .unwrap_or(false)
}

#[no_mangle]
pub extern "C" fn libre_auth_seal_account(
    profile_id: *const c_char,
    username: *const c_char,
    xuid: *const c_char,
    expires_at: i64,
    access_token: *const c_char,
    refresh_token: *const c_char,
    out_hex: *mut c_char,
    out_hex_cap: usize,
) -> bool {
    catch_unwind(AssertUnwindSafe(|| {
        if out_hex.is_null() || out_hex_cap < 65 {
            return false;
        }
        let profile_id = match unsafe { cstr_to_str(profile_id) } {
            Some(s) => s,
            None => return false,
        };
        let username = match unsafe { cstr_to_str(username) } {
            Some(s) => s,
            None => return false,
        };
        let xuid = unsafe { cstr_to_str(xuid) }.unwrap_or("");
        let access = unsafe { cstr_to_str(access_token) }.unwrap_or("");
        let refresh = unsafe { cstr_to_str(refresh_token) }.unwrap_or("");

        let mut state = match AUTH_STATE.lock() {
            Ok(s) => s,
            Err(_) => return false,
        };
        let mac = match state.compute_account_hmac(
            profile_id,
            username,
            xuid,
            expires_at,
            access,
            refresh,
        ) {
            Some(m) => SecretBuf::from_array(m),
            None => return false,
        };
        let mut hex = to_hex_lower(mac.as_slice()).into_bytes();
        unsafe {
            ptr::copy_nonoverlapping(hex.as_ptr(), out_hex as *mut u8, 64);
            *(out_hex as *mut u8).add(64) = 0;
        }
        zeroize_bytes(&mut hex);
        true
    }))
    .unwrap_or(false)
}

#[no_mangle]
pub extern "C" fn libre_auth_verify_account(
    profile_id: *const c_char,
    username: *const c_char,
    xuid: *const c_char,
    expires_at: i64,
    access_token: *const c_char,
    refresh_token: *const c_char,
    integrity_tag: *const c_char,
) -> bool {
    catch_unwind(AssertUnwindSafe(|| {
        let tag = match unsafe { cstr_to_str(integrity_tag) } {
            Some(s) if s.len() == 64 => s,
            _ => return false,
        };
        let profile_id = match unsafe { cstr_to_str(profile_id) } {
            Some(s) => s,
            None => return false,
        };
        let username = match unsafe { cstr_to_str(username) } {
            Some(s) => s,
            None => return false,
        };
        let xuid = unsafe { cstr_to_str(xuid) }.unwrap_or("");
        let access = unsafe { cstr_to_str(access_token) }.unwrap_or("");
        let refresh = unsafe { cstr_to_str(refresh_token) }.unwrap_or("");

        let mut state = match AUTH_STATE.lock() {
            Ok(s) => s,
            Err(_) => return false,
        };
        let expected_mac = match state.compute_account_hmac(
            profile_id,
            username,
            xuid,
            expires_at,
            access,
            refresh,
        ) {
            Some(m) => SecretBuf::from_array(m),
            None => return false,
        };
        let mut expected_hex = to_hex_lower(expected_mac.as_slice()).into_bytes();
        let matched = ct_eq(&expected_hex, tag.as_bytes());
        zeroize_bytes(&mut expected_hex);
        matched
    }))
    .unwrap_or(false)
}

#[no_mangle]
pub extern "C" fn libre_auth_authorize_launch(
    profile_id: *const c_char,
    username: *const c_char,
    xuid: *const c_char,
    expires_at: i64,
    access_token: *const c_char,
    refresh_token: *const c_char,
    integrity_tag: *const c_char,
    now_sec: i64,
) -> bool {
    catch_unwind(AssertUnwindSafe(|| {
        let tag = match unsafe { cstr_to_str(integrity_tag) } {
            Some(s) if s.len() == 64 => s,
            _ => return false,
        };
        let profile_id = match unsafe { cstr_to_str(profile_id) } {
            Some(s) => s,
            None => return false,
        };
        let username = match unsafe { cstr_to_str(username) } {
            Some(s) => s,
            None => return false,
        };
        let access = match unsafe { cstr_to_str(access_token) } {
            Some(s) => s,
            None => return false,
        };
        if !is_valid_username(username) || !is_valid_uuid(profile_id) {
            return false;
        }
        if !validate_mc_jwt(access, true, now_sec) {
            return false;
        }
        let xuid = unsafe { cstr_to_str(xuid) }.unwrap_or("");
        let refresh = unsafe { cstr_to_str(refresh_token) }.unwrap_or("");

        let mut state = match AUTH_STATE.lock() {
            Ok(s) => s,
            Err(_) => return false,
        };
        let expected_mac = match state.compute_account_hmac(
            profile_id,
            username,
            xuid,
            expires_at,
            access,
            refresh,
        ) {
            Some(m) => SecretBuf::from_array(m),
            None => return false,
        };
        let mut expected_hex = to_hex_lower(expected_mac.as_slice()).into_bytes();
        let matched = ct_eq(&expected_hex, tag.as_bytes());
        zeroize_bytes(&mut expected_hex);
        if !matched {
            return false;
        }

        let ticket = match state.compute_ticket_mac(username, profile_id, access) {
            Some(t) => SecretBuf::from_array(t),
            None => return false,
        };
        state.launch_ticket.as_mut_slice().copy_from_slice(ticket.as_slice());
        state.ticket_valid = true;
        state.ticket_issued_at = Some(Instant::now());
        true
    }))
    .unwrap_or(false)
}

#[no_mangle]
pub extern "C" fn libre_auth_is_forbidden_jvm_arg(
    arg: *const c_char,
    data_dir: *const c_char,
    game_home: *const c_char,
) -> bool {
    catch_unwind(AssertUnwindSafe(|| {
        let arg = match unsafe { cstr_to_str(arg) } {
            Some(s) => s,
            None => return true, // fail closed on invalid/null input
        };
        let data_dir = unsafe { cstr_to_str(data_dir) }.unwrap_or("");
        let game_home = unsafe { cstr_to_str(game_home) }.unwrap_or("");
        is_forbidden_jvm_arg(arg, data_dir, game_home)
    }))
    .unwrap_or(true)
}

#[no_mangle]
pub extern "C" fn libre_auth_check_vm_args(
    args: *const *const c_char,
    count: i32,
    err_buf: *mut c_char,
    err_buf_cap: usize,
) -> bool {
    catch_unwind(AssertUnwindSafe(|| {
        let list = match unsafe { collect_c_args(args, count) } {
            Some(v) => v,
            None => {
                unsafe { write_c_err(err_buf, err_buf_cap, "Invalid JVM argument list") };
                return false;
            }
        };
        let (data_dir, game_home) = match AUTH_STATE.lock() {
            Ok(state) => (state.data_dir.clone(), state.game_home.clone()),
            Err(_) => {
                unsafe { write_c_err(err_buf, err_buf_cap, "Native auth state unavailable") };
                return false;
            }
        };
        for arg in list {
            if is_forbidden_jvm_arg(arg, &data_dir, &game_home) {
                unsafe {
                    write_c_err(
                        err_buf,
                        err_buf_cap,
                        "Forbidden JVM authentication/agent argument blocked",
                    )
                };
                return false;
            }
        }
        true
    }))
    .unwrap_or(false)
}

#[no_mangle]
pub extern "C" fn libre_auth_is_minecraft_launch(
    main_class: *const c_char,
    app_args: *const *const c_char,
    count: i32,
) -> bool {
    catch_unwind(AssertUnwindSafe(|| {
        let mc = unsafe { cstr_to_str(main_class) };
        let list = match unsafe { collect_c_args(app_args, count) } {
            Some(v) => v,
            None => return true, // fail closed
        };
        is_minecraft_launch(mc, &list)
    }))
    .unwrap_or(true)
}

#[no_mangle]
pub extern "C" fn libre_auth_verify_launch_args(
    app_args: *const *const c_char,
    count: i32,
    now_sec: i64,
    err_buf: *mut c_char,
    err_buf_cap: usize,
) -> bool {
    catch_unwind(AssertUnwindSafe(|| {
        let list = match unsafe { collect_c_args(app_args, count) } {
            Some(v) => v,
            None => {
                if let Ok(mut state) = AUTH_STATE.lock() {
                    state.clear_ticket();
                }
                unsafe { write_c_err(err_buf, err_buf_cap, "Invalid launch argument list") };
                return false;
            }
        };
        match verify_launch_args_impl(&list, now_sec) {
            Ok(()) => true,
            Err(msg) => {
                unsafe { write_c_err(err_buf, err_buf_cap, msg) };
                false
            }
        }
    }))
    .unwrap_or(false)
}

// ------------------------------------------------------------------ Unit Tests

#[cfg(test)]
mod tests {
    use super::*;
    use std::os::unix::fs::symlink;
    use std::sync::atomic::{AtomicU64, Ordering as AtomicOrdering};

    fn b64url_encode(input: &[u8]) -> String {
        const TABLE: &[u8; 64] =
            b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
        let mut out = String::new();
        let mut i = 0;
        while i < input.len() {
            let b0 = input[i];
            let b1 = if i + 1 < input.len() { input[i + 1] } else { 0 };
            let b2 = if i + 2 < input.len() { input[i + 2] } else { 0 };
            out.push(TABLE[(b0 >> 2) as usize] as char);
            out.push(TABLE[(((b0 & 0x03) << 4) | (b1 >> 4)) as usize] as char);
            if i + 1 < input.len() {
                out.push(TABLE[(((b1 & 0x0f) << 2) | (b2 >> 6)) as usize] as char);
            }
            if i + 2 < input.len() {
                out.push(TABLE[(b2 & 0x3f) as usize] as char);
            }
            i += 3;
        }
        out
    }

    fn make_jwt(header_json: &str, payload_json: &str, sig: &[u8]) -> String {
        format!(
            "{}.{}.{}",
            b64url_encode(header_json.as_bytes()),
            b64url_encode(payload_json.as_bytes()),
            b64url_encode(sig)
        )
    }

    fn sample_sig() -> Vec<u8> {
        (0u8..64).map(|i| i.wrapping_mul(7).wrapping_add(13)).collect()
    }

    fn make_temp_dir(tag: &str) -> std::path::PathBuf {
        static COUNTER: AtomicU64 = AtomicU64::new(0);
        let id = COUNTER.fetch_add(1, AtomicOrdering::SeqCst);
        let base = std::env::var("TMPDIR").unwrap_or_else(|_| ".".to_string());
        let dir = Path::new(&base).join(format!(
            "libre_auth_test_{}_{}_{}",
            tag,
            std::process::id(),
            id
        ));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        dir
    }

    #[test]
    fn sha256_and_hmac_vectors() {
        assert_eq!(
            to_hex_lower(&sha256(b"abc")),
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        );
        // RFC 4231 Test Case 2
        assert_eq!(
            to_hex_lower(&hmac_sha256(b"Jefe", b"what do ya want for nothing?")),
            "5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843"
        );
    }

    #[test]
    fn pepper_unmasks_exact_original_bytes() {
        let expected: [u8; 32] = [
            0x7c, 0x31, 0x9a, 0xe4, 0x52, 0x0b, 0x6f, 0xd8,
            0x13, 0xa7, 0x45, 0xce, 0x89, 0x20, 0xf3, 0x5a,
            0xb1, 0x64, 0x0e, 0x9d, 0x28, 0xc7, 0x41, 0xfa,
            0x36, 0x82, 0x5d, 0xe0, 0x19, 0x74, 0xab, 0x63,
        ];
        let pepper = unmask_pepper();
        assert_eq!(pepper.as_slice(), &expected);
    }

    #[test]
    fn handshake_is_deterministic_and_tamper_sensitive() {
        let nonce_a = [0x11u8; 32];
        let mut nonce_b = nonce_a;
        nonce_b[31] ^= 0x01;
        let mac1 = compute_handshake(&nonce_a);
        let mac2 = compute_handshake(&nonce_a);
        let mac3 = compute_handshake(&nonce_b);
        assert_eq!(mac1, mac2);
        assert_ne!(mac1, mac3);
    }

    #[test]
    fn jwt_validation_hardening() {
        let now = 1_800_000_000i64;
        let sig = sample_sig();

        let valid_rs = make_jwt(
            r#"{"alg":"RS256","typ":"JWT"}"#,
            r#"{"xuid":"2535400000000000","exp":1800003600,"nbf":1799999900,"iat":1799999900}"#,
            &sig,
        );
        assert!(validate_mc_jwt(&valid_rs, true, now));

        let valid_es = make_jwt(
            r#"{"alg":"ES256"}"#,
            r#"{"yggt":"abc","exp":1800003600}"#,
            &sig,
        );
        assert!(validate_mc_jwt(&valid_es, true, now));

        // Reject alg:none and symmetric HS256
        let alg_none = make_jwt(
            r#"{"alg":"none"}"#,
            r#"{"xuid":"2535400000000000","exp":1800003600}"#,
            &sig,
        );
        assert!(!validate_mc_jwt(&alg_none, true, now));

        let alg_hs = make_jwt(
            r#"{"alg":"HS256","typ":"JWT"}"#,
            r#"{"xuid":"2535400000000000","exp":1800003600}"#,
            &sig,
        );
        assert!(!validate_mc_jwt(&alg_hs, true, now));

        // Reject invalid typ
        let bad_typ = make_jwt(
            r#"{"alg":"RS256","typ":"FAKE"}"#,
            r#"{"xuid":"2535400000000000","exp":1800003600}"#,
            &sig,
        );
        assert!(!validate_mc_jwt(&bad_typ, true, now));

        // Reject all-zero and low-entropy signatures
        let zero_sig = make_jwt(
            r#"{"alg":"RS256","typ":"JWT"}"#,
            r#"{"xuid":"2535400000000000","exp":1800003600}"#,
            &[0u8; 64],
        );
        assert!(!validate_mc_jwt(&zero_sig, true, now));

        let low_ent_sig: Vec<u8> = (0u8..64).map(|i| i % 4).collect();
        let low_ent = make_jwt(
            r#"{"alg":"RS256","typ":"JWT"}"#,
            r#"{"xuid":"2535400000000000","exp":1800003600}"#,
            &low_ent_sig,
        );
        assert!(!validate_mc_jwt(&low_ent, true, now));

        // Reject spoofed claim inside another string value
        let spoofed_claim = make_jwt(
            r#"{"alg":"RS256","typ":"JWT"}"#,
            r#"{"note":"\"xuid\":\"123\"","exp":1800003600}"#,
            &sig,
        );
        assert!(!validate_mc_jwt(&spoofed_claim, true, now));

        // Reject expired token when check_expiry=true, allow when false
        let expired = make_jwt(
            r#"{"alg":"RS256","typ":"JWT"}"#,
            r#"{"xuid":"2535400000000000","exp":1799999000}"#,
            &sig,
        );
        assert!(!validate_mc_jwt(&expired, true, now));
        assert!(validate_mc_jwt(&expired, false, now));

        // Reject future nbf and bad iat
        let future_nbf = make_jwt(
            r#"{"alg":"RS256","typ":"JWT"}"#,
            r#"{"xuid":"2535400000000000","exp":1800003600,"nbf":1800001000}"#,
            &sig,
        );
        assert!(!validate_mc_jwt(&future_nbf, true, now));

        let future_iat = make_jwt(
            r#"{"alg":"RS256","typ":"JWT"}"#,
            r#"{"xuid":"2535400000000000","exp":1800003600,"iat":1800001000}"#,
            &sig,
        );
        assert!(!validate_mc_jwt(&future_iat, true, now));

        // Reject missing MC claim, whitespace, short/long token
        let no_claim = make_jwt(
            r#"{"alg":"RS256","typ":"JWT"}"#,
            r#"{"sub":"someone","exp":1800003600}"#,
            &sig,
        );
        assert!(!validate_mc_jwt(&no_claim, true, now));
        assert!(!validate_mc_jwt(&format!(" {}", valid_rs), true, now));
        assert!(!validate_mc_jwt("a.b.c", true, now));
    }

    #[test]
    fn username_and_uuid_validation() {
        assert!(is_valid_username("PolskieWin"));
        assert!(is_valid_username("ab_"));
        assert!(!is_valid_username("ab"));
        assert!(!is_valid_username("a_very_long_username_17"));
        assert!(!is_valid_username("bad-name"));
        assert!(!is_valid_username("Steve"));
        assert!(!is_valid_username("OFFLINE"));
        assert!(!is_valid_username("cracked"));

        assert!(is_valid_uuid("1234567890abcdef1234567890abcdef"));
        assert!(is_valid_uuid("12345678-90ab-cdef-1234-567890abcdef"));
        assert_eq!(
            normalize_uuid32("12345678-90AB-CDEF-1234-567890ABCDEF").as_deref(),
            Some("1234567890abcdef1234567890abcdef")
        );
        assert!(!is_valid_uuid("00000000-0000-0000-0000-000000000000"));
        assert!(!is_valid_uuid("00000000000000000000000000000000"));
        assert!(!is_valid_uuid("12345678-90ab-cdef-1234-567890abcdeg"));
    }

    #[test]
    fn seal_verify_and_v1_compat_and_symlink_rejection() {
        let dir = make_temp_dir("seal");
        let dir_str = dir.to_str().unwrap();

        // Write a deterministic install key and verify exact libre-auth-v1 HMAC formula.
        let install_key = [0x42u8; 32];
        fs::write(dir.join(AUTH_KEY_FILE_NAME), install_key).unwrap();

        let mut state = AuthState::new();
        state.set_paths(Some(dir_str), Some(dir_str));
        let mac = state
            .compute_account_hmac(
                "12345678-90ab-cdef-1234-567890abcdef",
                "PolskieWin",
                "2535400000000000",
                1_800_003_600,
                "tok-a",
                "ref-b",
            )
            .unwrap();

        let mut combined = [0u8; 64];
        combined[..32].copy_from_slice(unmask_pepper().as_slice());
        combined[32..].copy_from_slice(&install_key);
        let expected_key = sha256(&combined);
        let expected_msg = format!(
            "libre-auth-v1|1234567890abcdef1234567890abcdef|PolskieWin|2535400000000000|1800003600|{}|{}",
            to_hex_lower(&sha256(b"tok-a")),
            to_hex_lower(&sha256(b"ref-b"))
        );
        let expected_mac = hmac_sha256(&expected_key, expected_msg.as_bytes());
        assert_eq!(mac, expected_mac);

        // Symlinked key file must fail closed.
        let sym_dir = make_temp_dir("sym");
        let target = sym_dir.join("real.key");
        fs::write(&target, install_key).unwrap();
        symlink(&target, sym_dir.join(AUTH_KEY_FILE_NAME)).unwrap();
        let mut sym_state = AuthState::new();
        sym_state.set_paths(Some(sym_dir.to_str().unwrap()), Some(""));
        assert!(!sym_state.ensure_hmac_key());

        let _ = fs::remove_dir_all(&dir);
        let _ = fs::remove_dir_all(&sym_dir);
    }

    #[test]
    fn ticket_single_use_and_anti_smuggling() {
        let dir = make_temp_dir("ticket");
        let dir_str = dir.to_str().unwrap();
        let now = 1_800_000_000i64;
        let uuid = "12345678-90ab-cdef-1234-567890abcdef";
        let user = "ValidPlayer";
        let xuid = "2535400000000000";
        let jwt = make_jwt(
            r#"{"alg":"RS256","typ":"JWT"}"#,
            r#"{"xuid":"2535400000000000","exp":1800003600}"#,
            &sample_sig(),
        );
        let refresh = "refresh-token-value";

        {
            let mut st = AUTH_STATE.lock().unwrap();
            st.set_paths(Some(dir_str), Some(dir_str));
            st.clear_ticket();
        }

        let mut tag_buf = [0u8; 65];
        let c_uuid = std::ffi::CString::new(uuid).unwrap();
        let c_user = std::ffi::CString::new(user).unwrap();
        let c_xuid = std::ffi::CString::new(xuid).unwrap();
        let c_jwt = std::ffi::CString::new(jwt.as_str()).unwrap();
        let c_ref = std::ffi::CString::new(refresh).unwrap();
        assert!(libre_auth_seal_account(
            c_uuid.as_ptr(),
            c_user.as_ptr(),
            c_xuid.as_ptr(),
            1_800_003_600,
            c_jwt.as_ptr(),
            c_ref.as_ptr(),
            tag_buf.as_mut_ptr() as *mut c_char,
            tag_buf.len(),
        ));
        let tag_str = CStr::from_bytes_until_nul(&tag_buf)
            .unwrap()
            .to_str()
            .unwrap()
            .to_string();
        let c_tag = std::ffi::CString::new(tag_str.as_str()).unwrap();

        // Authorize -> valid verify succeeds once
        assert!(libre_auth_authorize_launch(
            c_uuid.as_ptr(),
            c_user.as_ptr(),
            c_xuid.as_ptr(),
            1_800_003_600,
            c_jwt.as_ptr(),
            c_ref.as_ptr(),
            c_tag.as_ptr(),
            now,
        ));
        let args = [
            "--username", user,
            "--uuid", uuid,
            "--accessToken", jwt.as_str(),
            "--userType", "msa",
        ];
        assert!(verify_launch_args_impl(&args, now).is_ok());

        // Replay must fail
        assert!(verify_launch_args_impl(&args, now).is_err());

        // Duplicate --username smuggling must fail and consume ticket
        assert!(libre_auth_authorize_launch(
            c_uuid.as_ptr(),
            c_user.as_ptr(),
            c_xuid.as_ptr(),
            1_800_003_600,
            c_jwt.as_ptr(),
            c_ref.as_ptr(),
            c_tag.as_ptr(),
            now,
        ));
        let smuggled = [
            "--username", user,
            "--username", "OtherGuy",
            "--uuid", uuid,
            "--accessToken", jwt.as_str(),
            "--userType", "msa",
        ];
        assert_eq!(
            verify_launch_args_impl(&smuggled, now),
            Err("Duplicate authentication argument blocked")
        );
        assert!(verify_launch_args_impl(&args, now).is_err());

        // Unsupported userType must fail
        assert!(libre_auth_authorize_launch(
            c_uuid.as_ptr(),
            c_user.as_ptr(),
            c_xuid.as_ptr(),
            1_800_003_600,
            c_jwt.as_ptr(),
            c_ref.as_ptr(),
            c_tag.as_ptr(),
            now,
        ));
        let offline_type = [
            "--username", user,
            "--uuid", uuid,
            "--accessToken", jwt.as_str(),
            "--userType", "offline",
        ];
        assert_eq!(
            verify_launch_args_impl(&offline_type, now),
            Err("Unsupported account type")
        );

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn jvm_args_and_mc_launch_detection() {
        let data = "/data/data/org.libre.launcher/files";
        let home = "/data/data/org.libre.launcher/files/game";

        // Forbidden
        assert!(is_forbidden_jvm_arg("-agentlib:jdwp=transport=dt_socket", data, home));
        assert!(is_forbidden_jvm_arg("-agentpath:/data/local/tmp/hook.so", data, home));
        assert!(is_forbidden_jvm_arg("-javaagent:/sdcard/authlib-injector.jar", data, home));
        assert!(is_forbidden_jvm_arg(
            &format!("-javaagent:{}/caciocavallo17/../evil.jar", home),
            data,
            home
        ));
        assert!(is_forbidden_jvm_arg(
            &format!("-javaagent:{}/caciocavallo17/cacio.jar=opt", home),
            data,
            home
        ));
        assert!(is_forbidden_jvm_arg("-Dminecraft.api.auth.host=https://evil.example", data, home));
        assert!(is_forbidden_jvm_arg("-Dyggdrasil.test=1", data, home));
        assert!(is_forbidden_jvm_arg("-Dauthlibinjector.side=client", data, home));
        assert!(is_forbidden_jvm_arg("-Dauthlib.custom=1", data, home));
        assert!(is_forbidden_jvm_arg("-Dcom.mojang.authlib.custom=1", data, home));
        assert!(is_forbidden_jvm_arg("-Dauthserver.host=evil", data, home));
        assert!(is_forbidden_jvm_arg("-Dsessionserver.host=evil", data, home));
        assert!(is_forbidden_jvm_arg("-Daccountserver.host=evil", data, home));
        assert!(is_forbidden_jvm_arg("-Djava.system.class.loader=evil.Loader", data, home));
        assert!(is_forbidden_jvm_arg("-Xrunjdwp:transport=dt_socket", data, home));
        assert!(is_forbidden_jvm_arg("-Xdebug", data, home));

        // Allowed
        assert!(!is_forbidden_jvm_arg(
            &format!("-javaagent:{}/caciocavallo17/cacio-agent.jar", home),
            data,
            home
        ));
        assert!(!is_forbidden_jvm_arg(
            &format!("-javaagent:{}/libre-lib-patcher.jar", data),
            data,
            home
        ));
        assert!(!is_forbidden_jvm_arg("-Xbootclasspath/p:/some/cacio.jar", data, home));
        assert!(!is_forbidden_jvm_arg("--patch-module=java.desktop=foo", data, home));
        assert!(!is_forbidden_jvm_arg("-Xmx2G", data, home));

        // MC launch detection
        assert!(is_minecraft_launch(Some("net.minecraft.client.main.Main"), &[]));
        assert!(is_minecraft_launch(Some("cpw.mods.bootstraplauncher.BootstrapLauncher"), &[]));
        assert!(is_minecraft_launch(Some("com.example.App"), &["--accessToken=abc"]));
        assert!(!is_minecraft_launch(Some("com.example.Installer"), &["--installClient"]));
    }
}
