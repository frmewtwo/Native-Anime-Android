use crate::extensions::cache::{CacheFreshness, ExtensionCache, unix_ms};
use crate::extensions::discovery::{
    EnabledExtension, cached_provider_episodes, cached_provider_episodes_with_freshness,
    discover_episodes_concurrently, discover_sources_progressive, is_movie_or_single_format,
    load_provider_episodes, map_discovered_episodes, rank_providers,
    resolve_single_provider_streams,
};
use crate::extensions::latency::{self, Metric};
use crate::extensions::manifest::{
    active_script_path, atomic_install_script, atomic_write_json, backup_script_path,
    check_update_allowed, parse_and_validate_repo_manifest, resolve_entry_url, rollback_script,
    script_dir_for, verify_extension_package,
};
use crate::extensions::network_bridge::{ExtensionNetworkBridge, HttpRequest};
use crate::extensions::runtime::{
    DEFAULT_EXEC_TIMEOUT, DEFAULT_MEMORY_LIMIT_BYTES, ExtensionRuntimeHost, ExtensionStorage,
    LOW_MEMORY_LIMIT_BYTES,
};
use crate::extensions::scheduler::{CancelHandle, PriorityScheduler};
use crate::extensions::security::{compare_versions, sha256_hex};
use crate::extensions::matching::{build_bounded_search_queries, evaluate_candidate};
use crate::extensions::types::{
    AnimeMatch, AnimeMatchCandidate, AnimeQuery, AvailableExtensionRecord, DiscoveryResult,
    EpisodeAvailabilityStatus, EpisodeCacheFreshness, EpisodeDiscoveryRequest,
    EpisodeDiscoverySnapshot, EpisodeLookupHint, EpisodeProviderRoster, EpisodeProviderSummary,
    ExtensionDeviceConfig, ExtensionEpisode, ExtensionEpisodeCatalog, ExtensionError,
    ExtensionHealthSnapshot, ExtensionLifecycleState, ExtensionManifest, ExtensionStateSnapshot,
    ExtensionTrustState, InstalledExtensionRecord, MatchConfidence, NetworkPermissions,
    PlaybackSource, RepositoryManifest, RepositoryRecord,
    RuntimePoolStats, RuntimeTestStats, STILL_SDK_VERSION, StreamPreferences, TaskPriority,
};
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, VecDeque};
use std::fs;
use std::path::PathBuf;
use std::sync::{
    Arc, Mutex, RwLock,
    atomic::{AtomicBool, AtomicU64, Ordering},
};
use std::time::{Duration, Instant};

const WARMUP_KEY: &str = "startup/provider-warmup";
const STATE_FILE: &str = "state.json";
const MAX_AVAILABILITY_MEM_ENTRIES: usize = 48;
const AVAILABILITY_FRESH_WITH_EPISODES: Duration = Duration::from_secs(90);
const AVAILABILITY_DISPLAY_WITH_EPISODES: Duration = Duration::from_secs(300);
const AVAILABILITY_EMPTY_TTL: Duration = Duration::from_secs(15);
pub const EPISODE_LOOKUP_BUDGET: Duration = Duration::from_secs(12);

type AvailabilityKey = (u32, Option<String>);

struct CachedAvailability {
    snapshot: EpisodeDiscoverySnapshot,
    fresh_until: Instant,
    display_until: Instant,
}

struct AvailabilityMemCache {
    entries: HashMap<AvailabilityKey, CachedAvailability>,
    order: VecDeque<AvailabilityKey>,
}

impl AvailabilityMemCache {
    fn new() -> Self {
        Self {
            entries: HashMap::new(),
            order: VecDeque::new(),
        }
    }

    fn get_fresh(&mut self, key: &AvailabilityKey, now: Instant) -> Option<EpisodeDiscoverySnapshot> {
        let entry = self.entries.get(key)?;
        if entry.fresh_until > now {
            Some(entry.snapshot.clone())
        } else {
            None
        }
    }

    fn get_display(
        &mut self,
        key: &AvailabilityKey,
        now: Instant,
    ) -> Option<(EpisodeDiscoverySnapshot, EpisodeCacheFreshness)> {
        let entry = self.entries.get(key)?;
        if entry.fresh_until > now {
            Some((entry.snapshot.clone(), EpisodeCacheFreshness::Fresh))
        } else if entry.display_until > now {
            let mut snap = entry.snapshot.clone();
            snap.cache_freshness = EpisodeCacheFreshness::Stale;
            Some((snap, EpisodeCacheFreshness::Stale))
        } else {
            self.entries.remove(key);
            self.order.retain(|k| k != key);
            None
        }
    }

    fn insert(&mut self, key: AvailabilityKey, snapshot: EpisodeDiscoverySnapshot, now: Instant) {
        let has_episodes = !snapshot.episodes.is_empty();
        let (fresh_ttl, display_ttl) = if has_episodes {
            (AVAILABILITY_FRESH_WITH_EPISODES, AVAILABILITY_DISPLAY_WITH_EPISODES)
        } else {
            (AVAILABILITY_EMPTY_TTL, AVAILABILITY_EMPTY_TTL)
        };
        if !self.entries.contains_key(&key) {
            self.order.push_back(key.clone());
        }
        self.entries.insert(
            key,
            CachedAvailability {
                snapshot,
                fresh_until: now + fresh_ttl,
                display_until: now + display_ttl,
            },
        );
        while self.entries.len() > MAX_AVAILABILITY_MEM_ENTRIES {
            if let Some(oldest) = self.order.pop_front() {
                self.entries.remove(&oldest);
            } else {
                break;
            }
        }
    }

    fn remove(&mut self, key: &AvailabilityKey) {
        self.entries.remove(key);
        self.order.retain(|k| k != key);
    }

    fn clear(&mut self) {
        self.entries.clear();
        self.order.clear();
    }
}

struct ActiveEpisodeOp {
    request_key: String,
    speculative: bool,
    force_refresh: bool,
    cancel: CancelHandle,
    expand_tx: tokio::sync::watch::Sender<bool>,
    done_rx: tokio::sync::watch::Receiver<Option<EpisodeDiscoverySnapshot>>,
}

#[derive(Clone, Debug, Default, Serialize, Deserialize)]
struct PersistedState {
    repositories: Vec<RepositoryRecord>,
    repo_manifests: HashMap<String, RepositoryManifest>,
    installed: HashMap<String, InstalledExtensionRecord>,
    previous_manifests: HashMap<String, ExtensionManifest>,
    #[serde(default)]
    pinned_matches: HashMap<String, AnimeMatch>,
}

fn pin_key(provider_id: &str, anilist_id: u32, season: Option<u32>) -> String {
    format!("pin:{provider_id}:al={anilist_id}:s={}", season.unwrap_or(0))
}

pub struct ExtensionManager {
    storage_root: RwLock<Option<PathBuf>>,
    state: Mutex<PersistedState>,
    lifecycle_states: Mutex<HashMap<String, ExtensionLifecycleState>>,
    cache: Arc<ExtensionCache>,
    provider_snapshot: RwLock<Option<Vec<EnabledExtension>>>,
    provider_generation: AtomicU64,
    availability_generation: AtomicU64,
    availability_cache: Mutex<AvailabilityMemCache>,
    active_episode_ops: Mutex<HashMap<AvailabilityKey, Arc<ActiveEpisodeOp>>>,
    provider_snapshot_loader: Mutex<()>,
    network: Arc<ExtensionNetworkBridge>,
    storage: Arc<ExtensionStorage>,
    scheduler: Arc<PriorityScheduler>,
    runtime: Mutex<Option<Arc<ExtensionRuntimeHost>>>,
    active_cancels: Mutex<HashMap<String, CancelHandle>>,
    allow_loopback_tests: bool,
    low_ram_device: AtomicBool,
    warmup_active: AtomicBool,
}

struct ResetBoolOnDrop<'a>(&'a AtomicBool);

impl Drop for ResetBoolOnDrop<'_> {
    fn drop(&mut self) {
        self.0.store(false, Ordering::Release);
    }
}

struct DiscoveryCancellation<'a> {
    requests: &'a Mutex<HashMap<String, CancelHandle>>,
    key: &'a str,
    handle: CancelHandle,
}

impl Drop for DiscoveryCancellation<'_> {
    fn drop(&mut self) {
        self.handle.cancel();
        let mut requests = self.requests.lock().unwrap_or_else(|e| e.into_inner());
        if requests
            .get(self.key)
            .is_some_and(|handle| handle.is_same_request(&self.handle))
        {
            requests.remove(self.key);
        }
    }
}

impl ExtensionManager {
    pub fn new(allow_loopback_tests: bool) -> Result<Self, ExtensionError> {
        let network = Arc::new(ExtensionNetworkBridge::new(allow_loopback_tests)?);
        Ok(Self {
            storage_root: RwLock::new(None),
            state: Mutex::new(PersistedState::default()),
            lifecycle_states: Mutex::new(HashMap::new()),
            cache: Arc::new(ExtensionCache::default()),
            provider_snapshot: RwLock::new(None),
            provider_generation: AtomicU64::new(0),
            availability_generation: AtomicU64::new(0),
            availability_cache: Mutex::new(AvailabilityMemCache::new()),
            active_episode_ops: Mutex::new(HashMap::new()),
            provider_snapshot_loader: Mutex::new(()),
            network,
            storage: Arc::new(ExtensionStorage::default()),
            scheduler: Arc::new(PriorityScheduler::new(2)),
            runtime: Mutex::new(None),
            active_cancels: Mutex::new(HashMap::new()),
            allow_loopback_tests,
            low_ram_device: AtomicBool::new(false),
            warmup_active: AtomicBool::new(false),
        })
    }

    pub fn configure_dirs(
        &self,
        storage_dir: PathBuf,
        cache_dir: PathBuf,
    ) -> Result<(), ExtensionError> {
        fs::create_dir_all(&storage_dir).map_err(|e| ExtensionError::Internal {
            detail: format!("Failed creating extension storage dir: {e}"),
        })?;
        fs::create_dir_all(&cache_dir).map_err(|e| ExtensionError::Internal {
            detail: format!("Failed creating extension cache dir: {e}"),
        })?;
        self.cache.configure_root(cache_dir);
        self.storage.configure_root(&storage_dir);
        let state_path = storage_dir.join(STATE_FILE);
        let loaded = if state_path.exists() {
            fs::read_to_string(&state_path)
                .ok()
                .and_then(|s| serde_json::from_str::<PersistedState>(&s).ok())
                .unwrap_or_default()
        } else {
            PersistedState::default()
        };
        let mut state = self.state.lock().unwrap_or_else(|e| e.into_inner());
        *self.storage_root.write().unwrap_or_else(|e| e.into_inner()) = Some(storage_dir);
        *state = loaded;
        self.invalidate_provider_snapshot();
        Ok(())
    }

    pub fn configure_device(&self, config: ExtensionDeviceConfig) {
        self.low_ram_device.store(
            config.is_low_ram_device || config.total_ram_mb < 3200,
            Ordering::Release,
        );
        self.scheduler.configure_device(&config);
        if let Some(rt) = self
            .runtime
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .as_ref()
        {
            self.configure_runtime_limits(rt);
        }
    }

    fn configure_runtime_limits(&self, runtime: &ExtensionRuntimeHost) {
        runtime.set_memory_limit(self.worker_memory_limit());
        let constrained = self.low_ram_device.load(Ordering::Acquire);
        let pressure = self.scheduler.stats().memory_pressure_level;
        runtime.set_idle_retention(if pressure >= 10 {
            15
        } else if constrained {
            45
        } else {
            300
        });
    }

    fn worker_memory_limit(&self) -> usize {
        if self.low_ram_device.load(Ordering::Acquire)
            || self.scheduler.stats().memory_pressure_level >= 15
        {
            LOW_MEMORY_LIMIT_BYTES
        } else {
            DEFAULT_MEMORY_LIMIT_BYTES
        }
    }

    pub fn set_active_playback(&self, active: bool) {
        self.scheduler.set_active_playback(active);
        if active
            && let Some(rt) = self
                .runtime
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .as_ref()
        {
            rt.trim_idle(false);
        }
    }

    pub fn on_memory_pressure(&self, level: u32) {
        if level >= 10 {
            self.cancel_request(WARMUP_KEY);
        }
        self.scheduler.set_memory_pressure(level);
        if level >= 10 {
            self.cache.trim_memory();
            self.availability_cache
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .clear();
        }
        if let Some(rt) = self
            .runtime
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .as_ref()
        {
            self.configure_runtime_limits(rt);
            if level >= 10 {
                rt.trim_idle(level >= 15);
            }
        }
    }

    pub fn pool_stats(&self) -> RuntimePoolStats {
        let mut stats = self.scheduler.stats();
        stats.active_workers = 0;
        if let Some(runtime) = self
            .runtime
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .as_ref()
        {
            (stats.active_workers, stats.warm_runtimes) = runtime.usage();
        }
        stats
    }

    fn require_root(&self) -> Result<PathBuf, ExtensionError> {
        self.storage_root
            .read()
            .unwrap_or_else(|e| e.into_inner())
            .clone()
            .ok_or_else(|| ExtensionError::InitFailed {
                detail: "Extension storage directories are not configured".to_owned(),
            })
    }

    fn invalidate_provider_snapshot(&self) {
        let mut snapshot = self
            .provider_snapshot
            .write()
            .unwrap_or_else(|e| e.into_inner());
        self.provider_generation.fetch_add(1, Ordering::Release);
        *snapshot = None;
        drop(snapshot);
        self.invalidate_episode_availability();
    }

    pub fn availability_generation(&self) -> u64 {
        self.availability_generation.load(Ordering::Acquire)
    }

    pub fn invalidate_episode_availability(&self) {
        self.availability_generation.fetch_add(1, Ordering::AcqRel);
        self.availability_cache
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clear();
        let ops: Vec<Arc<ActiveEpisodeOp>> = self
            .active_episode_ops
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .drain()
            .map(|(_, op)| op)
            .collect();
        for op in ops {
            op.cancel.cancel();
            self.cancel_request(&op.request_key);
        }
    }

    fn persist_state_locked(&self, state: &PersistedState) -> Result<(), ExtensionError> {
        self.invalidate_provider_snapshot();
        let root = self.require_root()?;
        let raw = serde_json::to_vec_pretty(state).map_err(|e| ExtensionError::Internal {
            detail: format!("Failed serializing extension state: {e}"),
        })?;
        atomic_write_json(&root.join(STATE_FILE), &raw)
    }

    pub fn registry_generation(&self) -> u64 {
        self.provider_generation.load(Ordering::Acquire)
    }

    pub fn reset_provider_health(&self, provider_id: &str) {
        self.network.reset_provider(provider_id);
        self.set_lifecycle_state(provider_id, ExtensionLifecycleState::Registered);
    }

    fn set_lifecycle_state(&self, ext_id: &str, state: ExtensionLifecycleState) {
        self.lifecycle_states
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .insert(ext_id.to_owned(), state);
    }

    fn effective_lifecycle_state(&self, rec: &InstalledExtensionRecord) -> ExtensionLifecycleState {
        if rec.trust_state != ExtensionTrustState::Trusted {
            return ExtensionLifecycleState::Untrusted;
        }
        if !rec.enabled {
            return ExtensionLifecycleState::Disabled;
        }
        self.lifecycle_states
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .get(&rec.manifest.id)
            .copied()
            .unwrap_or(ExtensionLifecycleState::Registered)
    }

    fn ensure_runtime(&self) -> Arc<ExtensionRuntimeHost> {
        let mut guard = self.runtime.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(rt) = guard.as_ref() {
            return Arc::clone(rt);
        }
        let handle = tokio::runtime::Handle::current();
        let rt = Arc::new(ExtensionRuntimeHost::new(
            Arc::clone(&self.network),
            Arc::clone(&self.storage),
            handle,
        ));
        rt.set_bytecode_cache_dir(self.cache.root_dir().map(|d| d.join("bytecode")));
        self.configure_runtime_limits(&rt);
        *guard = Some(Arc::clone(&rt));
        rt
    }

    pub fn list_repositories(&self) -> Vec<RepositoryRecord> {
        self.state
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .repositories
            .clone()
    }

    pub fn list_installed(&self) -> Vec<InstalledExtensionRecord> {
        let guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        let mut out: Vec<_> = guard
            .installed
            .values()
            .cloned()
            .map(|mut rec| {
                let h = self.network.health_snapshot(&rec.manifest.id);
                rec.health_status = h.status;
                rec.consecutive_failures = h.consecutive_failures;
                rec.cooldown_remaining_secs = h.cooldown_remaining_secs;
                if rec.last_error.is_none() {
                    rec.last_error = h.last_error;
                }
                rec.lifecycle_state = self.effective_lifecycle_state(&rec);
                rec
            })
            .collect();
        out.sort_by(|a, b| {
            a.priority
                .cmp(&b.priority)
                .then_with(|| a.manifest.id.cmp(&b.manifest.id))
        });
        out
    }

    pub fn list_available(&self) -> Vec<ExtensionManifest> {
        self.list_available_entries()
            .into_iter()
            .map(|entry| entry.manifest)
            .collect()
    }

    pub fn list_available_entries(&self) -> Vec<AvailableExtensionRecord> {
        let guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        let mut out = Vec::new();
        for repo in &guard.repositories {
            if repo.trust_state == ExtensionTrustState::Revoked {
                continue;
            }
            if let Some(manifest) = guard.repo_manifests.get(&repo.id) {
                for ext in &manifest.extensions {
                    if out
                        .iter()
                        .any(|existing: &AvailableExtensionRecord| existing.manifest.id == ext.id)
                    {
                        continue;
                    }
                    let installed = guard.installed.get(&ext.id);
                    let is_update = installed.is_some_and(|inst| {
                        compare_versions(&ext.version, &inst.manifest.version)
                            .is_ok_and(|o| o == std::cmp::Ordering::Greater)
                    });
                    out.push(AvailableExtensionRecord {
                        manifest: ext.clone(),
                        repository_id: repo.id.clone(),
                        repository_name: repo.name.clone(),
                        trust_state: repo.trust_state,
                        is_installed: installed.is_some(),
                        is_update,
                    });
                }
            }
        }
        out
    }

    pub fn state_snapshot(&self) -> ExtensionStateSnapshot {
        let guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        let registry_generation = self.provider_generation.load(Ordering::Acquire);
        let repositories = guard.repositories.clone();
        let lifecycle_map = self
            .lifecycle_states
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        let mut installed: Vec<_> = guard
            .installed
            .values()
            .cloned()
            .map(|mut rec| {
                let h = self.network.health_snapshot(&rec.manifest.id);
                rec.health_status = h.status;
                rec.consecutive_failures = h.consecutive_failures;
                rec.cooldown_remaining_secs = h.cooldown_remaining_secs;
                if rec.last_error.is_none() {
                    rec.last_error = h.last_error;
                }
                rec.lifecycle_state = if rec.trust_state != ExtensionTrustState::Trusted {
                    ExtensionLifecycleState::Untrusted
                } else if !rec.enabled {
                    ExtensionLifecycleState::Disabled
                } else {
                    lifecycle_map
                        .get(&rec.manifest.id)
                        .copied()
                        .unwrap_or(ExtensionLifecycleState::Registered)
                };
                rec
            })
            .collect();
        drop(lifecycle_map);
        installed.sort_by(|a, b| {
            a.priority
                .cmp(&b.priority)
                .then_with(|| a.manifest.id.cmp(&b.manifest.id))
        });

        let mut available_entries = Vec::new();
        for repo in &guard.repositories {
            if repo.trust_state == ExtensionTrustState::Revoked {
                continue;
            }
            if let Some(manifest) = guard.repo_manifests.get(&repo.id) {
                for ext in &manifest.extensions {
                    if available_entries
                        .iter()
                        .any(|existing: &AvailableExtensionRecord| existing.manifest.id == ext.id)
                    {
                        continue;
                    }
                    let inst = guard.installed.get(&ext.id);
                    let is_update = inst.is_some_and(|item| {
                        compare_versions(&ext.version, &item.manifest.version)
                            .is_ok_and(|o| o == std::cmp::Ordering::Greater)
                    });
                    available_entries.push(AvailableExtensionRecord {
                        manifest: ext.clone(),
                        repository_id: repo.id.clone(),
                        repository_name: repo.name.clone(),
                        trust_state: repo.trust_state,
                        is_installed: inst.is_some(),
                        is_update,
                    });
                }
            }
        }
        drop(guard);
        let pool_stats = self.pool_stats();
        ExtensionStateSnapshot {
            sdk_version: STILL_SDK_VERSION.to_owned(),
            registry_generation,
            repositories,
            installed,
            available_entries,
            pool_stats,
        }
    }

    pub fn add_repository_from_json(
        &self,
        url: String,
        raw_manifest_json: &str,
        trusted: bool,
    ) -> Result<RepositoryRecord, ExtensionError> {
        let manifest = parse_and_validate_repo_manifest(raw_manifest_json)?;
        let trust_state = if trusted {
            ExtensionTrustState::Trusted
        } else {
            ExtensionTrustState::Unverified
        };
        let rec = RepositoryRecord {
            id: manifest.id.clone(),
            url: url.trim().to_owned(),
            name: manifest.name.clone(),
            description: manifest.description.clone(),
            trust_state,
            publisher_key_hex: manifest.publisher_key_hex.clone(),
            last_refreshed_ms: Some(unix_ms()),
            last_error: None,
            extension_count: manifest.extensions.len() as u32,
        };
        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        if guard
            .repositories
            .iter()
            .any(|r| r.id == rec.id || r.url == rec.url)
        {
            return Err(ExtensionError::RepositoryFailed {
                detail: format!("Repository '{}' is already added", rec.name),
            });
        }
        // Mark available updates for already-installed extensions from this repo.
        for ext in &manifest.extensions {
            if let Some(inst) = guard.installed.get_mut(&ext.id)
                && compare_versions(&ext.version, &inst.manifest.version)
                    .is_ok_and(|o| o == std::cmp::Ordering::Greater)
            {
                inst.has_update = true;
                inst.available_version = Some(ext.version.clone());
            }
        }
        guard.repo_manifests.insert(rec.id.clone(), manifest);
        guard.repositories.push(rec.clone());
        self.persist_state_locked(&guard)?;
        Ok(rec)
    }

    pub async fn add_repository(
        &self,
        repo_url: String,
        trusted: bool,
    ) -> Result<RepositoryRecord, ExtensionError> {
        let parsed =
            url::Url::parse(repo_url.trim()).map_err(|_| ExtensionError::RepositoryFailed {
                detail: "Invalid repository URL".to_owned(),
            })?;
        let host = parsed
            .host_str()
            .ok_or_else(|| ExtensionError::RepositoryFailed {
                detail: "Repository URL missing host".to_owned(),
            })?;
        let perms = NetworkPermissions {
            domains: vec![host.to_owned()],
            allow_http_loopback_for_tests: self.allow_loopback_tests,
        };
        let resp = self
            .network
            .fetch(
                &format!("repo:{host}"),
                &perms,
                HttpRequest {
                    url: repo_url.trim().to_owned(),
                    method: "GET".to_owned(),
                    headers: vec![],
                    body: None,
                    timeout_ms: Some(10_000),
                },
            )
            .await?;
        if resp.status < 200 || resp.status >= 300 {
            return Err(ExtensionError::RepositoryFailed {
                detail: format!("Repository returned HTTP {}", resp.status),
            });
        }
        self.add_repository_from_json(repo_url, &resp.body, trusted)
    }

    pub async fn refresh_repository(
        &self,
        repo_id: String,
    ) -> Result<RepositoryRecord, ExtensionError> {
        let url = {
            let guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
            guard
                .repositories
                .iter()
                .find(|r| r.id == repo_id)
                .map(|r| r.url.clone())
                .ok_or_else(|| ExtensionError::RepositoryFailed {
                    detail: "Repository not found".to_owned(),
                })?
        };
        let parsed = url::Url::parse(&url).map_err(|_| ExtensionError::RepositoryFailed {
            detail: "Invalid stored repository URL".to_owned(),
        })?;
        let host = parsed.host_str().unwrap_or_default().to_owned();
        let perms = NetworkPermissions {
            domains: vec![host.clone()],
            allow_http_loopback_for_tests: self.allow_loopback_tests,
        };
        let fetch_res = self
            .network
            .fetch(
                &format!("repo:{host}"),
                &perms,
                HttpRequest {
                    url,
                    method: "GET".to_owned(),
                    headers: vec![],
                    body: None,
                    timeout_ms: Some(10_000),
                },
            )
            .await;

        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        match fetch_res {
            Ok(resp) if (200..300).contains(&resp.status) => {
                let manifest = parse_and_validate_repo_manifest(&resp.body)?;
                for ext in &manifest.extensions {
                    if let Some(inst) = guard.installed.get_mut(&ext.id)
                        && compare_versions(&ext.version, &inst.manifest.version)
                            .is_ok_and(|o| o == std::cmp::Ordering::Greater)
                    {
                        inst.has_update = true;
                        inst.available_version = Some(ext.version.clone());
                    }
                }
                let idx = guard
                    .repositories
                    .iter()
                    .position(|r| r.id == repo_id)
                    .ok_or_else(|| ExtensionError::RepositoryFailed {
                        detail: "Repository removed during refresh".to_owned(),
                    })?;
                guard.repositories[idx].name = manifest.name.clone();
                guard.repositories[idx].description = manifest.description.clone();
                guard.repositories[idx].publisher_key_hex = manifest.publisher_key_hex.clone();
                guard.repositories[idx].last_refreshed_ms = Some(unix_ms());
                guard.repositories[idx].last_error = None;
                guard.repositories[idx].extension_count = manifest.extensions.len() as u32;
                let updated = guard.repositories[idx].clone();
                guard.repo_manifests.insert(repo_id, manifest);
                self.persist_state_locked(&guard)?;
                Ok(updated)
            }
            Ok(resp) => {
                let msg = format!("HTTP {}", resp.status);
                if let Some(r) = guard.repositories.iter_mut().find(|r| r.id == repo_id) {
                    r.last_error = Some(msg.clone());
                    let _ = self.persist_state_locked(&guard);
                }
                Err(ExtensionError::RepositoryFailed {
                    detail: format!(
                        "Repository unavailable ({msg}); installed extensions remain active"
                    ),
                })
            }
            Err(err) => {
                if let Some(r) = guard.repositories.iter_mut().find(|r| r.id == repo_id) {
                    r.last_error = Some(err.to_string());
                    let _ = self.persist_state_locked(&guard);
                }
                Err(err)
            }
        }
    }

    pub fn set_repository_trust(
        &self,
        repo_id: &str,
        trust_state: ExtensionTrustState,
    ) -> Result<(), ExtensionError> {
        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        let repo = guard
            .repositories
            .iter_mut()
            .find(|r| r.id == repo_id)
            .ok_or_else(|| ExtensionError::RepositoryFailed {
                detail: "Repository not found".to_owned(),
            })?;
        repo.trust_state = trust_state;
        for inst in guard.installed.values_mut() {
            if inst.repository_id.as_deref() == Some(repo_id) {
                inst.trust_state = trust_state;
                if trust_state == ExtensionTrustState::Revoked {
                    inst.enabled = false;
                }
            }
        }
        self.persist_state_locked(&guard)
    }

    pub fn remove_repository(&self, repo_id: &str) -> Result<(), ExtensionError> {
        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        guard.repositories.retain(|r| r.id != repo_id);
        guard.repo_manifests.remove(repo_id);
        self.persist_state_locked(&guard)
    }

    pub fn install_extension_bytes(
        &self,
        manifest: ExtensionManifest,
        script_bytes: &[u8],
        repository_id: Option<String>,
        trust_state: ExtensionTrustState,
        pinned_key_hex: Option<&str>,
        require_signature: bool,
    ) -> Result<InstalledExtensionRecord, ExtensionError> {
        let ext_id = manifest.id.clone();
        self.set_lifecycle_state(&ext_id, ExtensionLifecycleState::Installing);
        if trust_state == ExtensionTrustState::Revoked {
            self.set_lifecycle_state(&ext_id, ExtensionLifecycleState::Untrusted);
            return Err(ExtensionError::Untrusted {
                detail: "Extension publisher/repository is revoked".to_owned(),
            });
        }
        self.set_lifecycle_state(&ext_id, ExtensionLifecycleState::Validating);
        if let Err(err) =
            verify_extension_package(&manifest, script_bytes, pinned_key_hex, require_signature)
        {
            self.set_lifecycle_state(&ext_id, ExtensionLifecycleState::Failed);
            return Err(err);
        }

        let root = self.require_root()?;
        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        let mut previous_version = None;
        let mut priority = guard.installed.len() as i32;
        let mut settings_json = "{}".to_owned();
        let mut enabled = trust_state == ExtensionTrustState::Trusted;

        if let Some(existing) = guard.installed.get(&manifest.id) {
            self.set_lifecycle_state(&ext_id, ExtensionLifecycleState::Updating);
            let old_key = existing
                .manifest
                .signature
                .as_ref()
                .map(|s| s.public_key_hex.as_str());
            let new_key = manifest
                .signature
                .as_ref()
                .map(|s| s.public_key_hex.as_str());
            check_update_allowed(
                &existing.manifest.version,
                &manifest.version,
                old_key,
                new_key,
            )?;
            previous_version = Some(existing.manifest.version.clone());
            priority = existing.priority;
            settings_json = existing.settings_json.clone();
            enabled = existing.enabled && trust_state == ExtensionTrustState::Trusted;
            let prev_manifest = existing.manifest.clone();
            guard
                .previous_manifests
                .insert(manifest.id.clone(), prev_manifest);
        }

        atomic_install_script(&root, &manifest.id, script_bytes)?;
        let lifecycle_state = if trust_state != ExtensionTrustState::Trusted {
            ExtensionLifecycleState::Untrusted
        } else if !enabled {
            ExtensionLifecycleState::Disabled
        } else {
            ExtensionLifecycleState::Registered
        };
        let rec = InstalledExtensionRecord {
            manifest: manifest.clone(),
            repository_id,
            enabled,
            priority,
            trust_state,
            installed_at_ms: unix_ms(),
            previous_version,
            has_update: false,
            available_version: None,
            settings_json,
            health_status: crate::extensions::types::ProviderHealthStatus::Healthy,
            last_error: None,
            consecutive_failures: 0,
            lifecycle_state,
            cooldown_remaining_secs: 0,
        };
        guard.installed.insert(manifest.id.clone(), rec.clone());
        // Invalidate stale manual pins for this extension when updated so incompatible IDs aren't reused.
        let pin_prefix = format!("pin:{}:", manifest.id);
        guard.pinned_matches.retain(|k, _| !k.starts_with(&pin_prefix));
        self.persist_state_locked(&guard)?;
        drop(guard);

        self.set_lifecycle_state(&ext_id, lifecycle_state);
        // Invalidate caches and evict warm runtime so updates take effect cleanly.
        self.cache.invalidate_extension(&manifest.id);
        self.network.reset_provider(&manifest.id);
        if let Some(rt) = self
            .runtime
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .as_ref()
        {
            rt.evict_extension(&manifest.id);
        }
        Ok(rec)
    }

    pub async fn install_from_repository(
        &self,
        repo_id: &str,
        extension_id: &str,
    ) -> Result<InstalledExtensionRecord, ExtensionError> {
        let (repo_url, trust_state, pinned_key, manifest) = {
            let guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
            let repo = guard
                .repositories
                .iter()
                .find(|r| r.id == repo_id)
                .ok_or_else(|| ExtensionError::RepositoryFailed {
                    detail: "Repository not found".to_owned(),
                })?;
            let repo_manifest = guard.repo_manifests.get(repo_id).ok_or_else(|| {
                ExtensionError::RepositoryFailed {
                    detail: "Repository manifest not cached; refresh first".to_owned(),
                }
            })?;
            let ext = repo_manifest
                .extensions
                .iter()
                .find(|e| e.id == extension_id)
                .cloned()
                .ok_or_else(|| ExtensionError::RepositoryFailed {
                    detail: format!("Extension '{extension_id}' not found in repository"),
                })?;
            (
                repo.url.clone(),
                repo.trust_state,
                repo.publisher_key_hex.clone(),
                ext,
            )
        };
        let entry_url = resolve_entry_url(&repo_url, &manifest.entry_point)?;
        let parsed = url::Url::parse(&entry_url).map_err(|_| ExtensionError::RepositoryFailed {
            detail: "Invalid extension entry URL".to_owned(),
        })?;
        let host = parsed.host_str().unwrap_or_default().to_owned();
        let perms = NetworkPermissions {
            domains: vec![host.clone()],
            allow_http_loopback_for_tests: self.allow_loopback_tests,
        };
        let resp = self
            .network
            .fetch(
                &format!("repo:{host}"),
                &perms,
                HttpRequest {
                    url: entry_url,
                    method: "GET".to_owned(),
                    headers: vec![],
                    body: None,
                    timeout_ms: Some(12_000),
                },
            )
            .await?;
        if resp.status < 200 || resp.status >= 300 {
            return Err(ExtensionError::RepositoryFailed {
                detail: format!("Failed downloading extension (HTTP {})", resp.status),
            });
        }
        self.install_extension_bytes(
            manifest,
            resp.body.as_bytes(),
            Some(repo_id.to_owned()),
            trust_state,
            pinned_key.as_deref(),
            pinned_key.is_some(),
        )
    }

    pub fn rollback_extension(
        &self,
        extension_id: &str,
    ) -> Result<InstalledExtensionRecord, ExtensionError> {
        let root = self.require_root()?;
        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        let prev_manifest = guard
            .previous_manifests
            .remove(extension_id)
            .ok_or_else(|| ExtensionError::RepositoryFailed {
                detail: "No previous version metadata available for rollback".to_owned(),
            })?;
        rollback_script(&root, extension_id)?;
        let rec = guard.installed.get_mut(extension_id).ok_or_else(|| {
            ExtensionError::RepositoryFailed {
                detail: "Extension is not installed".to_owned(),
            }
        })?;
        rec.manifest = prev_manifest;
        rec.previous_version = None;
        rec.has_update = true;
        rec.installed_at_ms = unix_ms();
        let out = rec.clone();
        self.persist_state_locked(&guard)?;
        drop(guard);

        self.cache.invalidate_extension(extension_id);
        self.network.reset_provider(extension_id);
        self.set_lifecycle_state(
            extension_id,
            if out.enabled {
                ExtensionLifecycleState::Registered
            } else {
                ExtensionLifecycleState::Disabled
            },
        );
        if let Some(rt) = self
            .runtime
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .as_ref()
        {
            rt.evict_extension(extension_id);
        }
        Ok(out)
    }

    pub fn remove_extension(&self, extension_id: &str) -> Result<(), ExtensionError> {
        let root = self.require_root()?;
        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        guard.installed.remove(extension_id);
        guard.previous_manifests.remove(extension_id);
        let pin_prefix = format!("pin:{extension_id}:");
        guard.pinned_matches.retain(|k, _| !k.starts_with(&pin_prefix));
        self.persist_state_locked(&guard)?;
        drop(guard);

        let _ = fs::remove_dir_all(script_dir_for(&root, extension_id));
        self.storage.clear_extension(extension_id);
        self.cache.invalidate_extension(extension_id);
        self.network.reset_provider(extension_id);
        self.lifecycle_states
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .remove(extension_id);
        if let Some(rt) = self
            .runtime
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .as_ref()
        {
            rt.evict_extension(extension_id);
        }
        Ok(())
    }

    pub fn set_extension_enabled(
        &self,
        extension_id: &str,
        enabled: bool,
    ) -> Result<(), ExtensionError> {
        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        let rec = guard.installed.get_mut(extension_id).ok_or_else(|| {
            ExtensionError::RepositoryFailed {
                detail: "Extension is not installed".to_owned(),
            }
        })?;
        if enabled && rec.trust_state != ExtensionTrustState::Trusted {
            return Err(ExtensionError::Untrusted {
                detail: "Trust this extension's repository before enabling it".to_owned(),
            });
        }
        rec.enabled = enabled;
        self.persist_state_locked(&guard)?;
        drop(guard);
        self.cache.invalidate_extension(extension_id);
        self.set_lifecycle_state(
            extension_id,
            if enabled {
                ExtensionLifecycleState::Registered
            } else {
                ExtensionLifecycleState::Disabled
            },
        );
        if !enabled
            && let Some(rt) = self
                .runtime
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .as_ref()
        {
            rt.evict_extension(extension_id);
        }
        Ok(())
    }

    pub fn set_extension_priority(
        &self,
        extension_id: &str,
        priority: i32,
    ) -> Result<(), ExtensionError> {
        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        let rec = guard.installed.get_mut(extension_id).ok_or_else(|| {
            ExtensionError::RepositoryFailed {
                detail: "Extension is not installed".to_owned(),
            }
        })?;
        rec.priority = priority;
        self.persist_state_locked(&guard)
    }

    pub fn reorder_extension_priorities(
        &self,
        ordered_ids: &[String],
    ) -> Result<(), ExtensionError> {
        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        for ext_id in ordered_ids {
            if !guard.installed.contains_key(ext_id) {
                return Err(ExtensionError::RepositoryFailed {
                    detail: format!("Extension '{ext_id}' is not installed"),
                });
            }
        }
        let mut assigned = std::collections::HashSet::with_capacity(ordered_ids.len());
        let mut next_priority = 0i32;
        for ext_id in ordered_ids {
            if assigned.insert(ext_id.as_str())
                && let Some(rec) = guard.installed.get_mut(ext_id)
            {
                rec.priority = next_priority;
                next_priority += 1;
            }
        }
        // Preserve deterministic ordering for any installed extensions not listed in ordered_ids.
        let mut remaining: Vec<(i32, String)> = guard
            .installed
            .iter()
            .filter(|(id, _)| !assigned.contains(id.as_str()))
            .map(|(id, rec)| (rec.priority, id.clone()))
            .collect();
        remaining.sort();
        for (_, id) in remaining {
            if let Some(rec) = guard.installed.get_mut(&id) {
                rec.priority = next_priority;
                next_priority += 1;
            }
        }
        self.persist_state_locked(&guard)
    }

    pub fn set_extension_settings(
        &self,
        extension_id: &str,
        settings_json: &str,
    ) -> Result<(), ExtensionError> {
        serde_json::from_str::<serde_json::Value>(settings_json).map_err(|_| {
            ExtensionError::InvalidManifest {
                detail: "Settings must be valid JSON".to_owned(),
            }
        })?;
        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        let rec = guard.installed.get_mut(extension_id).ok_or_else(|| {
            ExtensionError::RepositoryFailed {
                detail: "Extension is not installed".to_owned(),
            }
        })?;
        rec.settings_json = settings_json.to_owned();
        self.persist_state_locked(&guard)?;
        drop(guard);
        self.cache.invalidate_extension(extension_id);
        if let Some(rt) = self
            .runtime
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .as_ref()
        {
            rt.evict_extension(extension_id);
        }
        Ok(())
    }

    pub fn health_snapshot(&self, provider_id: &str) -> ExtensionHealthSnapshot {
        self.network.health_snapshot(provider_id)
    }

    pub fn has_backup(&self, extension_id: &str) -> bool {
        self.require_root()
            .ok()
            .is_some_and(|root| backup_script_path(&root, extension_id).exists())
    }

    fn load_enabled_providers(
        &self,
        preferred_id: Option<&str>,
    ) -> Result<Vec<EnabledExtension>, ExtensionError> {
        let select = |providers: &[EnabledExtension]| {
            providers
                .iter()
                .filter(|provider| preferred_id.is_none_or(|id| provider.manifest.id == id))
                .cloned()
                .collect()
        };
        if let Some(snapshot) = self
            .provider_snapshot
            .read()
            .unwrap_or_else(|e| e.into_inner())
            .as_ref()
        {
            return Ok(select(snapshot));
        }
        let _single_loader = self
            .provider_snapshot_loader
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        loop {
            if let Some(snapshot) = self
                .provider_snapshot
                .read()
                .unwrap_or_else(|e| e.into_inner())
                .as_ref()
            {
                return Ok(select(snapshot));
            }
            let _span = latency::span(Metric::ProviderSnapshotBuild);
            let (root, generation, installed) = {
                let state = self.state.lock().unwrap_or_else(|e| e.into_inner());
                let generation = self.provider_generation.load(Ordering::Acquire);
                (
                    self.require_root()?,
                    generation,
                    state
                        .installed
                        .values()
                        .filter(|record| {
                            record.enabled && record.trust_state == ExtensionTrustState::Trusted
                        })
                        .cloned()
                        .collect::<Vec<_>>(),
                )
            };
            let loaded: Vec<_> = installed
                .into_iter()
                .filter_map(|record| {
                    let script =
                        fs::read_to_string(active_script_path(&root, &record.manifest.id)).ok()?;
                    Some(EnabledExtension {
                        manifest: record.manifest,
                        script: script.into(),
                        settings_json: record.settings_json,
                        priority: record.priority,
                    })
                })
                .collect();
            // Recheck under the same lock as state mutations: the files may have
            // been updated or rolled back while we were reading them.
            let _state = self.state.lock().unwrap_or_else(|e| e.into_inner());
            if self.provider_generation.load(Ordering::Acquire) != generation {
                continue;
            }
            let mut snapshot = self
                .provider_snapshot
                .write()
                .unwrap_or_else(|e| e.into_inner());
            return Ok(select(snapshot.get_or_insert(loaded)));
        }
    }

    pub fn set_thermal_severe(&self, severe: bool) {
        self.scheduler.set_thermal_severe(severe);
        if severe {
            self.cancel_request(WARMUP_KEY);
        }
    }

    pub fn promote_warmup(&self) {
        if self.warmup_active.load(Ordering::Acquire) {
            // Warmup already holds the worker slot; let its bounded init finish so foreground
            // reuses the warm QuickJS runtime instead of double-compiling.
            self.promote_request(WARMUP_KEY);
        } else {
            // Warmup is still queued; cancel it so foreground takes the worker slot immediately.
            self.cancel_request(WARMUP_KEY);
        }
    }

    pub async fn warm_up_provider(&self) -> Result<bool, ExtensionError> {
        if self.low_ram_device.load(Ordering::Acquire) || !self.scheduler.can_warm_up() {
            return Ok(false);
        }
        let cancel = {
            let mut requests = self
                .active_cancels
                .lock()
                .unwrap_or_else(|e| e.into_inner());
            if requests.contains_key(WARMUP_KEY) {
                return Ok(false);
            }
            let cancel = CancelHandle::new();
            requests.insert(WARMUP_KEY.to_owned(), cancel.clone());
            cancel
        };
        let _registration = DiscoveryCancellation {
            requests: &self.active_cancels,
            key: WARMUP_KEY,
            handle: cancel.clone(),
        };
        let generation = self.provider_generation.load(Ordering::Acquire);
        let Some(provider) =
            self.load_enabled_providers(None)?
                .into_iter()
                .min_by(|left, right| {
                    (left.priority, &left.manifest.id).cmp(&(right.priority, &right.manifest.id))
                })
        else {
            return Ok(false);
        };
        tokio::time::timeout(Duration::from_secs(2), async {
            let permit = self
                .scheduler
                .acquire_for(
                    Some(&provider.manifest.id),
                    TaskPriority::Low,
                    cancel.clone(),
                )
                .await?;
            self.warmup_active.store(true, Ordering::Release);
            let _warmup_guard = ResetBoolOnDrop(&self.warmup_active);
            if cancel.is_cancelled()
                || !self.scheduler.can_warm_up()
                || generation != self.provider_generation.load(Ordering::Acquire)
            {
                return Ok(false);
            }
            match self
                .ensure_runtime()
                .call_json(
                    &permit,
                    provider.manifest,
                    provider.script,
                    provider.settings_json,
                    "",
                    String::new(),
                    None,
                    Duration::from_millis(750),
                    cancel.clone(),
                )
                .await
            {
                Ok(_) => Ok(true),
                Err(_) if cancel.is_cancelled() => Ok(false),
                Err(err) => Err(err),
            }
        })
        .await
        .unwrap_or(Ok(false))
    }

    pub fn cancel_request(&self, request_key: &str) {
        let prefix = format!("{request_key}|");
        let handles: Vec<CancelHandle> = {
            let mut requests = self
                .active_cancels
                .lock()
                .unwrap_or_else(|e| e.into_inner());
            let keys: Vec<String> = requests
                .keys()
                .filter(|k| k.as_str() == request_key || k.starts_with(&prefix))
                .cloned()
                .collect();
            keys.into_iter().filter_map(|k| requests.remove(&k)).collect()
        };
        if !handles.is_empty() {
            latency::add(Metric::CancelledCount, handles.len() as u64);
        }
        for handle in handles {
            handle.cancel();
        }
    }

    pub fn promote_request(&self, request_key: &str) {
        let prefix = format!("{request_key}|");
        let handles: Vec<CancelHandle> = {
            let active = self
                .active_cancels
                .lock()
                .unwrap_or_else(|e| e.into_inner());
            active
                .iter()
                .filter(|(k, _)| k.as_str() == request_key || k.starts_with(&prefix))
                .map(|(_, h)| h.clone())
                .collect()
        };
        if !handles.is_empty() {
            latency::add(Metric::SpeculativePromoted, handles.len() as u64);
        }
        for cancel in handles {
            self.scheduler.promote_request(&cancel);
        }
    }

    fn register_cancel(&self, request_key: &str) -> CancelHandle {
        let handle = CancelHandle::new();
        if let Some(prev) = self
            .active_cancels
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .insert(request_key.to_owned(), handle.clone())
        {
            prev.cancel();
        }
        handle
    }

    pub async fn get_episodes_for_provider(
        &self,
        provider_id: &str,
        query: AnimeQuery,
        priority: TaskPriority,
    ) -> Result<(AnimeMatch, Vec<ExtensionEpisode>), ExtensionError> {
        self.get_episode_catalog(provider_id, query, priority, false, None)
            .await
            .map(|(matched, catalog)| (matched, catalog.episodes))
    }

    pub async fn get_episode_catalog(
        &self,
        provider_id: &str,
        query: AnimeQuery,
        priority: TaskPriority,
        force_refresh: bool,
        request_key: Option<&str>,
    ) -> Result<(AnimeMatch, ExtensionEpisodeCatalog), ExtensionError> {
        const EPISODE_LOOKUP_BUDGET: Duration = Duration::from_secs(12);
        latency::set_provider(provider_id);
        let deadline = Instant::now() + EPISODE_LOOKUP_BUDGET;
        let stage = std::sync::atomic::AtomicU8::new(0); // 0=snapshot, 1=scheduler-queue, 2=provider-exec
        tokio::time::timeout(
            EPISODE_LOOKUP_BUDGET,
            self.cache.track_generation(async {
                let provider = self
                    .load_enabled_providers(Some(provider_id))?
                    .into_iter()
                    .next()
                    .ok_or_else(|| {
                        latency::set_outcome("unavailable");
                        ExtensionError::ProviderUnavailable {
                            detail: format!("Extension '{provider_id}' is not enabled or trusted"),
                        }
                    })?;
                let cached = (!force_refresh)
                    .then(|| cached_provider_episodes(&provider, &query, &self.cache))
                    .flatten();
                let (matched, episodes) = if let Some(cached) = cached {
                    latency::add(Metric::MappingHit, 1);
                    latency::add(Metric::EpisodesHit, 1);
                    latency::set_outcome("cache-hit");
                    cached
                } else {
                    let (cancel, _registration) = if let Some(key) = request_key {
                        let cancel = self.register_cancel(key);
                        (
                            cancel.clone(),
                            Some(DiscoveryCancellation {
                                requests: &self.active_cancels,
                                key,
                                handle: cancel,
                            }),
                        )
                    } else {
                        (CancelHandle::new(), None)
                    };
                    let pinned = query
                        .anilist_id
                        .and_then(|al_id| self.get_pinned_match(provider_id, al_id, query.season));
                    if let Some(ref p) = pinned
                        && let Some(al_id) = query.anilist_id
                        && al_id > 0
                    {
                        let map_key = crate::extensions::cache::ExtensionCacheKey::mapping(
                            &provider.manifest.id,
                            &provider.manifest.version,
                            al_id,
                            query.season,
                            &provider.settings_json,
                        );
                        self.cache.put(
                            crate::extensions::cache::CacheNamespace::Mappings,
                            &map_key,
                            &provider.manifest.id,
                            &provider.manifest.version,
                            p,
                            crate::extensions::cache::MAPPING_TTL,
                        );
                    }
                    stage.store(1, Ordering::Release);
                    let permit = self
                        .scheduler
                        .acquire_for(Some(provider_id), priority, cancel.clone())
                        .await?;
                    let remaining = deadline.saturating_duration_since(Instant::now());
                    if remaining.is_zero() {
                        latency::add(Metric::TimeoutScheduler, 1);
                        latency::set_outcome("timeout-scheduler");
                        return Err(ExtensionError::Timeout {
                            detail: "Episode lookup timed out waiting for worker (stage=scheduler-queue)".to_owned(),
                        });
                    }
                    if cancel.is_cancelled() {
                        latency::add(Metric::CancelledCount, 1);
                        latency::set_outcome("cancelled");
                        return Err(ExtensionError::Cancelled {
                            detail: "Episode lookup cancelled before execution".to_owned(),
                        });
                    }
                    stage.store(2, Ordering::Release);
                    let prev_state = self
                        .lifecycle_states
                        .lock()
                        .unwrap_or_else(|e| e.into_inner())
                        .get(provider_id)
                        .copied()
                        .unwrap_or(ExtensionLifecycleState::Registered);
                    if prev_state == ExtensionLifecycleState::Registered {
                        self.set_lifecycle_state(provider_id, ExtensionLifecycleState::Initializing);
                    }
                    let load_res = load_provider_episodes(
                        &provider,
                        &query,
                        &self.ensure_runtime(),
                        &self.cache,
                        &permit,
                        cancel,
                        remaining,
                        force_refresh && pinned.is_none(),
                    )
                    .await;
                    match &load_res {
                        Ok(_) => {
                            latency::set_outcome("ok");
                            self.set_lifecycle_state(provider_id, ExtensionLifecycleState::Ready);
                        }
                        Err(
                            ExtensionError::InitFailed { .. }
                            | ExtensionError::IncompatibleSdk { .. }
                            | ExtensionError::InvalidManifest { .. }
                            | ExtensionError::MemoryLimit { .. }
                            | ExtensionError::IntegrityMismatch { .. },
                        ) => {
                            latency::add(Metric::ProviderFailure, 1);
                            latency::set_outcome("init-failed");
                            self.set_lifecycle_state(provider_id, ExtensionLifecycleState::Failed);
                        }
                        Err(ExtensionError::Cancelled { .. }) => {
                            latency::add(Metric::CancelledCount, 1);
                            latency::set_outcome("cancelled");
                            if prev_state == ExtensionLifecycleState::Registered {
                                self.set_lifecycle_state(
                                    provider_id,
                                    ExtensionLifecycleState::Registered,
                                );
                            }
                        }
                        Err(ExtensionError::Timeout { .. }) => {
                            latency::set_outcome("timeout-runtime");
                            if prev_state == ExtensionLifecycleState::Registered {
                                self.set_lifecycle_state(
                                    provider_id,
                                    ExtensionLifecycleState::Registered,
                                );
                            }
                        }
                        Err(ExtensionError::NetworkTimeout { .. }) => {
                            latency::set_outcome("timeout-upstream");
                            if prev_state == ExtensionLifecycleState::Registered {
                                self.set_lifecycle_state(
                                    provider_id,
                                    ExtensionLifecycleState::Registered,
                                );
                            }
                        }
                        Err(_) => {
                            latency::add(Metric::ProviderFailure, 1);
                            latency::set_outcome("error");
                            if prev_state == ExtensionLifecycleState::Registered {
                                self.set_lifecycle_state(
                                    provider_id,
                                    ExtensionLifecycleState::Registered,
                                );
                            }
                        }
                    }
                    load_res?
                };
                let reference = self
                    .cache
                    .remember_episode_reference(&provider, &query, &matched, &episodes);
                Ok((
                    matched,
                    ExtensionEpisodeCatalog {
                        episodes,
                        reference,
                    },
                ))
            }),
        )
        .await
        .unwrap_or_else(|_| {
            let (origin, metric) = match stage.load(Ordering::Acquire) {
                0 => ("snapshot", Metric::TimeoutRuntime),
                1 => ("scheduler-queue", Metric::TimeoutScheduler),
                _ => ("provider-exec", Metric::TimeoutRuntime),
            };
            latency::add(metric, 1);
            latency::set_outcome(match origin {
                "scheduler-queue" => "timeout-scheduler",
                _ => "timeout-runtime",
            });
            Err(ExtensionError::Timeout {
                detail: format!("Episode lookup exceeded its deadline (stage={origin})"),
            })
        })
    }

    pub async fn discover_sources(
        &self,
        request_key: &str,
        preferred_provider_id: Option<String>,
        query: AnimeQuery,
        episode_number: u32,
        preferences: StreamPreferences,
        priority: TaskPriority,
    ) -> Result<DiscoveryResult, ExtensionError> {
        self.discover_sources_reporting(
            request_key,
            preferred_provider_id,
            query,
            episode_number,
            preferences,
            priority,
            None,
            false,
            None,
            None,
        )
        .await
    }

    #[allow(clippy::too_many_arguments)]
    pub async fn discover_sources_reporting(
        &self,
        request_key: &str,
        preferred_provider_id: Option<String>,
        query: AnimeQuery,
        episode_number: u32,
        preferences: StreamPreferences,
        priority: TaskPriority,
        required_episode_id: Option<String>,
        force_refresh: bool,
        episode_hint: Option<EpisodeLookupHint>,
        report: Option<&(dyn Fn(crate::extensions::types::DiscoveryUpdate) + Send + Sync)>,
    ) -> Result<DiscoveryResult, ExtensionError> {
        let cancel = self.register_cancel(request_key);
        let _registration = DiscoveryCancellation {
            requests: &self.active_cancels,
            key: request_key,
            handle: cancel.clone(),
        };
        let providers = self.load_enabled_providers(None)?;
        let runtime = self.ensure_runtime();
        Ok(self
            .cache
            .track_generation(discover_sources_progressive(
                providers,
                preferred_provider_id.as_deref(),
                query,
                episode_number,
                required_episode_id.as_deref(),
                episode_hint.as_ref(),
                force_refresh,
                preferences,
                runtime,
                Arc::clone(&self.cache),
                Arc::clone(&self.network),
                Arc::clone(&self.scheduler),
                priority,
                cancel,
                DEFAULT_EXEC_TIMEOUT,
                self.allow_loopback_tests,
                request_key
                    .strip_prefix("startup/")
                    .and_then(|tail| tail.split('/').next())
                    .and_then(|id| id.parse().ok())
                    .unwrap_or(0),
                report,
            ))
            .await)
    }

    pub async fn refresh_stream(
        &self,
        provider_id: &str,
        source: PlaybackSource,
    ) -> Result<PlaybackSource, ExtensionError> {
        let providers = self.load_enabled_providers(Some(provider_id))?;
        let provider =
            providers
                .into_iter()
                .next()
                .ok_or_else(|| ExtensionError::ProviderUnavailable {
                    detail: format!("Extension '{provider_id}' is not enabled"),
                })?;
        if !provider.manifest.capabilities.refresh_stream {
            return Err(ExtensionError::ExpiredStream {
                detail: "Provider does not support refreshing expired streams".to_owned(),
            });
        }
        let cancel = CancelHandle::new();
        let permit = self
            .scheduler
            .acquire_for(Some(provider_id), TaskPriority::Critical, cancel.clone())
            .await?;
        let runtime = self.ensure_runtime();
        let arg = serde_json::to_string(&source).unwrap_or_else(|_| "{}".to_owned());
        let (raw, _) = runtime
            .call_json(
                &permit,
                provider.manifest.clone(),
                provider.script.clone(),
                provider.settings_json.clone(),
                "refreshStream",
                arg,
                None,
                Duration::from_secs(10),
                cancel.clone(),
            )
            .await?;
        let wrapped = format!("[{raw}]");
        let list = crate::extensions::discovery::validate_and_filter_sources(
            &provider.manifest.id,
            &provider.manifest.name,
            &wrapped,
            source.audio,
            self.allow_loopback_tests,
        )?;
        list.into_iter()
            .next()
            .ok_or_else(|| ExtensionError::ExpiredStream {
                detail: "Refreshed stream did not pass native playback validation".to_owned(),
            })
    }

    pub async fn run_benchmark_probe(
        &self,
        manifest: ExtensionManifest,
        script: String,
        query: AnimeQuery,
        episode_number: u32,
        preferences: StreamPreferences,
    ) -> Result<RuntimeTestStats, ExtensionError> {
        let runtime = self.ensure_runtime();
        let provider = EnabledExtension {
            manifest,
            script: script.into(),
            settings_json: "{}".to_owned(),
            priority: 0,
        };
        // Cold call warms context & caches.
        let (_, sources, _) = resolve_single_provider_streams(
            &provider,
            &query,
            episode_number,
            None,
            false,
            &preferences,
            &runtime,
            &self.cache,
            None,
            &self.network,
            &self.scheduler,
            TaskPriority::High,
            CancelHandle::new(),
            DEFAULT_EXEC_TIMEOUT,
            self.allow_loopback_tests,
        )
        .await?;
        let cancel = CancelHandle::new();
        let permit = self
            .scheduler
            .acquire_for(
                Some(&provider.manifest.id),
                TaskPriority::High,
                cancel.clone(),
            )
            .await?;
        let warm_start = Instant::now();
        let _ = runtime
            .call_json(
                &permit,
                provider.manifest.clone(),
                provider.script.clone(),
                provider.settings_json.clone(),
                "searchAnime",
                serde_json::to_string(&query.title).unwrap_or_default(),
                None,
                DEFAULT_EXEC_TIMEOUT,
                cancel,
            )
            .await?;
        let warm_init_us = warm_start.elapsed().as_micros() as u64;
        drop(permit);

        let cache_start = Instant::now();
        let _ = resolve_single_provider_streams(
            &provider,
            &query,
            episode_number,
            None,
            false,
            &preferences,
            &runtime,
            &self.cache,
            None,
            &self.network,
            &self.scheduler,
            TaskPriority::Critical,
            CancelHandle::new(),
            DEFAULT_EXEC_TIMEOUT,
            self.allow_loopback_tests,
        )
        .await?;
        let cached_episode_us = cache_start.elapsed().as_micros() as u64;

        Ok(RuntimeTestStats {
            warm_init_us,
            cached_episode_us,
            source_count: sources.len() as u32,
        })
    }

    pub fn pin_match(
        &self,
        provider_id: &str,
        anilist_id: u32,
        season: Option<u32>,
        mut matched: AnimeMatch,
    ) -> Result<(), ExtensionError> {
        if anilist_id == 0 || matched.provider_anime_id.trim().is_empty() {
            return Err(ExtensionError::InvalidManifest {
                detail: "Valid anilist_id and provider_anime_id are required to pin a match"
                    .to_owned(),
            });
        }
        matched.provider_id = provider_id.to_owned();
        matched.anilist_id = Some(anilist_id);
        matched.is_pinned = true;
        matched.confidence = Some(MatchConfidence::Verified);
        let key = pin_key(provider_id, anilist_id, season);
        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        guard.pinned_matches.insert(key, matched);
        self.persist_state_locked(&guard)?;
        drop(guard);
        self.cache.invalidate_episode_references(provider_id, Some(anilist_id));
        self.cache.invalidate_extension(provider_id);
        Ok(())
    }

    pub fn clear_match_pin(
        &self,
        provider_id: &str,
        anilist_id: u32,
        season: Option<u32>,
    ) -> Result<(), ExtensionError> {
        let key = pin_key(provider_id, anilist_id, season);
        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        guard.pinned_matches.remove(&key);
        self.persist_state_locked(&guard)?;
        drop(guard);
        self.cache.invalidate_episode_references(provider_id, Some(anilist_id));
        self.cache.invalidate_extension(provider_id);
        Ok(())
    }

    pub fn get_pinned_match(
        &self,
        provider_id: &str,
        anilist_id: u32,
        season: Option<u32>,
    ) -> Option<AnimeMatch> {
        if anilist_id == 0 {
            return None;
        }
        let key = pin_key(provider_id, anilist_id, season);
        self.state
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .pinned_matches
            .get(&key)
            .cloned()
    }

    pub async fn search_candidates(
        &self,
        provider_id: &str,
        query: AnimeQuery,
        priority: TaskPriority,
    ) -> Result<Vec<AnimeMatchCandidate>, ExtensionError> {
        let provider = self
            .load_enabled_providers(Some(provider_id))?
            .into_iter()
            .next()
            .ok_or_else(|| ExtensionError::ProviderUnavailable {
                detail: format!("Extension '{provider_id}' is not enabled or trusted"),
            })?;
        let cancel = CancelHandle::new();
        let permit = self
            .scheduler
            .acquire_for(Some(provider_id), priority, cancel.clone())
            .await?;
        let runtime = self.ensure_runtime();
        let queries = build_bounded_search_queries(&query, 3);
        let mut seen_ids = std::collections::HashSet::new();
        let mut candidates = Vec::new();
        for q_text in queries {
            if cancel.is_cancelled() {
                break;
            }
            let arg = serde_json::to_string(&q_text).unwrap_or_else(|_| "\"\"".to_owned());
            let Ok((raw, _)) = runtime
                .call_json(
                    &permit,
                    provider.manifest.clone(),
                    provider.script.clone(),
                    provider.settings_json.clone(),
                    "searchAnime",
                    arg,
                    None,
                    Duration::from_secs(8),
                    cancel.clone(),
                )
                .await
            else {
                continue;
            };
            let _parse = latency::span(Metric::Parse);
            let parsed: Vec<AnimeMatch> = serde_json::from_str(&raw).unwrap_or_default();
            for mut matched in parsed {
                if !seen_ids.insert(matched.provider_anime_id.clone()) {
                    continue;
                }
                matched.provider_id = provider.manifest.id.clone();
                let scored = evaluate_candidate(&query, &matched);
                matched.confidence = Some(scored.confidence);
                candidates.push(AnimeMatchCandidate {
                    matched,
                    confidence: scored.confidence,
                    score: scored.score,
                    reason: scored.reason,
                });
            }
            if candidates.iter().any(|c| {
                matches!(
                    c.confidence,
                    MatchConfidence::Verified | MatchConfidence::High
                )
            }) {
                break;
            }
        }
        candidates.sort_by(|a, b| {
            b.score
                .partial_cmp(&a.score)
                .unwrap_or(std::cmp::Ordering::Equal)
        });
        candidates.truncate(20);
        Ok(candidates)
    }

    pub fn provider_roster(&self) -> EpisodeProviderRoster {
        let guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        let registry_generation = self.provider_generation.load(Ordering::Acquire);
        let mut enabled: Vec<&InstalledExtensionRecord> = guard
            .installed
            .values()
            .filter(|rec| rec.enabled && rec.trust_state == ExtensionTrustState::Trusted)
            .collect();
        enabled.sort_by(|a, b| {
            a.priority
                .cmp(&b.priority)
                .then_with(|| a.manifest.id.cmp(&b.manifest.id))
        });
        let fp_payload: Vec<(&str, &str, &str, &str)> = enabled
            .iter()
            .map(|r| {
                (
                    r.manifest.id.as_str(),
                    r.manifest.version.as_str(),
                    r.manifest.sha256.as_str(),
                    r.settings_json.as_str(),
                )
            })
            .collect();
        let cache_fingerprint = sha256_hex(
            &serde_json::to_vec(&fp_payload).unwrap_or_default(),
        );
        let providers = enabled
            .into_iter()
            .map(|r| EpisodeProviderSummary {
                id: r.manifest.id.clone(),
                name: r.manifest.name.clone(),
            })
            .collect();
        EpisodeProviderRoster {
            registry_generation,
            providers,
            cache_fingerprint,
        }
    }

    pub fn get_cached_episode_snapshot_memory(
        &self,
        anilist_id: u32,
        preferred_provider_id: Option<String>,
    ) -> Option<EpisodeDiscoverySnapshot> {
        if anilist_id == 0 {
            return None;
        }
        let key = (anilist_id, preferred_provider_id);
        let now = Instant::now();
        self.availability_cache
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .get_display(&key, now)
            .map(|(snap, _)| snap)
    }

    pub fn get_cached_episode_snapshot(
        &self,
        anilist_id: u32,
        preferred_provider_id: Option<String>,
        season: Option<u32>,
        duration_minutes: Option<u32>,
        allow_stale: bool,
    ) -> Option<EpisodeDiscoverySnapshot> {
        if anilist_id == 0 {
            return None;
        }
        let key = (anilist_id, preferred_provider_id.clone());
        let now = Instant::now();
        {
            let mut mem = self
                .availability_cache
                .lock()
                .unwrap_or_else(|e| e.into_inner());
            if let Some((snap, freshness)) = mem.get_display(&key, now)
                && (allow_stale || freshness == EpisodeCacheFreshness::Fresh || !snap.episodes.is_empty())
            {
                return Some(snap);
            }
        }
        let providers = self.load_enabled_providers(None).ok()?;
        if providers.is_empty() {
            return None;
        }
        let ranked = rank_providers(
            providers,
            preferred_provider_id.as_deref(),
            None,
            &self.network,
        );
        let all_ids: Vec<String> = ranked.iter().map(|p| p.manifest.id.clone()).collect();
        let all_names: Vec<String> = ranked.iter().map(|p| p.manifest.name.clone()).collect();
        let probe_query = AnimeQuery {
            anilist_id: Some(anilist_id),
            title: String::new(),
            title_hints: Vec::new(),
            season,
            format: None,
            release_year: None,
        };
        let op_gen = self.availability_generation.load(Ordering::Acquire);
        for provider in &ranked {
            if let Some((matched, episodes, freshness)) =
                cached_provider_episodes_with_freshness(
                    provider,
                    &probe_query,
                    &self.cache,
                    allow_stale,
                )
                && !episodes.is_empty()
            {
                let reference =
                    self.cache
                        .remember_episode_reference(provider, &probe_query, &matched, &episodes);
                let items = map_discovered_episodes(
                    anilist_id,
                    &matched.title,
                    matched.format.as_deref(),
                    duration_minutes,
                    &provider.manifest.id,
                    &provider.manifest.name,
                    &episodes,
                    reference,
                );
                if !items.is_empty() {
                    let is_single = is_movie_or_single_format(matched.format.as_deref(), None);
                    return Some(EpisodeDiscoverySnapshot {
                        request_key: String::new(),
                        operation_generation: op_gen,
                        status: EpisodeAvailabilityStatus::Available,
                        status_message: format!(
                            "{} episode(s) ready via {}",
                            items.len(),
                            provider.manifest.name
                        ),
                        anime_match: Some(matched),
                        episodes: items,
                        is_movie_or_single: is_single,
                        active_provider_id: Some(provider.manifest.id.clone()),
                        active_provider_name: Some(provider.manifest.name.clone()),
                        has_enabled_extensions: true,
                        available_provider_ids: all_ids,
                        available_provider_names: all_names,
                        cache_freshness: match freshness {
                            CacheFreshness::Fresh => EpisodeCacheFreshness::Fresh,
                            CacheFreshness::Stale => EpisodeCacheFreshness::Stale,
                        },
                        is_initializing: false,
                        error_title: None,
                        error_kind: None,
                        can_retry: false,
                        open_extensions_settings: false,
                        provider_outcomes: Vec::new(),
                        cancelled: false,
                        first_catalog_ms: Some(0),
                        total_ms: 0,
                    });
                }
            }
        }
        None
    }

    pub fn promote_episode_discovery(&self, request_key: &str) {
        let op = {
            let ops = self
                .active_episode_ops
                .lock()
                .unwrap_or_else(|e| e.into_inner());
            ops.values()
                .find(|op| op.request_key == request_key)
                .cloned()
        };
        if let Some(op) = op {
            let _ = op.expand_tx.send(true);
            latency::add(Metric::SpeculativePromoted, 1);
            self.promote_request(&op.request_key);
        } else {
            self.promote_request(request_key);
        }
    }

    pub async fn discover_episodes(
        &self,
        request: EpisodeDiscoveryRequest,
    ) -> Result<EpisodeDiscoverySnapshot, ExtensionError> {
        if request.priority != TaskPriority::Low && !request.speculative {
            self.promote_warmup();
        }
        let anilist_id = request.query.anilist_id.unwrap_or(0);
        let key: AvailabilityKey = (anilist_id, request.preferred_provider_id.clone());
        let op_gen = self.availability_generation.load(Ordering::Acquire);

        if !request.force_refresh && anilist_id > 0 {
            let mut mem = self
                .availability_cache
                .lock()
                .unwrap_or_else(|e| e.into_inner());
            if let Some(cached) = mem.get_fresh(&key, Instant::now()) {
                return Ok(cached);
            }
        }

        // Coalesce equivalent in-flight lookups and promote/expand speculative runs when foreground joins.
        let join_op = if anilist_id > 0 {
            let mut ops = self
                .active_episode_ops
                .lock()
                .unwrap_or_else(|e| e.into_inner());
            if let Some(existing) = ops.get(&key) {
                if !request.force_refresh || existing.force_refresh {
                    let cloned = Arc::clone(existing);
                    if !request.speculative && cloned.speculative {
                        let _ = cloned.expand_tx.send(true);
                        self.promote_request(&cloned.request_key);
                    }
                    Some(cloned)
                } else {
                    if let Some(superseded) = ops.remove(&key) {
                        superseded.cancel.cancel();
                        self.cancel_request(&superseded.request_key);
                    }
                    None
                }
            } else {
                None
            }
        } else {
            None
        };

        if let Some(op) = join_op {
            let mut done_rx = op.done_rx.clone();
            loop {
                if let Some(snap) = done_rx.borrow().clone() {
                    return Ok(snap);
                }
                if done_rx.changed().await.is_err() {
                    return Err(ExtensionError::Cancelled {
                        detail: "Coalesced episode lookup was cancelled".to_owned(),
                    });
                }
            }
        }

        let providers = self.load_enabled_providers(None)?;
        let deadline = Instant::now() + EPISODE_LOOKUP_BUDGET;
        let op_cancel = self.register_cancel(&request.request_key);
        let (expand_tx, expand_rx) = tokio::sync::watch::channel(!request.speculative);
        let (done_tx, done_rx) = tokio::sync::watch::channel(None);
        let op = Arc::new(ActiveEpisodeOp {
            request_key: request.request_key.clone(),
            speculative: request.speculative,
            force_refresh: request.force_refresh,
            cancel: op_cancel.clone(),
            expand_tx,
            done_rx,
        });
        if anilist_id > 0 {
            self.active_episode_ops
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .insert(key.clone(), Arc::clone(&op));
        }

        let pinned_matches = if anilist_id > 0 {
            let guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
            providers
                .iter()
                .filter_map(|p| {
                    let pk = pin_key(&p.manifest.id, anilist_id, request.query.season);
                    guard
                        .pinned_matches
                        .get(&pk)
                        .cloned()
                        .map(|m| (p.manifest.id.clone(), m))
                })
                .collect()
        } else {
            HashMap::new()
        };

        let request_key_for_cleanup = request.request_key.clone();
        let force_refresh = request.force_refresh;
        let speculative = request.speculative;
        let runtime = self.ensure_runtime();
        let snapshot = self
            .cache
            .track_generation(discover_episodes_concurrently(
                request,
                providers,
                op_gen,
                deadline,
                runtime,
                Arc::clone(&self.cache),
                Arc::clone(&self.network),
                Arc::clone(&self.scheduler),
                op_cancel.clone(),
                Some(expand_rx),
                pinned_matches,
                |per_key, handle| {
                    self.active_cancels
                        .lock()
                        .unwrap_or_else(|e| e.into_inner())
                        .insert(per_key.to_owned(), handle);
                },
                |per_key| {
                    self.active_cancels
                        .lock()
                        .unwrap_or_else(|e| e.into_inner())
                        .remove(per_key);
                },
                |provider_id| {
                    self.set_lifecycle_state(provider_id, ExtensionLifecycleState::Ready);
                },
                |provider_id, err| {
                    if matches!(
                        err,
                        ExtensionError::InitFailed { .. }
                            | ExtensionError::IncompatibleSdk { .. }
                            | ExtensionError::InvalidManifest { .. }
                            | ExtensionError::MemoryLimit { .. }
                            | ExtensionError::IntegrityMismatch { .. }
                    ) {
                        latency::add(Metric::ProviderFailure, 1);
                        self.set_lifecycle_state(provider_id, ExtensionLifecycleState::Failed);
                    }
                },
            ))
            .await;

        // Clean up active registration and cancel handle.
        {
            let mut ops = self
                .active_episode_ops
                .lock()
                .unwrap_or_else(|e| e.into_inner());
            if ops
                .get(&key)
                .is_some_and(|current| Arc::ptr_eq(current, &op))
            {
                ops.remove(&key);
            }
        }
        {
            let mut cancels = self
                .active_cancels
                .lock()
                .unwrap_or_else(|e| e.into_inner());
            if cancels
                .get(&request_key_for_cleanup)
                .is_some_and(|h| h.is_same_request(&op_cancel))
            {
                cancels.remove(&request_key_for_cleanup);
            }
        }

        let current_gen = self.availability_generation.load(Ordering::Acquire);
        let cacheable = !snapshot.cancelled
            && snapshot.status != EpisodeAvailabilityStatus::RetryableError
            && !snapshot.is_initializing
            && snapshot.has_enabled_extensions
            && snapshot.error_kind.is_none()
            && !(speculative && snapshot.episodes.is_empty())
            && current_gen == op_gen;
        if cacheable && anilist_id > 0 {
            self.availability_cache
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .insert(key, snapshot.clone(), Instant::now());
        } else if force_refresh && cacheable && anilist_id > 0 {
            self.availability_cache
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .remove(&key);
        }

        let _ = done_tx.send(Some(snapshot.clone()));
        Ok(snapshot)
    }

    pub fn clear_cache(&self) {
        self.invalidate_episode_availability();
        self.cache.clear_all();
    }

    pub fn storage(&self) -> &ExtensionStorage {
        &self.storage
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::extensions::security::sha256_hex;

    fn test_manifest(id: &str, script: &str) -> ExtensionManifest {
        ExtensionManifest {
            schema_version: 1,
            id: id.to_owned(),
            name: format!("Test {id}"),
            description: "desc".to_owned(),
            author: "tester".to_owned(),
            version: "1.0.0".to_owned(),
            sdk_version: STILL_SDK_VERSION.to_owned(),
            entry_point: "index.js".to_owned(),
            icon: None,
            language: "en".to_owned(),
            capabilities: Default::default(),
            network_permissions: NetworkPermissions::default(),
            sha256: sha256_hex(script.as_bytes()),
            signature: None,
            publisher_id: None,
            settings: vec![],
            nsfw: false,
        }
    }

    #[test]
    fn duplicate_request_key_registration_cancels_previous_handle() {
        let mgr = ExtensionManager::new(true).unwrap();
        let first = mgr.register_cancel("same-key");
        assert!(!first.is_cancelled());
        let second = mgr.register_cancel("same-key");
        assert!(first.is_cancelled());
        assert!(!second.is_cancelled());
        mgr.cancel_request("same-key");
        assert!(second.is_cancelled());
    }

    #[test]
    fn atomic_reorder_and_state_snapshot_stay_coherent() {
        let base = std::env::temp_dir().join(format!("still-ext-mgr-{}", std::process::id()));
        let _ = fs::remove_dir_all(&base);
        let mgr = ExtensionManager::new(true).unwrap();
        mgr.configure_dirs(base.join("storage"), base.join("cache"))
            .unwrap();
        let script = "export function searchAnime() { return []; }";
        mgr.install_extension_bytes(
            test_manifest("ext.alpha", script),
            script.as_bytes(),
            None,
            ExtensionTrustState::Trusted,
            None,
            false,
        )
        .unwrap();
        mgr.install_extension_bytes(
            test_manifest("ext.beta", script),
            script.as_bytes(),
            None,
            ExtensionTrustState::Trusted,
            None,
            false,
        )
        .unwrap();
        mgr.install_extension_bytes(
            test_manifest("ext.gamma", script),
            script.as_bytes(),
            None,
            ExtensionTrustState::Trusted,
            None,
            false,
        )
        .unwrap();

        let gen_before = mgr.registry_generation();
        mgr.reorder_extension_priorities(&["ext.gamma".to_owned(), "ext.alpha".to_owned()])
            .unwrap();
        let gen_after = mgr.registry_generation();
        // Exactly one snapshot invalidation per atomic reorder.
        assert_eq!(gen_after, gen_before + 1);

        let snap = mgr.state_snapshot();
        assert_eq!(snap.sdk_version, STILL_SDK_VERSION);
        assert_eq!(snap.registry_generation, gen_after);
        let ids: Vec<&str> = snap
            .installed
            .iter()
            .map(|r| r.manifest.id.as_str())
            .collect();
        assert_eq!(ids, vec!["ext.gamma", "ext.alpha", "ext.beta"]);
        assert!(
            mgr.reorder_extension_priorities(&["ext.missing".to_owned()])
                .is_err()
        );
        // Failed reorder must not alter existing order or bump generation.
        assert_eq!(mgr.registry_generation(), gen_after);
        let _ = fs::remove_dir_all(&base);
    }
}
