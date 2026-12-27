use crate::extensions::security::sha256_hex;
use crate::extensions::types::{AnimeMatch, AudioVariant, ExtensionEpisode, PlaybackSource};
use serde::{Deserialize, Serialize, de::DeserializeOwned};
use std::collections::{HashMap, VecDeque};
use std::fs::{self, File, OpenOptions};
use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::sync::{Mutex, RwLock};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

const MAX_MEMORY_ENTRIES: usize = 256;
const MAX_DISK_ENTRY_BYTES: usize = 256 * 1024;
const MAX_DISK_FILES: usize = 128;

pub const MAPPING_TTL: Duration = Duration::from_secs(6 * 60 * 60);
pub const EPISODE_TTL: Duration = Duration::from_secs(15 * 60);
pub const WINNER_TTL: Duration = Duration::from_secs(24 * 60 * 60);
pub const MAX_STREAM_MEMORY_TTL: Duration = Duration::from_secs(10 * 60);

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum CacheNamespace {
    Manifests,
    Mappings,
    Episodes,
    Winner,
    Streams,
}

impl CacheNamespace {
    fn dir_name(self) -> &'static str {
        match self {
            Self::Manifests => "manifests",
            Self::Mappings => "mappings",
            Self::Episodes => "episodes",
            Self::Winner => "winner",
            Self::Streams => "streams",
        }
    }

    fn allow_disk(self) -> bool {
        // Never persist short-lived signed/expiring playback URLs to disk.
        self != Self::Streams
    }
}

#[derive(Clone, Debug, PartialEq, Eq, Hash)]
pub struct ExtensionCacheKey {
    pub extension_id: String,
    pub extension_version: String,
    pub anilist_id: u32,
    pub season: u32,
    pub episode: u32,
    pub audio: AudioVariant,
    pub settings_hash: String,
}

impl ExtensionCacheKey {
    pub fn mapping(
        extension_id: &str,
        extension_version: &str,
        anilist_id: u32,
        season: Option<u32>,
        settings_json: &str,
    ) -> String {
        format!(
            "map:{extension_id}@{extension_version}:al={anilist_id}:s={}:cfg={}",
            season.unwrap_or(0),
            &sha256_hex(settings_json.as_bytes())[..12]
        )
    }

    pub fn episodes(
        extension_id: &str,
        extension_version: &str,
        provider_anime_id: &str,
        settings_json: &str,
    ) -> String {
        format!(
            "ep:{extension_id}@{extension_version}:id={provider_anime_id}:cfg={}",
            &sha256_hex(settings_json.as_bytes())[..12]
        )
    }

    pub fn stream(
        extension_id: &str,
        extension_version: &str,
        anilist_id: u32,
        episode_number: u32,
        audio: AudioVariant,
        settings_json: &str,
    ) -> String {
        format!(
            "str:{extension_id}@{extension_version}:al={anilist_id}:ep={episode_number}:a={}:cfg={}",
            audio.as_str(),
            &sha256_hex(settings_json.as_bytes())[..12]
        )
    }

    pub fn winner(anilist_id: u32, audio: AudioVariant) -> String {
        format!("win:al={anilist_id}:a={}", audio.as_str())
    }
}

#[derive(Clone)]
struct MemEntry {
    extension_id: String,
    value_json: String,
    expires_at: Instant,
}

#[derive(Serialize, Deserialize)]
struct DiskEntry {
    key: String,
    extension_id: String,
    extension_version: String,
    created_secs: u64,
    expires_secs: u64,
    value_json: String,
}

type MemoryCacheState = (
    HashMap<(CacheNamespace, String), MemEntry>,
    VecDeque<(CacheNamespace, String)>,
);

pub struct ExtensionCache {
    root: RwLock<Option<PathBuf>>,
    memory: Mutex<MemoryCacheState>,
}

impl Default for ExtensionCache {
    fn default() -> Self {
        Self::new(None)
    }
}

impl ExtensionCache {
    pub fn new(root: Option<PathBuf>) -> Self {
        Self {
            root: RwLock::new(root),
            memory: Mutex::new((HashMap::new(), VecDeque::new())),
        }
    }

    pub fn configure_root(&self, root: PathBuf) {
        *self.root.write().unwrap_or_else(|e| e.into_inner()) = Some(root);
    }

    pub fn get<T: DeserializeOwned>(&self, ns: CacheNamespace, key: &str) -> Option<T> {
        let map_key = (ns, key.to_owned());
        let now = Instant::now();
        {
            let mut guard = self.memory.lock().unwrap_or_else(|e| e.into_inner());
            if let Some(entry) = guard.0.get(&map_key) {
                if entry.expires_at > now {
                    return serde_json::from_str(&entry.value_json).ok();
                }
                guard.0.remove(&map_key);
            }
        }

        if !ns.allow_disk() {
            return None;
        }
        let root = self
            .root
            .read()
            .unwrap_or_else(|e| e.into_inner())
            .clone()?;
        let path = disk_path(&root, ns, key);
        let entry = read_disk_entry(&path, key, unix_secs())?;
        let remaining = entry.expires_secs.saturating_sub(unix_secs());
        if remaining == 0 {
            return None;
        }
        let value: T = serde_json::from_str(&entry.value_json).ok()?;
        self.insert_memory(
            ns,
            key.to_owned(),
            entry.extension_id,
            entry.extension_version,
            entry.value_json,
            Duration::from_secs(remaining),
        );
        Some(value)
    }

    pub fn put<T: Serialize>(
        &self,
        ns: CacheNamespace,
        key: &str,
        extension_id: &str,
        extension_version: &str,
        value: &T,
        ttl: Duration,
    ) {
        if ttl.is_zero() {
            return;
        }
        let Ok(value_json) = serde_json::to_string(value) else {
            return;
        };
        if value_json.len() > MAX_DISK_ENTRY_BYTES {
            return;
        }
        self.insert_memory(
            ns,
            key.to_owned(),
            extension_id.to_owned(),
            extension_version.to_owned(),
            value_json.clone(),
            ttl,
        );
        if !ns.allow_disk() {
            return;
        }
        let Some(root) = self.root.read().unwrap_or_else(|e| e.into_inner()).clone() else {
            return;
        };
        let now = unix_secs();
        let Some(expires) = now.checked_add(ttl.as_secs().max(1)) else {
            return;
        };
        let entry = DiskEntry {
            key: key.to_owned(),
            extension_id: extension_id.to_owned(),
            extension_version: extension_version.to_owned(),
            created_secs: now,
            expires_secs: expires,
            value_json,
        };
        let _ = write_disk_entry(&root, ns, key, &entry);
    }

    pub fn put_streams(
        &self,
        key: &str,
        extension_id: &str,
        extension_version: &str,
        sources: &[PlaybackSource],
    ) {
        if sources.is_empty() {
            return;
        }
        let now_ms = unix_ms();
        let mut ttl = MAX_STREAM_MEMORY_TTL;
        for src in sources {
            if let Some(exp) = src.expires_at_ms {
                if exp <= now_ms {
                    return; // Already expired; never cache.
                }
                let rem = Duration::from_millis(exp - now_ms);
                ttl = ttl.min(rem);
            }
        }
        // Leave a 15s safety buffer before expiry when possible.
        if ttl > Duration::from_secs(30) {
            ttl -= Duration::from_secs(15);
        }
        self.put(
            CacheNamespace::Streams,
            key,
            extension_id,
            extension_version,
            &sources.to_vec(),
            ttl,
        );
    }

    pub fn get_mapping(&self, key: &str) -> Option<AnimeMatch> {
        self.get(CacheNamespace::Mappings, key)
    }

    pub fn get_episodes(&self, key: &str) -> Option<Vec<ExtensionEpisode>> {
        self.get(CacheNamespace::Episodes, key)
    }

    pub fn get_streams(&self, key: &str) -> Option<Vec<PlaybackSource>> {
        let now_ms = unix_ms();
        let sources: Vec<PlaybackSource> = self.get(CacheNamespace::Streams, key)?;
        if sources
            .iter()
            .any(|s| s.expires_at_ms.is_some_and(|exp| exp <= now_ms))
        {
            self.remove(CacheNamespace::Streams, key);
            return None;
        }
        Some(sources)
    }

    pub fn remove(&self, ns: CacheNamespace, key: &str) {
        let mut guard = self.memory.lock().unwrap_or_else(|e| e.into_inner());
        guard.0.remove(&(ns, key.to_owned()));
        drop(guard);
        if ns.allow_disk()
            && let Some(root) = self.root.read().unwrap_or_else(|e| e.into_inner()).clone()
        {
            let _ = fs::remove_file(disk_path(&root, ns, key));
        }
    }

    pub fn invalidate_extension(&self, extension_id: &str) {
        {
            let mut guard = self.memory.lock().unwrap_or_else(|e| e.into_inner());
            guard.0.retain(|_, v| v.extension_id != extension_id);
            let live: std::collections::HashSet<_> = guard.0.keys().cloned().collect();
            guard.1.retain(|k| live.contains(k));
        }
        let Some(root) = self.root.read().unwrap_or_else(|e| e.into_inner()).clone() else {
            return;
        };
        for ns in [
            CacheNamespace::Manifests,
            CacheNamespace::Mappings,
            CacheNamespace::Episodes,
            CacheNamespace::Winner,
        ] {
            let dir = root.join(ns.dir_name());
            if let Ok(entries) = fs::read_dir(dir) {
                for entry in entries.flatten() {
                    let path = entry.path();
                    if let Ok(text) = fs::read_to_string(&path)
                        && let Ok(parsed) = serde_json::from_str::<DiskEntry>(&text)
                        && parsed.extension_id == extension_id
                    {
                        let _ = fs::remove_file(path);
                    }
                }
            }
        }
    }

    pub fn trim_memory(&self) {
        let mut guard = self.memory.lock().unwrap_or_else(|e| e.into_inner());
        let now = Instant::now();
        guard.0.retain(|_, v| v.expires_at > now);
        guard.0.clear();
        guard.1.clear();
    }

    pub fn clear_all(&self) {
        self.trim_memory();
        if let Some(root) = self.root.read().unwrap_or_else(|e| e.into_inner()).clone() {
            let _ = fs::remove_dir_all(root);
        }
    }

    fn insert_memory(
        &self,
        ns: CacheNamespace,
        key: String,
        extension_id: String,
        _extension_version: String,
        value_json: String,
        ttl: Duration,
    ) {
        let expires_at = Instant::now() + ttl;
        let map_key = (ns, key);
        let mut guard = self.memory.lock().unwrap_or_else(|e| e.into_inner());
        if !guard.0.contains_key(&map_key) {
            guard.1.push_back(map_key.clone());
        }
        guard.0.insert(
            map_key,
            MemEntry {
                extension_id,
                value_json,
                expires_at,
            },
        );
        while guard.0.len() > MAX_MEMORY_ENTRIES {
            if let Some(old) = guard.1.pop_front() {
                guard.0.remove(&old);
            } else {
                break;
            }
        }
    }
}

fn disk_path(root: &Path, ns: CacheNamespace, key: &str) -> PathBuf {
    root.join(ns.dir_name())
        .join(format!("{}.json", &sha256_hex(key.as_bytes())[..24]))
}

fn read_disk_entry(path: &Path, expected_key: &str, now_secs: u64) -> Option<DiskEntry> {
    let mut buf = Vec::new();
    File::open(path)
        .ok()?
        .take(MAX_DISK_ENTRY_BYTES as u64 + 1)
        .read_to_end(&mut buf)
        .ok()?;
    if buf.len() > MAX_DISK_ENTRY_BYTES {
        return None;
    }
    let entry: DiskEntry = serde_json::from_slice(&buf).ok()?;
    if entry.key != expected_key || now_secs < entry.created_secs || now_secs >= entry.expires_secs
    {
        return None;
    }
    Some(entry)
}

fn write_disk_entry(
    root: &Path,
    ns: CacheNamespace,
    key: &str,
    entry: &DiskEntry,
) -> std::io::Result<()> {
    let dir = root.join(ns.dir_name());
    fs::create_dir_all(&dir)?;
    let bytes = serde_json::to_vec(entry)?;
    if bytes.len() > MAX_DISK_ENTRY_BYTES {
        return Ok(());
    }
    let target = disk_path(root, ns, key);
    let tmp = dir.join(format!("{}.partial", &sha256_hex(key.as_bytes())[..16]));
    {
        let mut file = OpenOptions::new()
            .create(true)
            .truncate(true)
            .write(true)
            .open(&tmp)?;
        file.write_all(&bytes)?;
        file.sync_all()?;
    }
    if let Err(err) = fs::rename(&tmp, &target) {
        let _ = fs::remove_file(&tmp);
        return Err(err);
    }
    let mut files: Vec<_> = fs::read_dir(&dir)?
        .filter_map(Result::ok)
        .map(|e| e.path())
        .filter(|p| p.extension().and_then(|e| e.to_str()) == Some("json"))
        .collect();
    if files.len() > MAX_DISK_FILES {
        files.sort_by_key(|p| fs::metadata(p).and_then(|m| m.modified()).ok());
        let remove_count = files.len() - MAX_DISK_FILES;
        for path in files.into_iter().take(remove_count) {
            let _ = fs::remove_file(path);
        }
    }
    Ok(())
}

pub fn unix_secs() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_or(0, |d| d.as_secs())
}

pub fn unix_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_or(0, |d| d.as_millis() as u64)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::extensions::types::StreamTransport;

    #[test]
    fn invalidates_only_updated_extension_and_never_persists_streams_to_disk() {
        let root = std::env::temp_dir().join(format!("still-ext-cache-{}", std::process::id()));
        let _ = fs::remove_dir_all(&root);
        let cache = ExtensionCache::new(Some(root.clone()));

        let k1 = ExtensionCacheKey::mapping("ext.a", "1.0.0", 21, Some(1), "{}");
        let k2 = ExtensionCacheKey::mapping("ext.b", "1.0.0", 21, Some(1), "{}");
        let m1 = AnimeMatch {
            provider_id: "ext.a".to_owned(),
            provider_anime_id: "a-21".to_owned(),
            anilist_id: Some(21),
            title: "One".to_owned(),
            season: Some(1),
            format: Some("TV".to_owned()),
            release_year: Some(2020),
        };
        let m2 = AnimeMatch {
            provider_id: "ext.b".to_owned(),
            provider_anime_id: "b-21".to_owned(),
            ..m1.clone()
        };
        cache.put(
            CacheNamespace::Mappings,
            &k1,
            "ext.a",
            "1.0.0",
            &m1,
            Duration::from_secs(60),
        );
        cache.put(
            CacheNamespace::Mappings,
            &k2,
            "ext.b",
            "1.0.0",
            &m2,
            Duration::from_secs(60),
        );

        let sk = ExtensionCacheKey::stream("ext.a", "1.0.0", 21, 1, AudioVariant::Sub, "{}");
        let src = PlaybackSource {
            provider_id: "ext.a".to_owned(),
            provider_name: "A".to_owned(),
            url: "https://cdn.example.com/signed.m3u8?token=abc".to_owned(),
            transport: StreamTransport::Hls,
            audio: AudioVariant::Sub,
            server_id: None,
            server_name: None,
            quality: Some("1080p".to_owned()),
            headers: vec![],
            subtitles: vec![],
            expires_at_ms: Some(unix_ms() + 60_000),
            refresh_token: None,
            can_refresh: false,
        };
        cache.put_streams(&sk, "ext.a", "1.0.0", &[src]);
        assert!(!root.join("streams").exists());
        assert!(cache.get_streams(&sk).is_some());

        cache.invalidate_extension("ext.a");
        assert!(cache.get_mapping(&k1).is_none());
        assert!(cache.get_streams(&sk).is_none());
        assert!(cache.get_mapping(&k2).is_some());

        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn rejects_expired_stream_entries() {
        let cache = ExtensionCache::new(None);
        let sk = ExtensionCacheKey::stream("ext.a", "1.0.0", 1, 1, AudioVariant::Sub, "{}");
        let expired = PlaybackSource {
            provider_id: "ext.a".to_owned(),
            provider_name: "A".to_owned(),
            url: "https://cdn.example.com/old.m3u8".to_owned(),
            transport: StreamTransport::Hls,
            audio: AudioVariant::Sub,
            server_id: None,
            server_name: None,
            quality: None,
            headers: vec![],
            subtitles: vec![],
            expires_at_ms: Some(unix_ms().saturating_sub(1_000)),
            refresh_token: None,
            can_refresh: false,
        };
        cache.put_streams(&sk, "ext.a", "1.0.0", &[expired]);
        assert!(cache.get_streams(&sk).is_none());
    }
}
