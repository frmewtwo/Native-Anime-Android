use crate::extensions::discovery::{EnabledExtension, anime_match_is_compatible};
use crate::extensions::security::sha256_hex;
use crate::extensions::types::{AnimeMatch, AudioVariant, ExtensionEpisode, PlaybackSource};
use crate::extensions::types::{AnimeQuery, EpisodeLookupHint};
use serde::{Deserialize, Serialize, de::DeserializeOwned};
use std::collections::{HashMap, VecDeque};
use std::fs::{self, File, OpenOptions};
use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Mutex, RwLock};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

const MAX_MEMORY_ENTRIES: usize = 256;
const MAX_DISK_ENTRY_BYTES: usize = 256 * 1024;
const MAX_DISK_FILES: usize = 128;
pub const CACHE_SCHEMA_VERSION: u32 = 2;

pub const MAPPING_TTL: Duration = Duration::from_secs(6 * 60 * 60);
pub const MAPPING_STALE_GRACE: Duration = Duration::from_secs(7 * 24 * 60 * 60);
pub const EPISODE_TTL: Duration = Duration::from_secs(15 * 60);
pub const EPISODE_STALE_GRACE: Duration = Duration::from_secs(7 * 24 * 60 * 60);
pub const WINNER_TTL: Duration = Duration::from_secs(24 * 60 * 60);
pub const MAX_STREAM_MEMORY_TTL: Duration = Duration::from_secs(10 * 60);

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum CacheFreshness {
    Fresh,
    Stale,
}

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
        Self::mapping_with_content(
            extension_id,
            extension_version,
            "",
            anilist_id,
            season,
            settings_json,
        )
    }

    pub fn mapping_with_content(
        extension_id: &str,
        extension_version: &str,
        content_sha256: &str,
        anilist_id: u32,
        season: Option<u32>,
        settings_json: &str,
    ) -> String {
        let rev = &content_sha256[..content_sha256.len().min(12)];
        format!(
            "v{CACHE_SCHEMA_VERSION}:map:{extension_id}@{extension_version}#{rev}:al={anilist_id}:s={}:cfg={}",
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
        Self::episodes_with_content(
            extension_id,
            extension_version,
            "",
            provider_anime_id,
            settings_json,
        )
    }

    pub fn episodes_with_content(
        extension_id: &str,
        extension_version: &str,
        content_sha256: &str,
        provider_anime_id: &str,
        settings_json: &str,
    ) -> String {
        let rev = &content_sha256[..content_sha256.len().min(12)];
        format!(
            "v{CACHE_SCHEMA_VERSION}:ep:{extension_id}@{extension_version}#{rev}:id={provider_anime_id}:cfg={}",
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
        Self::stream_with_content(
            extension_id,
            extension_version,
            "",
            anilist_id,
            episode_number,
            audio,
            settings_json,
        )
    }

    pub fn stream_with_content(
        extension_id: &str,
        extension_version: &str,
        content_sha256: &str,
        anilist_id: u32,
        episode_number: u32,
        audio: AudioVariant,
        settings_json: &str,
    ) -> String {
        let rev = &content_sha256[..content_sha256.len().min(12)];
        format!(
            "v{CACHE_SCHEMA_VERSION}:str:{extension_id}@{extension_version}#{rev}:al={anilist_id}:ep={episode_number}:a={}:cfg={}",
            audio.as_str(),
            &sha256_hex(settings_json.as_bytes())[..12]
        )
    }

    pub fn winner(anilist_id: u32, audio: AudioVariant) -> String {
        format!("v{CACHE_SCHEMA_VERSION}:win:al={anilist_id}:a={}", audio.as_str())
    }
}

#[derive(Clone)]
struct MemEntry {
    extension_id: String,
    value_json: String,
    expires_at: Instant,
    stale_until: Instant,
}

#[derive(Serialize, Deserialize)]
struct DiskEntry {
    #[serde(default)]
    schema_version: u32,
    key: String,
    extension_id: String,
    extension_version: String,
    created_secs: u64,
    expires_secs: u64,
    #[serde(default)]
    stale_until_secs: u64,
    value_json: String,
}

type MemoryCacheState = (
    HashMap<(CacheNamespace, String), MemEntry>,
    VecDeque<(CacheNamespace, String)>,
);

struct EpisodeReference {
    id: u64,
    provider_id: String,
    provider_version: String,
    provider_sha256: String,
    settings_hash: String,
    query: AnimeQuery,
    matched: AnimeMatch,
    episodes: Vec<ExtensionEpisode>,
    expires: Instant,
}

tokio::task_local! { static WRITE_GENERATION: u64; }

pub struct ExtensionCache {
    root: RwLock<Option<PathBuf>>,
    memory: Mutex<MemoryCacheState>,
    episode_references: Mutex<VecDeque<EpisodeReference>>,
    next_reference: AtomicU64,
    generation: AtomicU64,
    persistence_gate: RwLock<()>,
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
            episode_references: Mutex::new(VecDeque::new()),
            next_reference: AtomicU64::new(1),
            generation: AtomicU64::new(0),
            persistence_gate: RwLock::new(()),
        }
    }

    pub fn configure_root(&self, root: PathBuf) {
        *self.root.write().unwrap_or_else(|e| e.into_inner()) = Some(root);
    }

    pub fn root_dir(&self) -> Option<PathBuf> {
        self.root.read().unwrap_or_else(|e| e.into_inner()).clone()
    }

    pub fn generation(&self) -> u64 {
        self.generation.load(Ordering::Acquire)
    }

    pub async fn track_generation<T>(&self, work: impl std::future::Future<Output = T>) -> T {
        WRITE_GENERATION
            .scope(self.generation.load(Ordering::Acquire), work)
            .await
    }

    fn generation_is_current(&self) -> bool {
        WRITE_GENERATION
            .try_with(|generation| *generation == self.generation.load(Ordering::Acquire))
            .unwrap_or(true)
    }

    pub fn get<T: DeserializeOwned>(&self, ns: CacheNamespace, key: &str) -> Option<T> {
        self.get_with_freshness(ns, key, false).map(|(value, _)| value)
    }

    pub fn get_with_freshness<T: DeserializeOwned>(
        &self,
        ns: CacheNamespace,
        key: &str,
        allow_stale: bool,
    ) -> Option<(T, CacheFreshness)> {
        let _gate = self
            .persistence_gate
            .read()
            .unwrap_or_else(|e| e.into_inner());
        if !self.generation_is_current() {
            return None;
        }
        let map_key = (ns, key.to_owned());
        let now = Instant::now();
        {
            let mut guard = self.memory.lock().unwrap_or_else(|e| e.into_inner());
            if let Some(entry) = guard.0.get(&map_key) {
                if entry.expires_at > now {
                    return serde_json::from_str(&entry.value_json)
                        .ok()
                        .map(|v| (v, CacheFreshness::Fresh));
                }
                if allow_stale && entry.stale_until > now {
                    return serde_json::from_str(&entry.value_json)
                        .ok()
                        .map(|v| (v, CacheFreshness::Stale));
                }
                if entry.stale_until <= now {
                    guard.0.remove(&map_key);
                }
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
        let _span = crate::extensions::latency::span(
            crate::extensions::latency::Metric::PersistentCacheRead,
        );
        let path = disk_path(&root, ns, key);
        let now_secs = unix_secs();
        let entry = read_disk_entry(&path, key, now_secs, allow_stale)?;
        let fresh_remaining = entry.expires_secs.saturating_sub(now_secs);
        let stale_limit = entry.stale_until_secs.max(entry.expires_secs);
        let stale_remaining = stale_limit.saturating_sub(now_secs);
        let freshness = if fresh_remaining > 0 {
            CacheFreshness::Fresh
        } else if allow_stale && stale_remaining > 0 {
            CacheFreshness::Stale
        } else {
            return None;
        };
        let value: T = serde_json::from_str(&entry.value_json).ok()?;
        self.insert_memory(
            ns,
            key.to_owned(),
            entry.extension_id,
            entry.extension_version,
            entry.value_json,
            Duration::from_secs(fresh_remaining),
            Duration::from_secs(stale_remaining),
        );
        Some((value, freshness))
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
        self.put_with_stale(
            ns,
            key,
            extension_id,
            extension_version,
            value,
            ttl,
            Duration::ZERO,
        );
    }

    pub fn put_memory_only<T: Serialize>(
        &self,
        ns: CacheNamespace,
        key: &str,
        extension_id: &str,
        extension_version: &str,
        value: &T,
        ttl: Duration,
    ) {
        let _gate = self
            .persistence_gate
            .read()
            .unwrap_or_else(|e| e.into_inner());
        if ttl.is_zero() || !self.generation_is_current() {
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
            value_json,
            ttl,
            ttl,
        );
    }

    #[allow(clippy::too_many_arguments)]
    pub fn put_with_stale<T: Serialize>(
        &self,
        ns: CacheNamespace,
        key: &str,
        extension_id: &str,
        extension_version: &str,
        value: &T,
        ttl: Duration,
        stale_grace: Duration,
    ) {
        let _gate = self
            .persistence_gate
            .read()
            .unwrap_or_else(|e| e.into_inner());
        if ttl.is_zero() || !self.generation_is_current() {
            return;
        }
        let Ok(value_json) = serde_json::to_string(value) else {
            return;
        };
        if value_json.len() > MAX_DISK_ENTRY_BYTES {
            return;
        }
        let stale_total = ttl.saturating_add(stale_grace);
        self.insert_memory(
            ns,
            key.to_owned(),
            extension_id.to_owned(),
            extension_version.to_owned(),
            value_json.clone(),
            ttl,
            stale_total,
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
        let stale_until_secs = expires.saturating_add(stale_grace.as_secs());
        let entry = DiskEntry {
            schema_version: CACHE_SCHEMA_VERSION,
            key: key.to_owned(),
            extension_id: extension_id.to_owned(),
            extension_version: extension_version.to_owned(),
            created_secs: now,
            expires_secs: expires,
            stale_until_secs,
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
        let now_ms = unix_ms();
        let mut ttl = Duration::ZERO;
        let usable: Vec<&PlaybackSource> = sources
            .iter()
            .filter(|source| {
                let remaining = source
                    .expires_at_ms
                    .map_or(MAX_STREAM_MEMORY_TTL, |expiry| {
                        Duration::from_millis(expiry.saturating_sub(now_ms))
                            .min(MAX_STREAM_MEMORY_TTL)
                    });
                ttl = ttl.max(remaining);
                !remaining.is_zero()
            })
            .collect();
        if usable.is_empty() {
            return;
        }
        self.put(
            CacheNamespace::Streams,
            key,
            extension_id,
            extension_version,
            &usable,
            ttl,
        );
    }

    pub fn remember_episode_reference(
        &self,
        provider: &EnabledExtension,
        query: &AnimeQuery,
        matched: &AnimeMatch,
        episodes: &[ExtensionEpisode],
    ) -> Option<u64> {
        let _gate = self
            .persistence_gate
            .read()
            .unwrap_or_else(|e| e.into_inner());
        if !self.generation_is_current()
            || query.anilist_id.is_none_or(|id| id == 0)
            || episodes.is_empty()
        {
            return None;
        }
        let mut refs = self
            .episode_references
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        refs.retain(|reference| reference.expires > Instant::now());
        if refs.len() >= 24 {
            refs.pop_front();
        }
        let id = self.next_reference.fetch_add(1, Ordering::Relaxed);
        refs.push_back(EpisodeReference {
            id,
            provider_id: provider.manifest.id.clone(),
            provider_version: provider.manifest.version.clone(),
            provider_sha256: provider.manifest.sha256.clone(),
            settings_hash: crate::extensions::security::sha256_hex(
                provider.settings_json.as_bytes(),
            ),
            query: query.clone(),
            matched: matched.clone(),
            episodes: episodes.to_vec(),
            expires: Instant::now() + Duration::from_secs(90),
        });
        Some(id)
    }

    pub fn resolve_episode_reference(
        &self,
        provider: &EnabledExtension,
        query: &AnimeQuery,
        episode_number: u32,
        required_episode_id: Option<&str>,
        hint: &EpisodeLookupHint,
    ) -> Option<(AnimeMatch, ExtensionEpisode)> {
        let _gate = self
            .persistence_gate
            .read()
            .unwrap_or_else(|e| e.into_inner());
        if !self.generation_is_current() {
            return None;
        }
        let refs = self
            .episode_references
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        let entry = refs
            .iter()
            .find(|entry| entry.id == hint.catalog_reference)?;
        if entry.expires <= Instant::now()
            || entry.provider_id != provider.manifest.id
            || entry.provider_version != provider.manifest.version
            || entry.provider_sha256 != provider.manifest.sha256
            || entry.settings_hash
                != crate::extensions::security::sha256_hex(provider.settings_json.as_bytes())
            || entry.query.anilist_id != query.anilist_id
            || entry.query.season != query.season
            || entry.query.format != query.format
            || entry.query.release_year != query.release_year
            || !anime_match_is_compatible(query, &entry.matched)
        {
            return None;
        }
        let single = episode_number == 1
            && entry.episodes.len() == 1
            && query.format.as_deref().is_some_and(|format| {
                ["MOVIE", "OVA", "ONA", "SPECIAL"]
                    .iter()
                    .any(|single| single.eq_ignore_ascii_case(format))
            });
        let mut found = entry.episodes.iter().filter(|ep| {
            (ep.number == episode_number || (single && ep.number == 0))
                && required_episode_id.is_none_or(|id| id == ep.id)
        });
        let episode = found.next()?;
        if episode.id != hint.episode_id || found.next().is_some() {
            return None;
        }
        Some((entry.matched.clone(), episode.clone()))
    }

    pub fn invalidate_episode_references(&self, provider_id: &str, anilist_id: Option<u32>) {
        self.episode_references
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .retain(|entry| {
                entry.provider_id != provider_id
                    || anilist_id.is_some_and(|id| entry.query.anilist_id != Some(id))
            });
    }

    pub fn get_mapping(&self, key: &str) -> Option<AnimeMatch> {
        self.get(CacheNamespace::Mappings, key)
    }

    pub fn get_mapping_with_freshness(
        &self,
        key: &str,
        allow_stale: bool,
    ) -> Option<(AnimeMatch, CacheFreshness)> {
        self.get_with_freshness(CacheNamespace::Mappings, key, allow_stale)
    }

    pub fn get_episodes(&self, key: &str) -> Option<Vec<ExtensionEpisode>> {
        self.get(CacheNamespace::Episodes, key)
    }

    pub fn get_episodes_with_freshness(
        &self,
        key: &str,
        allow_stale: bool,
    ) -> Option<(Vec<ExtensionEpisode>, CacheFreshness)> {
        self.get_with_freshness(CacheNamespace::Episodes, key, allow_stale)
    }

    pub fn get_streams(&self, key: &str) -> Option<Vec<PlaybackSource>> {
        let now_ms = unix_ms();
        let mut sources: Vec<PlaybackSource> = self.get(CacheNamespace::Streams, key)?;
        sources.retain(|source| {
            source
                .expires_at_ms
                .is_none_or(|expiry| expiry > now_ms + 5_000)
        });
        (!sources.is_empty()).then_some(sources)
    }

    pub fn remove(&self, ns: CacheNamespace, key: &str) {
        let _gate = self
            .persistence_gate
            .read()
            .unwrap_or_else(|e| e.into_inner());
        if !self.generation_is_current() {
            return;
        }
        let mut guard = self.memory.lock().unwrap_or_else(|e| e.into_inner());
        guard.0.remove(&(ns, key.to_owned()));
        drop(guard);
        if ns.allow_disk()
            && let Some(root) = self.root.read().unwrap_or_else(|e| e.into_inner()).clone()
        {
            let path = disk_path(&root, ns, key);
            let _ = fs::remove_file(&path);
            if let Some(entries) = ext_dir_index()
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .get_mut(&root.join(ns.dir_name()))
            {
                entries.remove(&path);
            }
        }
    }

    pub fn invalidate_episode_streams(&self, provider: &EnabledExtension, anilist_id: u32) {
        let _gate = self
            .persistence_gate
            .read()
            .unwrap_or_else(|e| e.into_inner());
        if !self.generation_is_current() {
            return;
        }
        let rev = &provider.manifest.sha256[..provider.manifest.sha256.len().min(12)];
        let prefix = format!(
            "v{CACHE_SCHEMA_VERSION}:str:{}@{}#{rev}:al={anilist_id}:",
            provider.manifest.id, provider.manifest.version
        );
        let fallback_prefix = format!(
            "v{CACHE_SCHEMA_VERSION}:str:{}@{}#:",
            provider.manifest.id, provider.manifest.version
        );
        let mut memory = self.memory.lock().unwrap_or_else(|e| e.into_inner());
        let preserve = |key: &(CacheNamespace, String)| {
            key.0 != CacheNamespace::Streams
                || (!key.1.starts_with(&prefix) && !key.1.starts_with(&fallback_prefix))
        };
        memory.0.retain(|key, _| preserve(key));
        memory.1.retain(preserve);
    }

    pub fn invalidate_extension(&self, extension_id: &str) {
        let _gate = self
            .persistence_gate
            .write()
            .unwrap_or_else(|e| e.into_inner());
        self.generation.fetch_add(1, Ordering::AcqRel);
        self.invalidate_episode_references(extension_id, None);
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
            if let Ok(entries) = fs::read_dir(&dir) {
                for entry in entries.flatten() {
                    let path = entry.path();
                    if let Ok(text) = fs::read_to_string(&path)
                        && let Ok(parsed) = serde_json::from_str::<DiskEntry>(&text)
                        && parsed.extension_id == extension_id
                    {
                        let _ = fs::remove_file(&path);
                        if let Some(indexed) = ext_dir_index()
                            .lock()
                            .unwrap_or_else(|e| e.into_inner())
                            .get_mut(&dir)
                        {
                            indexed.remove(&path);
                        }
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
        let _gate = self
            .persistence_gate
            .write()
            .unwrap_or_else(|e| e.into_inner());
        self.generation.fetch_add(1, Ordering::AcqRel);
        self.episode_references
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clear();
        self.trim_memory();
        if let Some(root) = self.root.read().unwrap_or_else(|e| e.into_inner()).clone() {
            clear_ext_dir_index(&root);
            let _ = fs::remove_dir_all(root);
        }
    }

    #[allow(clippy::too_many_arguments)]
    fn insert_memory(
        &self,
        ns: CacheNamespace,
        key: String,
        extension_id: String,
        _extension_version: String,
        value_json: String,
        fresh_ttl: Duration,
        stale_ttl: Duration,
    ) {
        let now = Instant::now();
        let expires_at = now + fresh_ttl;
        let stale_until = now + stale_ttl.max(fresh_ttl);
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
                stale_until,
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

fn read_disk_entry(
    path: &Path,
    expected_key: &str,
    now_secs: u64,
    allow_stale: bool,
) -> Option<DiskEntry> {
    let mut buf = Vec::new();
    File::open(path)
        .ok()?
        .take(MAX_DISK_ENTRY_BYTES as u64 + 1)
        .read_to_end(&mut buf)
        .ok()?;
    if buf.len() > MAX_DISK_ENTRY_BYTES {
        let _ = fs::remove_file(path);
        return None;
    }
    let Ok(entry) = serde_json::from_slice::<DiskEntry>(&buf) else {
        let _ = fs::remove_file(path);
        return None;
    };
    if entry.schema_version != CACHE_SCHEMA_VERSION
        || entry.key != expected_key
        || now_secs < entry.created_secs
    {
        return None;
    }
    let limit = if allow_stale {
        entry.stale_until_secs.max(entry.expires_secs)
    } else {
        entry.expires_secs
    };
    if now_secs >= limit {
        return None;
    }
    Some(entry)
}

static EXT_DIR_INDEX: std::sync::OnceLock<Mutex<HashMap<PathBuf, HashMap<PathBuf, SystemTime>>>> =
    std::sync::OnceLock::new();

fn ext_dir_index() -> &'static Mutex<HashMap<PathBuf, HashMap<PathBuf, SystemTime>>> {
    EXT_DIR_INDEX.get_or_init(|| Mutex::new(HashMap::new()))
}

fn clear_ext_dir_index(root: &Path) {
    let mut map = ext_dir_index().lock().unwrap_or_else(|e| e.into_inner());
    map.retain(|dir, _| !dir.starts_with(root));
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
    let modified = fs::metadata(&target)
        .and_then(|m| m.modified())
        .unwrap_or_else(|_| SystemTime::now());
    let mut all_dirs = ext_dir_index().lock().unwrap_or_else(|e| e.into_inner());
    let dir_entries = all_dirs.entry(dir.clone()).or_insert_with(|| {
        let mut loaded = HashMap::new();
        if let Ok(read) = fs::read_dir(&dir) {
            for e in read.filter_map(Result::ok) {
                let p = e.path();
                if p.extension().and_then(|ext| ext.to_str()) == Some("json") {
                    let m = fs::metadata(&p)
                        .and_then(|meta| meta.modified())
                        .unwrap_or(UNIX_EPOCH);
                    loaded.insert(p, m);
                }
            }
        }
        loaded
    });
    dir_entries.insert(target, modified);
    if dir_entries.len() > MAX_DISK_FILES {
        let mut sorted: Vec<_> = dir_entries.iter().map(|(p, t)| (*t, p.clone())).collect();
        sorted.sort_unstable();
        let remove_count = dir_entries.len() - MAX_DISK_FILES;
        for (_, path) in sorted.into_iter().take(remove_count) {
            let _ = fs::remove_file(&path);
            dir_entries.remove(&path);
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
            confidence: None,
            is_pinned: false,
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
    #[test]
    fn expiring_source_does_not_evict_other_sources_in_same_batch() {
        let cache = ExtensionCache::default();
        let short = PlaybackSource {
            provider_id: "ext.a".to_owned(),
            provider_name: "Test".to_owned(),
            url: "https://example.com/short.m3u8".to_owned(),
            transport: StreamTransport::Hls,
            audio: AudioVariant::Sub,
            server_id: None,
            server_name: None,
            quality: None,
            headers: vec![],
            subtitles: vec![],
            expires_at_ms: Some(unix_ms() + 1_000),
            refresh_token: None,
            can_refresh: false,
        };
        let long = PlaybackSource {
            url: "https://example.com/long.m3u8".to_owned(),
            expires_at_ms: None,
            ..short.clone()
        };
        cache.put_streams("mixed", "ext.a", "1.0.0", &[short, long.clone()]);
        assert_eq!(cache.get_streams("mixed").unwrap(), vec![long]);
    }
    #[test]
    fn an_inflight_lookup_cannot_repopulate_a_cleared_cache() {
        let cache = ExtensionCache::default();
        let runtime = tokio::runtime::Builder::new_current_thread()
            .build()
            .unwrap();
        runtime.block_on(cache.track_generation(async {
            cache.put(
                CacheNamespace::Winner,
                "before",
                "test",
                "1",
                &true,
                Duration::from_secs(5),
            );
            cache.clear_all();
            cache.put(
                CacheNamespace::Winner,
                "after",
                "test",
                "1",
                &true,
                Duration::from_secs(5),
            );
        }));
        assert_eq!(cache.get::<bool>(CacheNamespace::Winner, "before"), None);
        assert_eq!(cache.get::<bool>(CacheNamespace::Winner, "after"), None);
    }

    #[test]
    fn incremental_disk_index_enforces_file_limit() {
        let root = std::env::temp_dir().join(format!("still-ext-evict-{}", std::process::id()));
        let _ = fs::remove_dir_all(&root);
        let cache = ExtensionCache::new(Some(root.clone()));
        for i in 0..(MAX_DISK_FILES + 8) {
            cache.put(
                CacheNamespace::Winner,
                &format!("win-{i}"),
                "ext.a",
                "1.0.0",
                &i,
                Duration::from_secs(60),
            );
        }
        let count = fs::read_dir(root.join("winner"))
            .unwrap()
            .filter_map(Result::ok)
            .filter(|e| e.path().extension().and_then(|x| x.to_str()) == Some("json"))
            .count();
        assert_eq!(count, MAX_DISK_FILES);
        cache.clear_all();
        let _ = fs::remove_dir_all(&root);
    }
}
