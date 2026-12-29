use futures_util::future::{select, Either};
use futures_util::{stream, StreamExt};
use jni::objects::{JClass, JString};
use jni::sys::{jint, jlong};
use jni::JNIEnv;
use reqwest::header::{CONNECTION, RETRY_AFTER};
use reqwest::Client;
use serde::Deserialize;
use sha1::{Digest, Sha1};
use std::collections::HashSet;
use std::ffi::OsString;
use std::future::Future;
use std::path::{Path, PathBuf};
use std::pin::pin;
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering};
use std::sync::Arc;
use std::time::Duration;
use tokio::fs;
use tokio::io::{AsyncReadExt, AsyncWriteExt};

const REQUEST_TIMEOUT: Duration = Duration::from_secs(20);
const CHUNK_TIMEOUT: Duration = Duration::from_secs(20);

static PROGRESS_BYTES: AtomicU64 = AtomicU64::new(0);
static PROGRESS_FILES_DONE: AtomicUsize = AtomicUsize::new(0);
static CANCEL_FLAG: AtomicBool = AtomicBool::new(false);
static PART_SEQ: AtomicU64 = AtomicU64::new(0);

#[derive(Deserialize, Clone, Debug)]
pub struct DownloadItem {
    pub url: String,
    pub dest: String,
    pub sha1: Option<String>,
}

pub fn normalize_url(raw: &str) -> String {
    if raw.contains("/net/java/dev/jna/jna/") && raw.ends_with(".aar") && raw.contains("-mojang") {
        raw.replace("-mojang", "")
    } else {
        raw.to_string()
    }
}

fn part_path_for(dest: &Path) -> PathBuf {
    let seq = PART_SEQ.fetch_add(1, Ordering::Relaxed);
    let mut os: OsString = dest.as_os_str().to_os_string();
    os.push(format!(".part.{}", seq));
    PathBuf::from(os)
}

fn is_retryable_status(code: u16) -> bool {
    code == 408 || code == 429 || (500..=599).contains(&code)
}

fn parse_retry_after(resp: &reqwest::Response) -> Option<Duration> {
    let raw = resp.headers().get(RETRY_AFTER)?.to_str().ok()?.trim();
    let secs = raw.parse::<u64>().ok()?;
    Some(Duration::from_secs(secs.clamp(1, 5)))
}

async fn wait_for_cancel(cancelled: &AtomicBool) {
    while !cancelled.load(Ordering::Relaxed) {
        tokio::time::sleep(Duration::from_millis(200)).await;
    }
}

async fn run_cancellable_timeout<F, T>(
    timeout: Duration,
    cancelled: &AtomicBool,
    fut: F,
) -> Result<T, &'static str>
where
    F: Future<Output = T>,
{
    let timed = pin!(tokio::time::timeout(timeout, fut));
    let cancel = pin!(wait_for_cancel(cancelled));
    match select(timed, cancel).await {
        Either::Left((Ok(val), _)) => Ok(val),
        Either::Left((Err(_), _)) => Err("timeout"),
        Either::Right(((), _)) => Err("cancelled"),
    }
}

async fn cancellable_sleep(duration: Duration, cancelled: &AtomicBool) -> bool {
    !matches!(
        run_cancellable_timeout(duration, cancelled, std::future::pending::<()>()).await,
        Err("cancelled")
    )
}

fn dedup_items_by_dest(items: Vec<DownloadItem>) -> Vec<DownloadItem> {
    let mut seen = HashSet::with_capacity(items.len());
    items
        .into_iter()
        .filter(|item| seen.insert(item.dest.clone()))
        .collect()
}

async fn verify_existing(path: &Path, expected_sha1: &str) -> bool {
    let Ok(mut file) = fs::File::open(path).await else {
        return false;
    };
    let mut hasher = Sha1::new();
    let mut buf = vec![0u8; 64 * 1024];
    loop {
        match file.read(&mut buf).await {
            Ok(0) => break,
            Ok(n) => hasher.update(&buf[..n]),
            Err(_) => return false,
        }
    }
    hex::encode(hasher.finalize()).eq_ignore_ascii_case(expected_sha1)
}

async fn fetch_one(
    client: &Client,
    item: DownloadItem,
    bytes_done: &AtomicU64,
    files_done: &AtomicUsize,
    cancelled: &AtomicBool,
) -> Result<(), String> {
    if cancelled.load(Ordering::Relaxed) {
        return Err("cancelled".to_string());
    }
    let dest = PathBuf::from(&item.dest);
    if let Some(ref expected) = item.sha1 {
        if fs::try_exists(&dest).await.unwrap_or(false) && verify_existing(&dest, expected).await {
            if let Ok(meta) = fs::metadata(&dest).await {
                bytes_done.fetch_add(meta.len(), Ordering::Relaxed);
            }
            files_done.fetch_add(1, Ordering::Relaxed);
            return Ok(());
        }
    }
    if let Some(parent) = dest.parent() {
        fs::create_dir_all(parent).await.map_err(|e| e.to_string())?;
    }

    let url = normalize_url(&item.url);
    let tmp_path = part_path_for(&dest);
    let mut last_err = String::new();
    let mut next_backoff: Option<Duration> = None;

    for attempt in 0..4u32 {
        if cancelled.load(Ordering::Relaxed) {
            let _ = fs::remove_file(&tmp_path).await;
            return Err("cancelled".to_string());
        }
        if attempt > 0 {
            let delay = next_backoff
                .take()
                .unwrap_or_else(|| Duration::from_millis(250 * (1u64 << attempt)));
            if !cancellable_sleep(delay, cancelled).await {
                let _ = fs::remove_file(&tmp_path).await;
                return Err("cancelled".to_string());
            }
        }
        let mut req = client.get(&url);
        if attempt > 0 {
            req = req.header(CONNECTION, "close");
        }
        let resp = match run_cancellable_timeout(REQUEST_TIMEOUT, cancelled, req.send()).await {
            Err("cancelled") => {
                let _ = fs::remove_file(&tmp_path).await;
                return Err("cancelled".to_string());
            }
            Err(_) => {
                last_err = format!("request timeout for {}", url);
                continue;
            }
            Ok(Ok(r)) if r.status().is_success() => r,
            Ok(Ok(r)) => {
                let code = r.status().as_u16();
                last_err = format!("HTTP {} for {}", r.status(), url);
                if !is_retryable_status(code) {
                    let _ = fs::remove_file(&tmp_path).await;
                    return Err(last_err);
                }
                next_backoff = parse_retry_after(&r);
                continue;
            }
            Ok(Err(e)) => {
                last_err = e.to_string();
                continue;
            }
        };

        let raw_file = match fs::File::create(&tmp_path).await {
            Ok(f) => f,
            Err(e) => {
                last_err = e.to_string();
                continue;
            }
        };
        let mut file = tokio::io::BufWriter::with_capacity(64 * 1024, raw_file);
        let mut hasher = Sha1::new();
        let mut chunks = resp.bytes_stream();
        let mut ok = true;

        loop {
            match run_cancellable_timeout(CHUNK_TIMEOUT, cancelled, chunks.next()).await {
                Err("cancelled") => {
                    drop(file);
                    let _ = fs::remove_file(&tmp_path).await;
                    return Err("cancelled".to_string());
                }
                Err(_) => {
                    last_err = format!("stream read timeout for {}", url);
                    ok = false;
                    break;
                }
                Ok(None) => break,
                Ok(Some(Ok(chunk))) => {
                    hasher.update(&chunk);
                    if let Err(e) = file.write_all(&chunk).await {
                        last_err = e.to_string();
                        ok = false;
                        break;
                    }
                    bytes_done.fetch_add(chunk.len() as u64, Ordering::Relaxed);
                }
                Ok(Some(Err(e))) => {
                    last_err = e.to_string();
                    ok = false;
                    break;
                }
            }
        }
        if !ok {
            drop(file);
            let _ = fs::remove_file(&tmp_path).await;
            continue;
        }
        if let Err(e) = file.flush().await {
            drop(file);
            let _ = fs::remove_file(&tmp_path).await;
            last_err = e.to_string();
            continue;
        }
        drop(file);

        if let Some(ref expected) = item.sha1 {
            if !hex::encode(hasher.finalize()).eq_ignore_ascii_case(expected) {
                last_err = format!("SHA-1 mismatch: {}", item.dest);
                let _ = fs::remove_file(&tmp_path).await;
                continue;
            }
        }

        if let Err(e) = fs::rename(&tmp_path, &dest).await {
            let _ = fs::remove_file(&tmp_path).await;
            last_err = e.to_string();
            continue;
        }
        files_done.fetch_add(1, Ordering::Relaxed);
        return Ok(());
    }

    let _ = fs::remove_file(&tmp_path).await;
    Err(last_err)
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustDownloader_downloadBatch(
    mut env: JNIEnv,
    _class: JClass,
    manifest_json: JString,
    concurrency: jint,
) -> jint {
    let json_str: String = match env.get_string(&manifest_json) {
        Ok(s) => s.into(),
        Err(_) => return -1,
    };
    let items: Vec<DownloadItem> = match serde_json::from_str(&json_str) {
        Ok(v) => v,
        Err(_) => return -2,
    };
    let items = dedup_items_by_dest(items);
    if items.is_empty() {
        return 0;
    }

    PROGRESS_BYTES.store(0, Ordering::Relaxed);
    PROGRESS_FILES_DONE.store(0, Ordering::Relaxed);
    CANCEL_FLAG.store(false, Ordering::Relaxed);

    let workers = concurrency.clamp(2, 16) as usize;
    let client = match Client::builder()
        .user_agent("LibreLauncher/4.00")
        .pool_max_idle_per_host(workers)
        .pool_idle_timeout(Duration::from_secs(15))
        .tcp_keepalive(Some(Duration::from_secs(15)))
        .tcp_nodelay(true)
        .connect_timeout(Duration::from_secs(10))
        .read_timeout(Duration::from_secs(20))
        .build()
    {
        Ok(c) => c,
        Err(_) => return -3,
    };

    let rt = match tokio::runtime::Builder::new_multi_thread()
        .worker_threads(4)
        .enable_all()
        .build()
    {
        Ok(r) => r,
        Err(_) => return -4,
    };

    let failed = Arc::new(AtomicUsize::new(0));
    rt.block_on(async {
        stream::iter(items)
            .for_each_concurrent(workers, |item| {
                let c = client.clone();
                let f = failed.clone();
                async move {
                    if fetch_one(&c, item, &PROGRESS_BYTES, &PROGRESS_FILES_DONE, &CANCEL_FLAG)
                        .await
                        .is_err()
                    {
                        f.fetch_add(1, Ordering::Relaxed);
                    }
                }
            })
            .await;
    });

    let was_cancelled = CANCEL_FLAG.load(Ordering::Relaxed);
    let failed_count = failed.load(Ordering::Relaxed) as jint;
    drop(client);
    rt.shutdown_timeout(Duration::from_secs(2));

    if was_cancelled {
        return -5;
    }
    failed_count
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustDownloader_getProgressBytes(
    _env: JNIEnv,
    _class: JClass,
) -> jlong {
    PROGRESS_BYTES.load(Ordering::Relaxed) as jlong
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustDownloader_getCompletedFiles(
    _env: JNIEnv,
    _class: JClass,
) -> jint {
    PROGRESS_FILES_DONE.load(Ordering::Relaxed) as jint
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustDownloader_resetProgress(
    _env: JNIEnv,
    _class: JClass,
) {
    PROGRESS_BYTES.store(0, Ordering::Relaxed);
    PROGRESS_FILES_DONE.store(0, Ordering::Relaxed);
    CANCEL_FLAG.store(false, Ordering::Relaxed);
}

#[no_mangle]
pub extern "system" fn Java_org_libre_launcher_RustDownloader_cancelBatch(
    _env: JNIEnv,
    _class: JClass,
) {
    CANCEL_FLAG.store(true, Ordering::Relaxed);
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn normalizes_mojang_jna_aar_only() {
        let aar = "https://maven-central-eu.storage-download.googleapis.com/maven2/net/java/dev/jna/jna/5.19.1-mojang/jna-5.19.1-mojang.aar";
        assert_eq!(
            normalize_url(aar),
            "https://maven-central-eu.storage-download.googleapis.com/maven2/net/java/dev/jna/jna/5.19.1/jna-5.19.1.aar"
        );

        let jar = "https://libraries.minecraft.net/net/java/dev/jna/jna/5.19.1-mojang/jna-5.19.1-mojang.jar";
        assert_eq!(normalize_url(jar), jar);
    }

    #[test]
    fn part_path_preserves_extension_uniqueness() {
        let a = part_path_for(Path::new("/tmp/jna-5.19.1.jar"));
        let b = part_path_for(Path::new("/tmp/jna-5.19.1.aar"));
        let c = part_path_for(Path::new("/tmp/jna-5.19.1.aar"));
        assert_ne!(a, b);
        assert_ne!(b, c);
        assert!(a.to_str().unwrap().starts_with("/tmp/jna-5.19.1.jar.part."));
        assert!(b.to_str().unwrap().starts_with("/tmp/jna-5.19.1.aar.part."));
    }

    #[test]
    fn retryable_status_classification() {
        for code in [400u16, 401, 403, 404] {
            assert!(!is_retryable_status(code), "expected {code} non-retryable");
        }
        for code in [408u16, 429, 500, 502, 503, 504] {
            assert!(is_retryable_status(code), "expected {code} retryable");
        }
    }

    #[test]
    fn dedup_items_preserves_first_by_dest() {
        let items = vec![
            DownloadItem {
                url: "https://example.com/a1".to_string(),
                dest: "/d/a".to_string(),
                sha1: None,
            },
            DownloadItem {
                url: "https://example.com/b".to_string(),
                dest: "/d/b".to_string(),
                sha1: None,
            },
            DownloadItem {
                url: "https://example.com/a2".to_string(),
                dest: "/d/a".to_string(),
                sha1: None,
            },
        ];
        let deduped = dedup_items_by_dest(items);
        assert_eq!(deduped.len(), 2);
        assert_eq!(deduped[0].url, "https://example.com/a1");
        assert_eq!(deduped[1].url, "https://example.com/b");
    }

    #[test]
    fn cancellable_timeout_triggers_on_stalled_future() {
        let rt = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(1)
            .enable_time()
            .build()
            .unwrap();
        let flag = AtomicBool::new(false);
        let res = rt.block_on(run_cancellable_timeout(
            Duration::from_millis(40),
            &flag,
            std::future::pending::<()>(),
        ));
        assert_eq!(res, Err("timeout"));
    }

    #[test]
    fn cancellable_timeout_exits_on_cancel_flag() {
        let rt = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(1)
            .enable_time()
            .build()
            .unwrap();
        let flag = AtomicBool::new(false);
        let start = std::time::Instant::now();
        let (res, ()) = rt.block_on(futures_util::future::join(
            run_cancellable_timeout(Duration::from_secs(5), &flag, std::future::pending::<()>()),
            async {
                tokio::time::sleep(Duration::from_millis(50)).await;
                flag.store(true, Ordering::Relaxed);
            },
        ));
        assert_eq!(res, Err("cancelled"));
        assert!(start.elapsed() < Duration::from_secs(1));
    }
}
