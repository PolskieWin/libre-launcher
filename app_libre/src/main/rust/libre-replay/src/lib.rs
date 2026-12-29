use jni::objects::{JByteArray, JByteBuffer, JClass};
use jni::sys::{jboolean, jbyteArray, jint, jlong, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use std::collections::VecDeque;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::Mutex;

pub const TRACK_VIDEO: i32 = 0;
pub const TRACK_AUDIO: i32 = 1;
pub const FLAG_KEY_FRAME: i32 = 1;

const MAX_AUDIO_TAIL_US: i64 = 250_000;
const AUDIO_ONLY_EXTRA_WINDOW_US: i64 = 1_000_000;

/// Fixed-capacity circular byte buffer allocated once outside the JVM heap.
struct ByteRing {
    buf: Vec<u8>,
    head: usize,
    tail: usize,
    len: usize,
}

impl ByteRing {
    fn with_capacity(cap: usize) -> Self {
        Self {
            buf: vec![0u8; cap],
            head: 0,
            tail: 0,
            len: 0,
        }
    }

    #[inline]
    fn capacity(&self) -> usize {
        self.buf.len()
    }

    #[inline]
    fn available(&self) -> usize {
        self.buf.len().saturating_sub(self.len)
    }

    fn write(&mut self, data: &[u8]) -> Option<usize> {
        let cap = self.buf.len();
        if data.len() > self.available() || data.is_empty() || cap == 0 {
            return None;
        }
        let start = self.tail;
        let first = (cap - self.tail).min(data.len());
        self.buf[self.tail..self.tail + first].copy_from_slice(&data[..first]);
        let rem = data.len() - first;
        if rem > 0 {
            self.buf[..rem].copy_from_slice(&data[first..]);
        }
        self.tail = (self.tail + data.len()) % cap;
        self.len += data.len();
        Some(start)
    }

    fn drop_front(&mut self, count: usize) {
        let cap = self.buf.len();
        if cap == 0 {
            return;
        }
        let drop_n = count.min(self.len);
        self.head = (self.head + drop_n) % cap;
        self.len -= drop_n;
    }

    fn copy_range_to(&self, offset: usize, size: usize, dst: &mut Vec<u8>) {
        let cap = self.buf.len();
        if cap == 0 || size == 0 {
            return;
        }
        let first = (cap - offset).min(size);
        dst.extend_from_slice(&self.buf[offset..offset + first]);
        let rem = size - first;
        if rem > 0 {
            dst.extend_from_slice(&self.buf[..rem]);
        }
    }

    fn clear(&mut self) {
        self.head = 0;
        self.tail = 0;
        self.len = 0;
    }
}

#[derive(Clone, Copy)]
struct PacketMeta {
    offset: usize,
    size: usize,
    pts_us: i64,
    flags: i32,
}

impl PacketMeta {
    #[inline]
    fn is_key_frame(&self) -> bool {
        (self.flags & FLAG_KEY_FRAME) != 0
    }
}

pub struct ReplayRingBuffer {
    duration_sec: i32,
    video_ring: ByteRing,
    audio_ring: ByteRing,
    video_meta: VecDeque<PacketMeta>,
    audio_meta: VecDeque<PacketMeta>,
}

impl ReplayRingBuffer {
    pub fn new(duration_seconds: i32, max_bytes: usize) -> Self {
        let dur = duration_seconds.clamp(1, 300);
        let safe_max = max_bytes.max(1024);
        let audio_cap = if safe_max >= 4 * 1024 * 1024 {
            (safe_max / 10)
                .clamp(2 * 1024 * 1024, 4 * 1024 * 1024)
                .min(safe_max / 2)
        } else {
            (safe_max / 5).max(256)
        };
        let video_cap = safe_max - audio_cap;
        Self {
            duration_sec: dur,
            video_ring: ByteRing::with_capacity(video_cap),
            audio_ring: ByteRing::with_capacity(audio_cap),
            video_meta: VecDeque::with_capacity((dur as usize) * 65),
            audio_meta: VecDeque::with_capacity((dur as usize) * 55),
        }
    }

    #[inline]
    fn window_us(&self) -> i64 {
        (self.duration_sec as i64) * 1_000_000
    }

    pub fn set_duration(&mut self, duration_seconds: i32) {
        self.duration_sec = duration_seconds.clamp(1, 300);
        self.trim_time_window();
    }

    pub fn clear(&mut self) {
        self.video_ring.clear();
        self.audio_ring.clear();
        self.video_meta.clear();
        self.audio_meta.clear();
    }

    pub fn push_packet(&mut self, track_type: i32, data: &[u8], pts_us: i64, flags: i32) -> bool {
        if data.is_empty() {
            return false;
        }
        match track_type {
            TRACK_VIDEO => self.push_video(data, pts_us, flags),
            TRACK_AUDIO => self.push_audio(data, pts_us, flags),
            _ => false,
        }
    }

    fn push_video(&mut self, data: &[u8], pts_us: i64, flags: i32) -> bool {
        if data.len() > self.video_ring.capacity() {
            return false;
        }
        while self.video_ring.available() < data.len() {
            if !self.evict_oldest_video_gop() {
                // Only one GOP left; clear it to stay strictly keyframe-aligned.
                self.video_ring.clear();
                self.video_meta.clear();
                self.audio_ring.clear();
                self.audio_meta.clear();
                break;
            }
        }
        // Only accept non-keyframe if we already hold a keyframe, or accept keyframes always.
        let is_key = (flags & FLAG_KEY_FRAME) != 0;
        if !is_key && self.video_meta.is_empty() {
            return false;
        }
        let Some(offset) = self.video_ring.write(data) else {
            return false;
        };
        self.video_meta.push_back(PacketMeta {
            offset,
            size: data.len(),
            pts_us,
            flags,
        });
        self.trim_time_window();
        true
    }

    fn push_audio(&mut self, data: &[u8], pts_us: i64, flags: i32) -> bool {
        if data.len() > self.audio_ring.capacity() {
            return false;
        }
        while self.audio_ring.available() < data.len() {
            if let Some(old) = self.audio_meta.pop_front() {
                self.audio_ring.drop_front(old.size);
            } else {
                break;
            }
        }
        let Some(offset) = self.audio_ring.write(data) else {
            return false;
        };
        self.audio_meta.push_back(PacketMeta {
            offset,
            size: data.len(),
            pts_us,
            flags,
        });
        self.trim_audio_before_oldest_video();
        if self.video_meta.is_empty() {
            let cutoff = pts_us.saturating_sub(self.window_us() + AUDIO_ONLY_EXTRA_WINDOW_US);
            self.evict_audio_before(cutoff);
        }
        true
    }

    /// Evicts from index 0 up to (but not including) the next keyframe.
    /// Returns false if there is no subsequent keyframe to land on.
    fn evict_oldest_video_gop(&mut self) -> bool {
        let next_key_idx = self
            .video_meta
            .iter()
            .enumerate()
            .skip(1)
            .find(|(_, m)| m.is_key_frame())
            .map(|(i, _)| i);
        let Some(idx) = next_key_idx else {
            return false;
        };
        for _ in 0..idx {
            if let Some(old) = self.video_meta.pop_front() {
                self.video_ring.drop_front(old.size);
            }
        }
        self.trim_audio_before_oldest_video();
        true
    }

    fn trim_time_window(&mut self) {
        let Some(latest) = self.video_meta.back().map(|m| m.pts_us) else {
            return;
        };
        let cutoff = latest.saturating_sub(self.window_us());
        let mut trim_before = 0usize;
        for (idx, meta) in self.video_meta.iter().enumerate() {
            if meta.pts_us > cutoff {
                break;
            }
            if meta.is_key_frame() {
                trim_before = idx;
            }
        }
        if trim_before > 0 {
            for _ in 0..trim_before {
                if let Some(old) = self.video_meta.pop_front() {
                    self.video_ring.drop_front(old.size);
                }
            }
        }
        self.trim_audio_before_oldest_video();
    }

    fn trim_audio_before_oldest_video(&mut self) {
        if let Some(start_pts) = self.video_meta.front().map(|m| m.pts_us) {
            self.evict_audio_before(start_pts);
        }
    }

    fn evict_audio_before(&mut self, min_pts_us: i64) {
        while let Some(front) = self.audio_meta.front() {
            if front.pts_us < min_pts_us {
                let sz = front.size;
                self.audio_meta.pop_front();
                self.audio_ring.drop_front(sz);
            } else {
                break;
            }
        }
    }

    /// Drains video + audio packets starting at the newest valid video keyframe
    /// at or before `(latest_video_pts - window_us)` (or the oldest keyframe available),
    /// ordered by ascending `pts_us` (video keyframe before audio on tie).
    ///
    /// Wire format (little-endian):
    /// `[count: u32][ (track_type: u8, flags: i32, pts_us: i64, size: u32, payload: [u8; size]) * count ]`
    pub fn drain_clip(&self) -> Option<Vec<u8>> {
        let latest_video_pts = self.video_meta.back()?.pts_us;
        let cutoff = latest_video_pts.saturating_sub(self.window_us());

        let mut start_key_idx: Option<usize> = None;
        let mut first_key_idx: Option<usize> = None;
        for (idx, meta) in self.video_meta.iter().enumerate() {
            if meta.is_key_frame() {
                if first_key_idx.is_none() {
                    first_key_idx = Some(idx);
                }
                if meta.pts_us <= cutoff {
                    start_key_idx = Some(idx);
                }
            }
        }
        let chosen_idx = start_key_idx.or(first_key_idx)?;
        let start_pts_us = self.video_meta[chosen_idx].pts_us;
        let end_audio_pts_us = latest_video_pts.saturating_add(MAX_AUDIO_TAIL_US);

        let v_count = self.video_meta.len() - chosen_idx;
        let mut merged: Vec<(i64, i32, PacketMeta)> = Vec::with_capacity(v_count + self.audio_meta.len());
        let mut total_bytes: usize = 4;

        for meta in self.video_meta.iter().skip(chosen_idx) {
            merged.push((meta.pts_us, TRACK_VIDEO, *meta));
            total_bytes = total_bytes.checked_add(1 + 4 + 8 + 4)?.checked_add(meta.size)?;
        }
        for meta in self.audio_meta.iter() {
            if meta.pts_us >= start_pts_us && meta.pts_us <= end_audio_pts_us {
                merged.push((meta.pts_us, TRACK_AUDIO, *meta));
                total_bytes = total_bytes.checked_add(1 + 4 + 8 + 4)?.checked_add(meta.size)?;
            }
        }

        // Stable sort by timestamp; video (0) precedes audio (1) on exact tie.
        merged.sort_by_key(|(pts, track, _)| (*pts, *track));

        let mut out = Vec::with_capacity(total_bytes);
        out.extend_from_slice(&(merged.len() as u32).to_le_bytes());
        for (_, track, meta) in merged {
            out.push(track as u8);
            out.extend_from_slice(&meta.flags.to_le_bytes());
            out.extend_from_slice(&meta.pts_us.to_le_bytes());
            out.extend_from_slice(&(meta.size as u32).to_le_bytes());
            if track == TRACK_VIDEO {
                self.video_ring.copy_range_to(meta.offset, meta.size, &mut out);
            } else {
                self.audio_ring.copy_range_to(meta.offset, meta.size, &mut out);
            }
        }
        Some(out)
    }
}

static GLOBAL_RING: Mutex<Option<ReplayRingBuffer>> = Mutex::new(None);

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustReplayBuffer_init(
    _env: JNIEnv,
    _class: JClass,
    duration_seconds: jint,
    max_bytes: jlong,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        if max_bytes <= 0 {
            return JNI_FALSE;
        }
        let Ok(mut guard) = GLOBAL_RING.lock() else {
            return JNI_FALSE;
        };
        const MAX_RING_BYTES: i64 = 512 * 1024 * 1024;
        let clamped_max = max_bytes.min(MAX_RING_BYTES).min(usize::MAX as i64) as usize;
        *guard = Some(ReplayRingBuffer::new(duration_seconds, clamped_max));
        JNI_TRUE
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustReplayBuffer_pushPacket(
    env: JNIEnv,
    _class: JClass,
    track_type: jint,
    data: JByteArray,
    offset: jint,
    size: jint,
    pts_us: jlong,
    flags: jint,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        const MAX_PACKET_BYTES: jint = 16 * 1024 * 1024;
        if data.is_null() || offset < 0 || size <= 0 || size > MAX_PACKET_BYTES {
            return JNI_FALSE;
        }
        let mut buf = vec![0i8; size as usize];
        if env.get_byte_array_region(&data, offset, &mut buf).is_err() {
            let _ = env.exception_clear();
            return JNI_FALSE;
        }
        let bytes: &[u8] = unsafe { std::slice::from_raw_parts(buf.as_ptr() as *const u8, buf.len()) };
        let Ok(mut guard) = GLOBAL_RING.lock() else {
            return JNI_FALSE;
        };
        let Some(ref mut ring) = *guard else {
            return JNI_FALSE;
        };
        if ring.push_packet(track_type, bytes, pts_us, flags) {
            JNI_TRUE
        } else {
            JNI_FALSE
        }
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustReplayBuffer_pushDirectBuffer(
    env: JNIEnv,
    _class: JClass,
    track_type: jint,
    buffer: JByteBuffer,
    offset: jint,
    size: jint,
    pts_us: jlong,
    flags: jint,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        if buffer.is_null() || offset < 0 || size <= 0 {
            return JNI_FALSE;
        }
        let Ok(ptr) = env.get_direct_buffer_address(&buffer) else {
            return JNI_FALSE;
        };
        let Ok(cap) = env.get_direct_buffer_capacity(&buffer) else {
            return JNI_FALSE;
        };
        let start = offset as usize;
        let len = size as usize;
        if start.checked_add(len).map_or(true, |end| end > cap) {
            return JNI_FALSE;
        }
        let bytes: &[u8] = unsafe { std::slice::from_raw_parts(ptr.add(start), len) };
        let Ok(mut guard) = GLOBAL_RING.lock() else {
            return JNI_FALSE;
        };
        let Some(ref mut ring) = *guard else {
            return JNI_FALSE;
        };
        if ring.push_packet(track_type, bytes, pts_us, flags) {
            JNI_TRUE
        } else {
            JNI_FALSE
        }
    }))
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustReplayBuffer_setDuration(
    _env: JNIEnv,
    _class: JClass,
    duration_seconds: jint,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        if let Ok(mut guard) = GLOBAL_RING.lock() {
            if let Some(ref mut ring) = *guard {
                ring.set_duration(duration_seconds);
            }
        }
    }));
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustReplayBuffer_clear(
    _env: JNIEnv,
    _class: JClass,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        if let Ok(mut guard) = GLOBAL_RING.lock() {
            if let Some(ref mut ring) = *guard {
                ring.clear();
            }
        }
    }));
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustReplayBuffer_drainClip(
    env: JNIEnv,
    _class: JClass,
) -> jbyteArray {
    catch_unwind(AssertUnwindSafe(|| {
        let blob = {
            let Ok(guard) = GLOBAL_RING.lock() else {
                return std::ptr::null_mut();
            };
            let Some(ref ring) = *guard else {
                return std::ptr::null_mut();
            };
            ring.drain_clip()
        };
        let Some(bytes) = blob else {
            return std::ptr::null_mut();
        };
        env.byte_array_from_slice(&bytes)
            .map(|a| a.into_raw())
            .unwrap_or_else(|_| {
                let _ = env.exception_clear();
                std::ptr::null_mut()
            })
    }))
    .unwrap_or_else(|_| std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustReplayBuffer_release(
    _env: JNIEnv,
    _class: JClass,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        if let Ok(mut guard) = GLOBAL_RING.lock() {
            *guard = None;
        }
    }));
}

#[cfg(test)]
mod tests {
    use super::*;

    fn decode_blob(blob: &[u8]) -> Vec<(i32, i32, i64, Vec<u8>)> {
        let count = u32::from_le_bytes(blob[0..4].try_into().unwrap()) as usize;
        let mut cur = 4usize;
        let mut out = Vec::with_capacity(count);
        for _ in 0..count {
            let track = blob[cur] as i32;
            cur += 1;
            let flags = i32::from_le_bytes(blob[cur..cur + 4].try_into().unwrap());
            cur += 4;
            let pts = i64::from_le_bytes(blob[cur..cur + 8].try_into().unwrap());
            cur += 8;
            let size = u32::from_le_bytes(blob[cur..cur + 4].try_into().unwrap()) as usize;
            cur += 4;
            let payload = blob[cur..cur + size].to_vec();
            cur += size;
            out.push((track, flags, pts, payload));
        }
        assert_eq!(cur, blob.len());
        out
    }

    #[test]
    fn evicts_video_on_keyframe_boundary_and_drains_ordered_av() {
        // Small ring forces GOP eviction while preserving audio alignment.
        let mut ring = ReplayRingBuffer::new(15, 1600);
        // GOP 1: keyframe at 0s, delta at 0.5s
        assert!(ring.push_packet(TRACK_VIDEO, &[10u8; 300], 0, FLAG_KEY_FRAME));
        assert!(ring.push_packet(TRACK_AUDIO, &[1u8; 50], 100_000, 0));
        assert!(ring.push_packet(TRACK_VIDEO, &[11u8; 300], 500_000, 0));
        assert!(ring.push_packet(TRACK_AUDIO, &[2u8; 50], 600_000, 0));

        // GOP 2: keyframe at 1s, delta at 1.5s
        assert!(ring.push_packet(TRACK_VIDEO, &[20u8; 300], 1_000_000, FLAG_KEY_FRAME));
        assert!(ring.push_packet(TRACK_AUDIO, &[3u8; 50], 1_000_000, 0));
        assert!(ring.push_packet(TRACK_VIDEO, &[21u8; 300], 1_500_000, 0));

        // GOP 3 triggers wrap + eviction of GOP 1 strictly to GOP 2 keyframe
        assert!(ring.push_packet(TRACK_VIDEO, &[30u8; 300], 2_000_000, FLAG_KEY_FRAME));
        assert!(ring.push_packet(TRACK_AUDIO, &[4u8; 50], 2_050_000, 0));

        let blob = ring.drain_clip().expect("expected non-empty clip");
        let packets = decode_blob(&blob);
        assert!(!packets.is_empty());

        // First video packet must be a keyframe (GOP 2 at 1s)
        let first_video = packets.iter().find(|p| p.0 == TRACK_VIDEO).unwrap();
        assert_eq!(first_video.1 & FLAG_KEY_FRAME, FLAG_KEY_FRAME);
        assert_eq!(first_video.2, 1_000_000);
        assert_eq!(first_video.3[0], 20);

        // No audio prior to first kept video keyframe
        assert!(packets
            .iter()
            .filter(|p| p.0 == TRACK_AUDIO)
            .all(|p| p.2 >= first_video.2));

        // Timestamps are non-decreasing; video precedes audio on tie at 1s
        for w in packets.windows(2) {
            assert!(w[0].2 <= w[1].2);
            if w[0].2 == w[1].2 {
                assert!(w[0].0 <= w[1].0);
            }
        }
        // Last packet payload integrity across ring wrap
        let last_video = packets.iter().rev().find(|p| p.0 == TRACK_VIDEO).unwrap();
        assert_eq!(last_video.2, 2_000_000);
        assert_eq!(last_video.3, vec![30u8; 300]);
    }

    #[test]
    fn trims_time_window_to_keyframe_and_drops_leading_delta() {
        let mut ring = ReplayRingBuffer::new(2, 64 * 1024);
        // Delta before any keyframe must be ignored
        assert!(!ring.push_packet(TRACK_VIDEO, &[9u8; 64], 0, 0));
        assert!(ring.drain_clip().is_none());

        // Keyframes at 0s, 2s, 4s with window = 2s -> keeps 2s..4s
        assert!(ring.push_packet(TRACK_VIDEO, &[1u8; 64], 0, FLAG_KEY_FRAME));
        assert!(ring.push_packet(TRACK_AUDIO, &[1u8; 16], 500_000, 0));
        assert!(ring.push_packet(TRACK_VIDEO, &[2u8; 64], 2_000_000, FLAG_KEY_FRAME));
        assert!(ring.push_packet(TRACK_AUDIO, &[2u8; 16], 2_500_000, 0));
        assert!(ring.push_packet(TRACK_VIDEO, &[3u8; 64], 4_000_000, FLAG_KEY_FRAME));

        let packets = decode_blob(&ring.drain_clip().unwrap());
        let first_video = packets.iter().find(|p| p.0 == TRACK_VIDEO).unwrap();
        assert_eq!(first_video.2, 2_000_000);
        assert_eq!(first_video.3[0], 2);
        assert_eq!(packets.len(), 3); // v@2s, a@2.5s, v@4s
    }
}
