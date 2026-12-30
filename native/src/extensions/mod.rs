pub mod cache;
pub mod discovery;
pub mod latency;
pub mod manager;
pub mod manifest;
pub mod matching;
pub mod network_bridge;
pub mod runtime;
pub mod scheduler;
pub mod security;
pub mod storage;
pub mod types;
pub mod zangetsu;

pub use types::*;

use manager::ExtensionManager;
use std::path::PathBuf;
use std::sync::OnceLock;

static MANAGER: OnceLock<Result<ExtensionManager, ExtensionError>> = OnceLock::new();

fn manager() -> Result<&'static ExtensionManager, ExtensionError> {
    MANAGER
        .get_or_init(|| ExtensionManager::new(false))
        .as_ref()
        .map_err(Clone::clone)
}

#[uniffi::export]
pub fn extension_sdk_version() -> String {
    STILL_SDK_VERSION.to_owned()
}

#[uniffi::export]
pub fn configure_extensions(storage_dir: String, cache_dir: String) -> Result<(), ExtensionError> {
    manager()?.configure_dirs(PathBuf::from(storage_dir), PathBuf::from(cache_dir))
}

#[uniffi::export]
pub fn configure_extension_device(config: ExtensionDeviceConfig) {
    if let Ok(m) = manager() {
        m.configure_device(config);
    }
}

#[uniffi::export]
pub fn set_extension_active_playback(active: bool) {
    if let Ok(m) = manager() {
        m.set_active_playback(active);
    }
}

#[uniffi::export]
pub fn notify_extension_memory_pressure(level: u32) {
    if let Ok(m) = manager() {
        m.on_memory_pressure(level);
    }
}

#[uniffi::export(async_runtime = "tokio")]
pub async fn warm_up_extension_provider(trace_id: u64) -> Result<bool, ExtensionError> {
    latency::measure(trace_id, "startupWarmup", manager()?.warm_up_provider()).await
}

#[uniffi::export]
pub fn promote_extension_warmup() {
    if let Ok(m) = manager() {
        m.promote_warmup();
    }
}

#[uniffi::export]
pub fn set_extension_thermal_severe(severe: bool) {
    if let Ok(m) = manager() {
        m.set_thermal_severe(severe);
    }
}

#[uniffi::export]
pub fn get_extension_pool_stats() -> RuntimePoolStats {
    manager()
        .map(|m| m.pool_stats())
        .unwrap_or(RuntimePoolStats {
            max_workers: 1,
            effective_workers: 1,
            active_workers: 0,
            warm_runtimes: 0,
            queued_tasks: 0,
            active_playback_throttled: false,
            memory_pressure_level: 0,
        })
}

#[uniffi::export]
pub fn list_extension_repositories() -> Vec<RepositoryRecord> {
    manager().map(|m| m.list_repositories()).unwrap_or_default()
}

#[uniffi::export]
pub fn list_installed_extensions() -> Vec<InstalledExtensionRecord> {
    manager().map(|m| m.list_installed()).unwrap_or_default()
}

#[uniffi::export]
pub fn list_available_extensions() -> Vec<ExtensionManifest> {
    manager().map(|m| m.list_available()).unwrap_or_default()
}

#[uniffi::export(async_runtime = "tokio")]
pub async fn add_extension_repository(
    repo_url: String,
    trusted: bool,
) -> Result<RepositoryRecord, ExtensionError> {
    manager()?.add_repository(repo_url, trusted).await
}

#[uniffi::export]
pub fn add_extension_repository_json(
    repo_url: String,
    manifest_json: String,
    trusted: bool,
) -> Result<RepositoryRecord, ExtensionError> {
    manager()?.add_repository_from_json(repo_url, &manifest_json, trusted)
}

#[uniffi::export(async_runtime = "tokio")]
pub async fn refresh_extension_repository(
    repo_id: String,
) -> Result<RepositoryRecord, ExtensionError> {
    manager()?.refresh_repository(repo_id).await
}

#[uniffi::export]
pub fn set_extension_repository_trust(
    repo_id: String,
    trust_state: ExtensionTrustState,
) -> Result<(), ExtensionError> {
    manager()?.set_repository_trust(&repo_id, trust_state)
}

#[uniffi::export]
pub fn remove_extension_repository(repo_id: String) -> Result<(), ExtensionError> {
    manager()?.remove_repository(&repo_id)
}

#[uniffi::export(async_runtime = "tokio")]
pub async fn install_extension_from_repository(
    repo_id: String,
    extension_id: String,
) -> Result<InstalledExtensionRecord, ExtensionError> {
    manager()?
        .install_from_repository(&repo_id, &extension_id)
        .await
}

#[uniffi::export]
pub fn install_extension_local(
    manifest_json: String,
    script_source: String,
    trusted: bool,
) -> Result<InstalledExtensionRecord, ExtensionError> {
    let manifest = manifest::parse_and_validate_extension_manifest(&manifest_json)?;
    let trust = if trusted {
        ExtensionTrustState::Trusted
    } else {
        ExtensionTrustState::Unverified
    };
    manager()?.install_extension_bytes(manifest, script_source.as_bytes(), None, trust, None, false)
}

#[uniffi::export]
pub fn rollback_installed_extension(
    extension_id: String,
) -> Result<InstalledExtensionRecord, ExtensionError> {
    manager()?.rollback_extension(&extension_id)
}

#[uniffi::export]
pub fn remove_installed_extension(extension_id: String) -> Result<(), ExtensionError> {
    manager()?.remove_extension(&extension_id)
}

#[uniffi::export]
pub fn set_installed_extension_enabled(
    extension_id: String,
    enabled: bool,
) -> Result<(), ExtensionError> {
    manager()?.set_extension_enabled(&extension_id, enabled)
}

#[uniffi::export]
pub fn get_extension_state_snapshot() -> Result<ExtensionStateSnapshot, ExtensionError> {
    Ok(manager()?.state_snapshot())
}

#[uniffi::export]
pub fn reorder_extension_priorities(ordered_ids: Vec<String>) -> Result<(), ExtensionError> {
    manager()?.reorder_extension_priorities(&ordered_ids)
}

#[uniffi::export]
pub fn set_installed_extension_priority(
    extension_id: String,
    priority: i32,
) -> Result<(), ExtensionError> {
    manager()?.set_extension_priority(&extension_id, priority)
}

#[uniffi::export]
pub fn set_installed_extension_settings(
    extension_id: String,
    settings_json: String,
) -> Result<(), ExtensionError> {
    manager()?.set_extension_settings(&extension_id, &settings_json)
}

#[uniffi::export]
pub fn get_extension_health(provider_id: String) -> ExtensionHealthSnapshot {
    manager()
        .map(|m| m.health_snapshot(&provider_id))
        .unwrap_or(ExtensionHealthSnapshot {
            provider_id,
            status: ProviderHealthStatus::Healthy,
            consecutive_failures: 0,
            cooldown_remaining_secs: 0,
            last_error: None,
            last_latency_ms: None,
        })
}

#[uniffi::export(async_runtime = "tokio")]
pub async fn get_extension_episodes(
    provider_id: String,
    query: AnimeQuery,
    priority: TaskPriority,
    force_refresh: bool,
    trace_id: u64,
    request_key: Option<String>,
) -> Result<ExtensionEpisodeCatalog, ExtensionError> {
    let work = manager()?.get_episode_catalog(
        &provider_id,
        query,
        priority,
        force_refresh,
        request_key.as_deref(),
    );
    latency::measure(trace_id, "episodes", work)
        .await
        .map(|(_, catalog)| catalog)
}

#[uniffi::export]
pub fn extension_startup_diagnostics() -> String {
    latency::report()
}

#[uniffi::export(async_runtime = "tokio")]
pub async fn discover_extension_sources(
    request_key: String,
    preferred_provider_id: Option<String>,
    query: AnimeQuery,
    episode_number: u32,
    preferences: StreamPreferences,
    priority: TaskPriority,
) -> Result<DiscoveryResult, ExtensionError> {
    manager()?
        .discover_sources(
            &request_key,
            preferred_provider_id,
            query,
            episode_number,
            preferences,
            priority,
        )
        .await
}

#[uniffi::export(callback_interface)]
pub trait ExtensionDiscoveryListener: Send + Sync {
    fn on_provider_result(&self, update: DiscoveryUpdate);
}

#[uniffi::export(async_runtime = "tokio")]
pub async fn discover_extension_sources_progressively(
    request: ProgressiveDiscoveryRequest,
    listener: Box<dyn ExtensionDiscoveryListener>,
) -> Result<DiscoveryResult, ExtensionError> {
    let report = |update| listener.on_provider_result(update);
    manager()?
        .discover_sources_reporting(
            &request.request_key,
            request.preferred_provider_id,
            request.query,
            request.episode_number,
            request.preferences,
            request.priority,
            request.required_episode_id,
            request.force_refresh,
            request.episode_hint,
            Some(&report),
        )
        .await
}

#[uniffi::export]
pub fn promote_extension_request(request_key: String) {
    if let Ok(m) = manager() {
        m.promote_request(&request_key);
    }
}

#[uniffi::export]
pub fn cancel_extension_request(request_key: String) {
    if let Ok(m) = manager() {
        m.cancel_request(&request_key);
    }
}

#[uniffi::export(async_runtime = "tokio")]
pub async fn refresh_extension_stream(
    provider_id: String,
    source: PlaybackSource,
) -> Result<PlaybackSource, ExtensionError> {
    manager()?.refresh_stream(&provider_id, source).await
}

#[uniffi::export]
pub fn clear_extension_cache() {
    if let Ok(m) = manager() {
        m.clear_cache();
    }
}

#[uniffi::export]
pub fn compute_extension_sha256(script_source: String) -> String {
    security::sha256_hex(script_source.as_bytes())
}

#[uniffi::export]
pub fn list_available_extension_entries() -> Vec<AvailableExtensionRecord> {
    manager()
        .map(|m| m.list_available_entries())
        .unwrap_or_default()
}

#[uniffi::export]
pub fn get_extension_registry_generation() -> u64 {
    manager().map(|m| m.registry_generation()).unwrap_or(0)
}

#[uniffi::export]
pub fn reset_extension_provider_health(provider_id: String) {
    if let Ok(m) = manager() {
        m.reset_provider_health(&provider_id);
    }
}

#[uniffi::export(async_runtime = "tokio")]
pub async fn search_extension_candidates(
    provider_id: String,
    query: AnimeQuery,
    priority: TaskPriority,
) -> Result<Vec<AnimeMatchCandidate>, ExtensionError> {
    manager()?
        .search_candidates(&provider_id, query, priority)
        .await
}

#[uniffi::export]
pub fn pin_extension_match(
    provider_id: String,
    anilist_id: u32,
    season: Option<u32>,
    matched: AnimeMatch,
) -> Result<(), ExtensionError> {
    manager()?.pin_match(&provider_id, anilist_id, season, matched)
}

#[uniffi::export]
pub fn clear_extension_match_pin(
    provider_id: String,
    anilist_id: u32,
    season: Option<u32>,
) -> Result<(), ExtensionError> {
    manager()?.clear_match_pin(&provider_id, anilist_id, season)
}

#[uniffi::export]
pub fn get_pinned_extension_match(
    provider_id: String,
    anilist_id: u32,
    season: Option<u32>,
) -> Option<AnimeMatch> {
    manager().ok()?.get_pinned_match(&provider_id, anilist_id, season)
}

#[uniffi::export]
pub fn initialize_extension_backend(
    storage_dir: String,
    cache_dir: String,
    device_config: ExtensionDeviceConfig,
) -> RegistryStatusSnapshot {
    match manager() {
        Ok(m) => m.initialize_backend(
            PathBuf::from(storage_dir),
            PathBuf::from(cache_dir),
            device_config,
        ),
        Err(err) => RegistryStatusSnapshot {
            readiness: RegistryReadiness::InitFailed,
            sdk_version: STILL_SDK_VERSION.to_owned(),
            registry_generation: 0,
            availability_generation: 0,
            installed_count: 0,
            enabled_count: 0,
            healthy_enabled_count: 0,
            missing_script_ids: Vec::new(),
            detail: Some(err.to_string()),
        },
    }
}

#[uniffi::export]
pub fn get_extension_registry_status() -> RegistryStatusSnapshot {
    match manager() {
        Ok(m) => m.registry_status(),
        Err(err) => RegistryStatusSnapshot {
            readiness: RegistryReadiness::InitFailed,
            sdk_version: STILL_SDK_VERSION.to_owned(),
            registry_generation: 0,
            availability_generation: 0,
            installed_count: 0,
            enabled_count: 0,
            healthy_enabled_count: 0,
            missing_script_ids: Vec::new(),
            detail: Some(err.to_string()),
        },
    }
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct DiscoveryOperationHandle {
    pub request_key: String,
    pub subscriber_id: u64,
}

#[uniffi::export]
pub fn create_discovery_operation_handle(request_key: String) -> DiscoveryOperationHandle {
    let subscriber_id = manager()
        .map(|m| m.allocate_subscriber_id())
        .unwrap_or(0);
    DiscoveryOperationHandle {
        request_key,
        subscriber_id,
    }
}

#[uniffi::export]
pub fn promote_discovery_operation(handle: DiscoveryOperationHandle) {
    if let Ok(m) = manager() {
        m.promote_discovery_handle(&handle.request_key, handle.subscriber_id);
    }
}

#[uniffi::export]
pub fn cancel_discovery_operation(handle: DiscoveryOperationHandle) {
    if let Ok(m) = manager() {
        m.cancel_discovery_handle(&handle.request_key, handle.subscriber_id);
    }
}

#[uniffi::export]
pub fn get_episode_provider_roster() -> Result<EpisodeProviderRoster, ExtensionError> {
    Ok(manager()?.provider_roster())
}

#[uniffi::export]
pub fn get_extension_availability_generation() -> u64 {
    manager().map(|m| m.availability_generation()).unwrap_or(0)
}

#[uniffi::export]
pub fn invalidate_extension_episode_availability() {
    if let Ok(m) = manager() {
        m.invalidate_episode_availability();
    }
}

#[uniffi::export]
pub fn get_cached_extension_episodes_memory(
    anilist_id: u32,
    preferred_provider_id: Option<String>,
) -> Option<EpisodeDiscoverySnapshot> {
    manager()
        .ok()?
        .get_cached_episode_snapshot_memory(anilist_id, preferred_provider_id)
}

#[uniffi::export]
pub fn get_cached_extension_episodes(
    anilist_id: u32,
    preferred_provider_id: Option<String>,
    season: Option<u32>,
    duration_minutes: Option<u32>,
    allow_stale: bool,
) -> Option<EpisodeDiscoverySnapshot> {
    manager()
        .ok()?
        .get_cached_episode_snapshot(
            anilist_id,
            preferred_provider_id,
            season,
            duration_minutes,
            allow_stale,
        )
}

#[uniffi::export]
pub fn promote_extension_episode_discovery(request_key: String) {
    if let Ok(m) = manager() {
        m.promote_episode_discovery(&request_key);
    }
}

#[uniffi::export(async_runtime = "tokio")]
pub async fn discover_extension_episodes(
    request: EpisodeDiscoveryRequest,
) -> Result<EpisodeDiscoverySnapshot, ExtensionError> {
    let trace_id = request.trace_id;
    let work = manager()?.discover_episodes(request);
    latency::measure(trace_id, "episodes-discovery", work).await
}

