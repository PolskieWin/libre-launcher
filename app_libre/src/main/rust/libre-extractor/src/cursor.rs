use serde_json::json;

pub fn is_png(bytes: &[u8]) -> bool {
    bytes.len() >= 8 && &bytes[0..4] == b"\x89PNG"
}

pub fn is_jpeg(bytes: &[u8]) -> bool {
    bytes.len() >= 3 && bytes[0] == 0xFF && bytes[1] == 0xD8 && bytes[2] == 0xFF
}

pub fn is_riff_ani(bytes: &[u8]) -> bool {
    bytes.len() >= 12 && &bytes[0..4] == b"RIFF" && &bytes[8..12] == b"ACON"
}

fn read_u32_le(data: &[u8], offset: usize) -> Option<u32> {
    let slice = data.get(offset..offset + 4)?;
    Some(u32::from_le_bytes([slice[0], slice[1], slice[2], slice[3]]))
}

pub fn extract_first_ani_frame(ani_bytes: &[u8]) -> Option<&[u8]> {
    if ani_bytes.len() < 20 {
        return None;
    }
    for i in 12..ani_bytes.len() - 8 {
        if ani_bytes[i..i + 4].eq_ignore_ascii_case(b"icon") {
            let chunk_size = read_u32_le(ani_bytes, i + 4)? as usize;
            let start = i + 8;
            let end = start.checked_add(chunk_size)?;
            if chunk_size > 0 && end <= ani_bytes.len() {
                return Some(&ani_bytes[start..end]);
            }
        }
    }
    None
}

pub fn parse_ani_index_json(ani_bytes: &[u8]) -> String {
    if !is_riff_ani(ani_bytes) {
        return "{}".to_string();
    }
    let mut num_frames: u32 = 0;
    let mut num_steps: u32 = 0;
    let mut default_rate: u32 = 6;
    let mut seq: Vec<u32> = Vec::new();
    let mut rates: Vec<u32> = Vec::new();
    let mut frames: Vec<serde_json::Value> = Vec::new();

    let mut offset: usize = 12;
    while offset + 8 <= ani_bytes.len() {
        let chunk_id = &ani_bytes[offset..offset + 4];
        let Some(chunk_size_u32) = read_u32_le(ani_bytes, offset + 4) else { break };
        let chunk_size = chunk_size_u32 as usize;
        let data_start = offset + 8;
        let Some(data_end) = data_start.checked_add(chunk_size) else { break };
        if data_end > ani_bytes.len() {
            break;
        }
        let next_offset = if chunk_size % 2 != 0 { data_end + 1 } else { data_end };

        if chunk_id == b"anih" && chunk_size >= 36 {
            num_frames = read_u32_le(ani_bytes, data_start + 4).unwrap_or(0);
            num_steps = read_u32_le(ani_bytes, data_start + 8).unwrap_or(0);
            default_rate = read_u32_le(ani_bytes, data_start + 28).unwrap_or(6);
        } else if chunk_id == b"seq " {
            for i in 0..(chunk_size / 4) {
                if let Some(v) = read_u32_le(ani_bytes, data_start + i * 4) {
                    seq.push(v);
                }
            }
        } else if chunk_id == b"rate" {
            for i in 0..(chunk_size / 4) {
                if let Some(v) = read_u32_le(ani_bytes, data_start + i * 4) {
                    rates.push(v);
                }
            }
        } else if chunk_id == b"LIST" && chunk_size >= 4 && &ani_bytes[data_start..data_start + 4] == b"fram" {
            let mut sub_off = data_start + 4;
            while sub_off + 8 <= data_end {
                let sub_id = &ani_bytes[sub_off..sub_off + 4];
                let Some(sub_size_u32) = read_u32_le(ani_bytes, sub_off + 4) else { break };
                let sub_size = sub_size_u32 as usize;
                let sub_start = sub_off + 8;
                let Some(sub_end) = sub_start.checked_add(sub_size) else { break };
                if sub_end > data_end {
                    break;
                }
                if sub_id == b"icon" && sub_size > 0 {
                    frames.push(json!({ "offset": sub_start, "len": sub_size }));
                }
                sub_off = if sub_size % 2 != 0 { sub_end + 1 } else { sub_end };
            }
        }

        offset = next_offset;
    }

    json!({
        "numFrames": num_frames,
        "numSteps": num_steps,
        "defaultRate": default_rate,
        "seq": seq,
        "rates": rates,
        "frames": frames,
    })
    .to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_magic_checks() {
        assert!(is_png(b"\x89PNG\r\n\x1a\n"));
        assert!(is_jpeg(&[0xFF, 0xD8, 0xFF, 0xE0]));
        assert!(is_riff_ani(b"RIFF\x24\x00\x00\x00ACON"));
        assert!(!is_riff_ani(b"RIFF\x24\x00\x00\x00WAVE"));
    }

    #[test]
    fn test_extract_first_ani_frame() {
        let mut buf = b"RIFF\x00\x00\x00\x00ACONicon".to_vec();
        buf.extend_from_slice(&4u32.to_le_bytes());
        buf.extend_from_slice(&[1, 2, 3, 4]);
        assert_eq!(extract_first_ani_frame(&buf), Some(&[1u8, 2, 3, 4][..]));
    }
}
