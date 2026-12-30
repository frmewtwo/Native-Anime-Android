use serde::{Deserialize, Serialize, de::DeserializeOwned};
use std::{
    collections::HashMap,
    fs::{self, File, OpenOptions},
    hash::{DefaultHasher, Hash, Hasher},
    io::{Read, Write},
    path::{Path, PathBuf},
    sync::{
        Arc, Mutex, OnceLock, RwLock, Weak,
        atomic::{AtomicU64, Ordering},
    },
    time::{Duration, SystemTime, UNIX_EPOCH},
};
use tokio::sync::{Mutex as AsyncMutex, OwnedMutexGuard};

const DIRECTORY: &str = "catalog-v1";
const ENTRY_LIMIT: usize = 256 * 1024;
const FILE_LIMIT: usize = 128;
static DIRECTORY_ROOT: RwLock<Option<PathBuf>> = RwLock::new(None);
static NEXT_FILE: AtomicU64 = AtomicU64::new(0);
static WRITES: Mutex<()> = Mutex::new(());
static REQUESTS: OnceLock<Mutex<HashMap<String, Weak<AsyncMutex<()>>>>> = OnceLock::new();
#[cfg(test)]
pub(crate) static TEST_CACHE_LOCK: Mutex<()> = Mutex::new(());

fn directory_root() -> Option<PathBuf> {
    DIRECTORY_ROOT
        .read()
        .unwrap_or_else(|e| e.into_inner())
        .clone()
}

#[uniffi::export]
pub fn configure_catalog_cache(cache_dir: String) {
    let root = PathBuf::from(cache_dir);
    if root.is_absolute() {
        *DIRECTORY_ROOT.write().unwrap_or_else(|e| e.into_inner()) = Some(root.join(DIRECTORY));
    }
}

#[uniffi::export]
pub fn clear_catalog_cache() -> bool {
    crate::anilist::clear_search_cache();
    crate::artwork::clear_memory_cache();
    let Some(root) = directory_root() else {
        return true;
    };
    let _write = WRITES.lock().unwrap_or_else(|e| e.into_inner());
    dir_index_map()
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .remove(&root);
    match fs::remove_dir_all(root) {
        Ok(()) => true,
        Err(error) => error.kind() == std::io::ErrorKind::NotFound,
    }
}

pub(crate) async fn request(key: &str) -> OwnedMutexGuard<()> {
    let gate = {
        let mut requests = REQUESTS
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        if let Some(gate) = requests.get(key).and_then(Weak::upgrade) {
            gate
        } else {
            requests.retain(|_, gate| gate.strong_count() > 0);
            let gate = Arc::new(AsyncMutex::new(()));
            requests.insert(key.to_owned(), Arc::downgrade(&gate));
            gate
        }
    };
    gate.lock_owned().await
}

pub(crate) async fn get<T: DeserializeOwned + Send + 'static>(key: &str) -> Option<(T, Duration)> {
    get_with_grace(key, Duration::ZERO).await
}

pub(crate) async fn get_with_grace<T: DeserializeOwned + Send + 'static>(
    key: &str,
    grace: Duration,
) -> Option<(T, Duration)> {
    let root = directory_root()?;
    let key = key.to_owned();
    tokio::task::spawn_blocking(move || read(&root, &key, timestamp()?, grace))
        .await
        .ok()
        .flatten()
}

pub(crate) async fn put<T: Serialize + Send + 'static>(key: &str, value: T, lifetime: Duration) {
    if let Some(root) = directory_root() {
        let key = key.to_owned();
        let _ = tokio::task::spawn_blocking(move || {
            let Some(now) = timestamp() else { return };
            let Some(expires) = now.checked_add(lifetime.as_secs()) else {
                return;
            };
            let _ = write(&root, &key, value, now, expires);
        })
        .await;
    }
}

pub(crate) async fn remove(key: &str) {
    if let Some(root) = directory_root() {
        let path = path_for(&root, key);
        let _ = tokio::task::spawn_blocking(move || {
            let _write = WRITES.lock().unwrap_or_else(|e| e.into_inner());
            let _ = fs::remove_file(&path);
            if let Some(index) = dir_index_map()
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .get_mut(&root)
            {
                index.remove(&path);
            }
        })
        .await;
    }
}

fn timestamp() -> Option<u64> {
    Some(SystemTime::now().duration_since(UNIX_EPOCH).ok()?.as_secs())
}

#[derive(Serialize, Deserialize)]
struct Stored<T> {
    key: String,
    created: u64,
    expires: u64,
    value: T,
}

pub(crate) fn fingerprint(value: impl Hash) -> u64 {
    let mut hash = DefaultHasher::new();
    value.hash(&mut hash);
    hash.finish()
}

fn path_for(root: &Path, key: &str) -> PathBuf {
    root.join(format!("{:016x}.json", fingerprint(key)))
}

fn read<T: DeserializeOwned>(
    root: &Path,
    key: &str,
    now: u64,
    grace: Duration,
) -> Option<(T, Duration)> {
    let mut data = Vec::new();
    File::open(path_for(root, key))
        .ok()?
        .take(ENTRY_LIMIT as u64 + 1)
        .read_to_end(&mut data)
        .ok()?;
    if data.len() > ENTRY_LIMIT {
        return None;
    }
    let entry: Stored<T> = serde_json::from_slice(&data).ok()?;
    if entry.key != key
        || now < entry.created
        || now >= entry.expires.saturating_add(grace.as_secs())
    {
        return None;
    }
    Some((
        entry.value,
        Duration::from_secs(entry.expires.saturating_sub(now)),
    ))
}

static DIR_INDEX: OnceLock<Mutex<HashMap<PathBuf, DirIndex>>> = OnceLock::new();

#[derive(Default)]
struct DirIndex {
    initialized: bool,
    entries: HashMap<PathBuf, SystemTime>,
}

impl DirIndex {
    fn ensure_loaded(&mut self, root: &Path) -> std::io::Result<()> {
        if self.initialized {
            return Ok(());
        }
        self.entries.clear();
        for entry in fs::read_dir(root)?.filter_map(Result::ok) {
            let path = entry.path();
            match path.extension().and_then(|ext| ext.to_str()) {
                Some("json") => {
                    let modified = fs::metadata(&path)
                        .and_then(|m| m.modified())
                        .unwrap_or(UNIX_EPOCH);
                    self.entries.insert(path, modified);
                }
                Some("partial") => {
                    let _ = fs::remove_file(path);
                }
                _ => {}
            }
        }
        self.initialized = true;
        Ok(())
    }

    fn record_and_evict(&mut self, root: &Path, path: PathBuf, modified: SystemTime) {
        if self.ensure_loaded(root).is_err() {
            return;
        }
        self.entries.insert(path, modified);
        let excess = self.entries.len().saturating_sub(FILE_LIMIT);
        if excess == 0 {
            return;
        }
        let mut sorted: Vec<_> = self
            .entries
            .iter()
            .map(|(p, t)| (*t, p.clone()))
            .collect();
        sorted.sort_unstable();
        for (_, old_path) in sorted.into_iter().take(excess) {
            let _ = fs::remove_file(&old_path);
            self.entries.remove(&old_path);
        }
    }

    fn remove(&mut self, path: &Path) {
        self.entries.remove(path);
    }
}

fn dir_index_map() -> &'static Mutex<HashMap<PathBuf, DirIndex>> {
    DIR_INDEX.get_or_init(|| Mutex::new(HashMap::new()))
}

fn write<T: Serialize>(
    root: &Path,
    key: &str,
    value: T,
    created: u64,
    expires: u64,
) -> std::io::Result<()> {
    let data = serde_json::to_vec(&Stored {
        key: key.to_owned(),
        created,
        expires,
        value,
    })?;
    if data.len() > ENTRY_LIMIT {
        return Ok(());
    }
    let _write = WRITES.lock().unwrap_or_else(|e| e.into_inner());
    fs::create_dir_all(root)?;
    let target = path_for(root, key);
    let temp = root.join(format!(
        "{}-{}.partial",
        std::process::id(),
        NEXT_FILE.fetch_add(1, Ordering::Relaxed),
    ));
    let mut file = OpenOptions::new()
        .create_new(true)
        .write(true)
        .open(&temp)?;
    let result = file.write_all(&data);
    drop(file);
    if let Err(error) = result.and_then(|()| fs::rename(&temp, &target)) {
        let _ = fs::remove_file(temp);
        return Err(error);
    }

    let modified = fs::metadata(&target)
        .and_then(|m| m.modified())
        .unwrap_or_else(|_| SystemTime::now());
    let mut indices = dir_index_map().lock().unwrap_or_else(|e| e.into_inner());
    let index = indices.entry(root.to_path_buf()).or_default();
    index.record_and_evict(root, target, modified);
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::Instant;

    #[test]
    fn reads_only_exact_unexpired_entries_including_negative_results() {
        let root = std::env::temp_dir().join(format!("still-cache-test-{}", std::process::id()));
        let _ = fs::remove_dir_all(&root);
        write(&root, "artwork", None::<u32>, 100, 130).unwrap();
        assert_eq!(
            read::<Option<u32>>(&root, "artwork", 129, Duration::ZERO),
            Some((None, Duration::from_secs(1))),
        );
        assert!(read::<Option<u32>>(&root, "artwork", 130, Duration::ZERO).is_none());
        assert_eq!(
            read::<Option<u32>>(&root, "artwork", 130, Duration::from_secs(1)),
            Some((None, Duration::ZERO)),
        );
        assert!(read::<Option<u32>>(&root, "artwork", 131, Duration::from_secs(1)).is_none());
        assert!(read::<Option<u32>>(&root, "artwork", 99, Duration::ZERO).is_none());
        assert!(read::<Option<u32>>(&root, "different", 101, Duration::ZERO).is_none());
        fs::write(path_for(&root, "artwork"), b"truncated").unwrap();
        assert!(read::<Option<u32>>(&root, "artwork", 101, Duration::ZERO).is_none());
        fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn enforces_file_limit_eviction_and_measures_warm_read_latency() {
        let root = std::env::temp_dir().join(format!("still-cache-evict-{}", std::process::id()));
        let _ = fs::remove_dir_all(&root);
        for index in 0..(FILE_LIMIT + 10) {
            write(&root, &format!("key-{index}"), index as u64, 100, 500).unwrap();
        }
        let json_count = fs::read_dir(&root)
            .unwrap()
            .filter_map(Result::ok)
            .filter(|entry| entry.path().extension().and_then(|e| e.to_str()) == Some("json"))
            .count();
        assert_eq!(json_count, FILE_LIMIT);

        let start = Instant::now();
        let hit = read::<u64>(
            &root,
            &format!("key-{}", FILE_LIMIT + 9),
            150,
            Duration::ZERO,
        );
        let elapsed = start.elapsed();
        assert!(hit.is_some());
        assert!(
            elapsed < Duration::from_millis(250),
            "warm disk read unexpectedly slow: {elapsed:?}"
        );
        fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn configure_and_clear_catalog_cache_cleanly_resets_disk_cache() {
        let _guard = TEST_CACHE_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let dir = std::env::temp_dir().join(format!("still-cache-reset-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        configure_catalog_cache(dir.to_string_lossy().into_owned());
        let rt = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap();
        rt.block_on(async {
            put("reset-key", 123u32, Duration::from_secs(60)).await;
            assert_eq!(get::<u32>("reset-key").await.map(|v| v.0), Some(123u32));
            assert!(clear_catalog_cache());
            assert!(get::<u32>("reset-key").await.is_none());
            // Clearing again when already removed succeeds idempotently.
            assert!(clear_catalog_cache());
        });
        *DIRECTORY_ROOT.write().unwrap_or_else(|e| e.into_inner()) = None;
        let _ = fs::remove_dir_all(&dir);
    }
}
