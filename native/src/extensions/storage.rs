use crate::extensions::security::{sha256_hex, validate_extension_id};
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use std::fs::{self, File, OpenOptions};
use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, RwLock};

pub const MAX_STORAGE_BYTES: usize = 256 * 1024;
pub const MAX_STORED_EXTENSIONS: usize = 64;
const STORAGE_SUBDIR: &str = "ext-kv-v1";
const STORAGE_MAGIC: &[u8; 8] = b"STILKV01";
const STORAGE_SCHEMA_VERSION: u32 = 1;
const HEADER_LEN: usize = 8 + 4 + 32; // magic + schema u32 LE + raw SHA-256
// JSON escaping can expand raw string bytes (e.g. quotes, backslashes, control chars);
// keep a generous but strictly bounded envelope cap on disk.
const MAX_ENVELOPE_BYTES: usize = HEADER_LEN + (MAX_STORAGE_BYTES * 3) + 64 * 1024;

#[derive(Default)]
struct ExtBucket {
    loaded: bool,
    entries: HashMap<String, String>,
    bytes_used: usize,
}

impl ExtBucket {
    fn from_map(entries: HashMap<String, String>) -> Self {
        let bytes_used = entries.iter().map(|(k, v)| k.len() + v.len()).sum();
        Self {
            loaded: true,
            entries,
            bytes_used,
        }
    }
}

/// Durable, per-extension isolated key-value store backing `globalThis.__still.storage`.
///
/// Uses atomic temp-file + `sync_all` + `rename` with a `STILKV01` header, schema version,
/// and SHA-256 integrity verification per extension namespace (`ext-kv-v1/<hash>.kv`).
/// Runs synchronously on the owning QuickJS worker thread (never on Tokio worker threads),
/// with per-extension bucket locks so independent extensions never contend with each other.
///
/// SQLite evaluation: `rusqlite`/`libsqlite3-sys` is intentionally not added here because
/// neither `rusqlite` nor NDK API 28 `libsqlite3.so` is in the pinned build stack, and
/// bundling SQLite amalgamation would add ~1.2-1.5 MiB to the stripped ARM64 `.so` solely
/// to persist a 256 KiB per-extension KV map.
pub struct ExtensionStorage {
    root: RwLock<Option<PathBuf>>,
    buckets: Mutex<HashMap<String, Arc<Mutex<ExtBucket>>>>,
    #[cfg(test)]
    fail_writes: std::sync::atomic::AtomicBool,
}

impl Default for ExtensionStorage {
    fn default() -> Self {
        Self::new(None)
    }
}

impl ExtensionStorage {
    pub fn new(storage_root: Option<PathBuf>) -> Self {
        let root = storage_root.map(|dir| dir.join(STORAGE_SUBDIR));
        Self {
            root: RwLock::new(root),
            buckets: Mutex::new(HashMap::new()),
            #[cfg(test)]
            fail_writes: std::sync::atomic::AtomicBool::new(false),
        }
    }

    pub fn configure_root(&self, storage_root: &Path) {
        let dir = storage_root.join(STORAGE_SUBDIR);
        *self.root.write().unwrap_or_else(|e| e.into_inner()) = Some(dir);
        self.buckets
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clear();
    }

    #[cfg(test)]
    pub fn set_fail_writes_for_test(&self, fail: bool) {
        self.fail_writes
            .store(fail, std::sync::atomic::Ordering::Release);
    }

    fn root_dir(&self) -> Option<PathBuf> {
        self.root.read().unwrap_or_else(|e| e.into_inner()).clone()
    }

    fn bucket_for(&self, ext_id: &str) -> Option<Arc<Mutex<ExtBucket>>> {
        if validate_extension_id(ext_id).is_err() {
            return None;
        }
        let mut guard = self.buckets.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(bucket) = guard.get(ext_id) {
            return Some(Arc::clone(bucket));
        }
        if guard.len() >= MAX_STORED_EXTENSIONS {
            // Reclaim uncontested empty buckets first before refusing new namespaces.
            guard.retain(|_, b| {
                if Arc::strong_count(b) > 1 {
                    return true;
                }
                b.try_lock().is_ok_and(|inner| !inner.entries.is_empty())
            });
            if guard.len() >= MAX_STORED_EXTENSIONS {
                return None;
            }
        }
        let bucket = Arc::new(Mutex::new(ExtBucket::default()));
        guard.insert(ext_id.to_owned(), Arc::clone(&bucket));
        Some(bucket)
    }

    fn ensure_loaded(&self, ext_id: &str, bucket: &mut ExtBucket) {
        if bucket.loaded {
            return;
        }
        if let Some(root) = self.root_dir() {
            let path = storage_file_path(&root, ext_id);
            if let Some(loaded) = read_storage_file(&path) {
                *bucket = ExtBucket::from_map(loaded);
                return;
            }
        }
        bucket.loaded = true;
    }

    fn persist_bucket(&self, ext_id: &str, entries: &HashMap<String, String>) -> bool {
        #[cfg(test)]
        if self.fail_writes.load(std::sync::atomic::Ordering::Acquire) {
            return false;
        }
        let Some(root) = self.root_dir() else {
            // Memory-only mode (e.g., unit tests before configure_dirs).
            return true;
        };
        let path = storage_file_path(&root, ext_id);
        if entries.is_empty() {
            let _ = fs::remove_file(&path);
            return true;
        }
        write_storage_file(&root, &path, entries).is_ok()
    }

    pub fn get(&self, ext_id: &str, key: &str) -> String {
        let Some(bucket_arc) = self.bucket_for(ext_id) else {
            return String::new();
        };
        let mut bucket = bucket_arc.lock().unwrap_or_else(|e| e.into_inner());
        self.ensure_loaded(ext_id, &mut bucket);
        bucket.entries.get(key).cloned().unwrap_or_default()
    }

    pub fn set(&self, ext_id: &str, key: &str, value: &str) -> bool {
        if key.is_empty() || key.len() > MAX_STORAGE_BYTES {
            return false;
        }
        let Some(bucket_arc) = self.bucket_for(ext_id) else {
            return false;
        };
        let mut bucket = bucket_arc.lock().unwrap_or_else(|e| e.into_inner());
        self.ensure_loaded(ext_id, &mut bucket);
        let prev_entry_bytes = bucket.entries.get(key).map_or(0, |v| key.len() + v.len());
        let next_entry_bytes = key.len().saturating_add(value.len());
        let next_total = bucket
            .bytes_used
            .saturating_sub(prev_entry_bytes)
            .saturating_add(next_entry_bytes);
        if next_total > MAX_STORAGE_BYTES {
            return false;
        }

        // Enforce bounded disk namespace count before creating a new persisted file.
        let is_new_file = bucket.entries.is_empty();
        if is_new_file
            && let Some(root) = self.root_dir()
            && count_storage_files(&root) >= MAX_STORED_EXTENSIONS
        {
            return false;
        }

        let prev_value = bucket.entries.insert(key.to_owned(), value.to_owned());
        let prev_total = bucket.bytes_used;
        bucket.bytes_used = next_total;

        if !self.persist_bucket(ext_id, &bucket.entries) {
            // Roll back in-memory state so memory and disk stay consistent after write failure.
            match prev_value {
                Some(old) => {
                    bucket.entries.insert(key.to_owned(), old);
                }
                None => {
                    bucket.entries.remove(key);
                }
            }
            bucket.bytes_used = prev_total;
            return false;
        }
        true
    }

    pub fn remove(&self, ext_id: &str, key: &str) {
        let Some(bucket_arc) = self.bucket_for(ext_id) else {
            return;
        };
        let mut bucket = bucket_arc.lock().unwrap_or_else(|e| e.into_inner());
        self.ensure_loaded(ext_id, &mut bucket);
        if let Some(removed) = bucket.entries.remove(key) {
            let prev_total = bucket.bytes_used;
            bucket.bytes_used = bucket
                .bytes_used
                .saturating_sub(key.len() + removed.len());
            if !self.persist_bucket(ext_id, &bucket.entries) {
                bucket.entries.insert(key.to_owned(), removed);
                bucket.bytes_used = prev_total;
            }
        }
    }

    pub fn clear_extension(&self, ext_id: &str) {
        if let Some(removed) = self
            .buckets
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .remove(ext_id)
        {
            // Lock briefly to serialize against any in-flight set/remove for this extension.
            let mut bucket = removed.lock().unwrap_or_else(|e| e.into_inner());
            bucket.entries.clear();
            bucket.bytes_used = 0;
            bucket.loaded = true;
        }
        if let Some(root) = self.root_dir()
            && validate_extension_id(ext_id).is_ok()
        {
            let path = storage_file_path(&root, ext_id);
            let _ = fs::remove_file(&path);
            let _ = fs::remove_file(path.with_extension("kv.tmp"));
        }
    }

    pub fn bytes_used(&self, ext_id: &str) -> usize {
        let Some(bucket_arc) = self.bucket_for(ext_id) else {
            return 0;
        };
        let mut bucket = bucket_arc.lock().unwrap_or_else(|e| e.into_inner());
        self.ensure_loaded(ext_id, &mut bucket);
        bucket.bytes_used
    }

    pub fn storage_path_for_test(&self, ext_id: &str) -> Option<PathBuf> {
        self.root_dir()
            .map(|root| storage_file_path(&root, ext_id))
    }
}

fn storage_file_path(root: &Path, ext_id: &str) -> PathBuf {
    let hash = sha256_hex(ext_id.as_bytes());
    root.join(format!("{}.kv", &hash[..24]))
}

fn count_storage_files(root: &Path) -> usize {
    let Ok(entries) = fs::read_dir(root) else {
        return 0;
    };
    entries
        .flatten()
        .filter(|e| e.path().extension().and_then(|ext| ext.to_str()) == Some("kv"))
        .count()
}

fn read_storage_file(path: &Path) -> Option<HashMap<String, String>> {
    if !path.exists() {
        return None;
    }
    let mut buf = Vec::new();
    let read_res = File::open(path)
        .and_then(|f| f.take(MAX_ENVELOPE_BYTES as u64 + 1).read_to_end(&mut buf));
    if read_res.is_err() || buf.len() <= HEADER_LEN || buf.len() > MAX_ENVELOPE_BYTES {
        let _ = fs::remove_file(path);
        return None;
    }
    if &buf[..8] != STORAGE_MAGIC {
        let _ = fs::remove_file(path);
        return None;
    }
    let schema = u32::from_le_bytes(buf[8..12].try_into().ok()?);
    if schema != STORAGE_SCHEMA_VERSION {
        let _ = fs::remove_file(path);
        return None;
    }
    let expected_digest = &buf[12..44];
    let payload = &buf[HEADER_LEN..];
    let mut hasher = Sha256::new();
    hasher.update(payload);
    let actual_digest = hasher.finalize();
    if actual_digest.as_slice() != expected_digest {
        let _ = fs::remove_file(path);
        return None;
    }
    let Ok(map) = serde_json::from_slice::<HashMap<String, String>>(payload) else {
        let _ = fs::remove_file(path);
        return None;
    };
    let total_bytes: usize = map.iter().map(|(k, v)| k.len() + v.len()).sum();
    if total_bytes > MAX_STORAGE_BYTES {
        let _ = fs::remove_file(path);
        return None;
    }
    Some(map)
}

fn write_storage_file(
    root: &Path,
    target: &Path,
    entries: &HashMap<String, String>,
) -> std::io::Result<()> {
    fs::create_dir_all(root)?;
    let payload = serde_json::to_vec(entries)?;
    let mut hasher = Sha256::new();
    hasher.update(&payload);
    let digest = hasher.finalize();
    let total_len = HEADER_LEN + payload.len();
    if total_len > MAX_ENVELOPE_BYTES {
        return Err(std::io::Error::new(
            std::io::ErrorKind::InvalidData,
            "Extension storage envelope exceeded bound",
        ));
    }
    let mut buf = Vec::with_capacity(total_len);
    buf.extend_from_slice(STORAGE_MAGIC);
    buf.extend_from_slice(&STORAGE_SCHEMA_VERSION.to_le_bytes());
    buf.extend_from_slice(&digest);
    buf.extend_from_slice(&payload);

    let tmp = target.with_extension("kv.tmp");
    {
        let mut file = OpenOptions::new()
            .create(true)
            .truncate(true)
            .write(true)
            .open(&tmp)?;
        file.write_all(&buf)?;
        file.sync_all()?;
    }
    if let Err(err) = fs::rename(&tmp, target) {
        let _ = fs::remove_file(&tmp);
        return Err(err);
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::{AtomicUsize, Ordering};

    static TEST_COUNTER: AtomicUsize = AtomicUsize::new(0);

    fn temp_root(label: &str) -> PathBuf {
        let id = TEST_COUNTER.fetch_add(1, Ordering::Relaxed);
        let dir = std::env::temp_dir().join(format!("still-ext-kv-{label}-{}-{id}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        dir
    }

    #[test]
    fn persists_across_restart_and_isolates_namespaces() {
        let root = temp_root("persist");
        {
            let store = ExtensionStorage::new(Some(root.clone()));
            assert!(store.set("ext.alpha", "token", "alpha-secret"));
            assert!(store.set("ext.beta", "token", "beta-secret"));
            assert_eq!(store.get("ext.alpha", "token"), "alpha-secret");
            assert_eq!(store.get("ext.beta", "token"), "beta-secret");
            assert_eq!(store.get("ext.alpha", "missing"), "");
        }
        // Fresh instance simulates process death & restart.
        let reloaded = ExtensionStorage::new(Some(root.clone()));
        assert_eq!(reloaded.get("ext.alpha", "token"), "alpha-secret");
        assert_eq!(reloaded.get("ext.beta", "token"), "beta-secret");
        // Uninstall clears only the removed extension.
        reloaded.clear_extension("ext.alpha");
        let after_uninstall = ExtensionStorage::new(Some(root.clone()));
        assert_eq!(after_uninstall.get("ext.alpha", "token"), "");
        assert_eq!(after_uninstall.get("ext.beta", "token"), "beta-secret");
        // Reject invalid extension IDs (path traversal).
        assert!(!after_uninstall.set("../escape", "k", "v"));
        assert_eq!(after_uninstall.get("../escape", "k"), "");
        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn enforces_256kib_quota_and_rolls_back_failed_writes() {
        let root = temp_root("quota");
        let store = ExtensionStorage::new(Some(root.clone()));
        let big = "x".repeat(MAX_STORAGE_BYTES - 4);
        assert!(store.set("ext.quota", "bulk", &big));
        assert!(!store.set("ext.quota", "overflow", "1"));
        assert_eq!(store.get("ext.quota", "overflow"), "");
        // Replacing existing key within quota succeeds.
        assert!(store.set("ext.quota", "bulk", "small"));
        assert_eq!(store.get("ext.quota", "bulk"), "small");

        // Simulated atomic write failure must roll back memory to match disk.
        store.set_fail_writes_for_test(true);
        assert!(!store.set("ext.quota", "bulk", "should-not-stick"));
        assert_eq!(store.get("ext.quota", "bulk"), "small");
        assert!(!store.set("ext.quota", "new", "nope"));
        assert_eq!(store.get("ext.quota", "new"), "");
        store.remove("ext.quota", "bulk");
        assert_eq!(store.get("ext.quota", "bulk"), "small");
        store.set_fail_writes_for_test(false);

        let reloaded = ExtensionStorage::new(Some(root.clone()));
        assert_eq!(reloaded.get("ext.quota", "bulk"), "small");
        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn recovers_safely_from_corrupt_storage_file() {
        let root = temp_root("corrupt");
        let store = ExtensionStorage::new(Some(root.clone()));
        assert!(store.set("ext.corrupt", "k", "v"));
        let path = store.storage_path_for_test("ext.corrupt").unwrap();
        assert!(path.exists());

        // Flip a byte in the payload so SHA-256 verification fails.
        let mut raw = fs::read(&path).unwrap();
        let last = raw.len() - 1;
        raw[last] ^= 0xFF;
        fs::write(&path, raw).unwrap();

        let reloaded = ExtensionStorage::new(Some(root.clone()));
        assert_eq!(reloaded.get("ext.corrupt", "k"), "");
        assert!(!path.exists());
        // Fresh writes succeed cleanly after corruption recovery.
        assert!(reloaded.set("ext.corrupt", "k", "recovered"));
        assert_eq!(
            ExtensionStorage::new(Some(root.clone())).get("ext.corrupt", "k"),
            "recovered"
        );
        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn concurrent_access_across_extensions_is_race_free() {
        let root = temp_root("concurrent");
        let store = Arc::new(ExtensionStorage::new(Some(root.clone())));
        let mut handles = Vec::new();
        for t in 0..8 {
            let s = Arc::clone(&store);
            let ext = if t % 2 == 0 { "ext.one" } else { "ext.two" };
            handles.push(std::thread::spawn(move || {
                for i in 0..20 {
                    assert!(s.set(ext, &format!("k-{t}-{i}"), &format!("v-{t}-{i}")));
                }
            }));
        }
        for h in handles {
            h.join().unwrap();
        }
        let reloaded = ExtensionStorage::new(Some(root.clone()));
        for t in 0..8 {
            let ext = if t % 2 == 0 { "ext.one" } else { "ext.two" };
            for i in 0..20 {
                assert_eq!(reloaded.get(ext, &format!("k-{t}-{i}")), format!("v-{t}-{i}"));
            }
        }
        let _ = fs::remove_dir_all(&root);
    }
}
