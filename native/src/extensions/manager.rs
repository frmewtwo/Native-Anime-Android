use crate::extensions::cache::{ExtensionCache, unix_ms};
use crate::extensions::discovery::{
    EnabledExtension, discover_sources_progressive, resolve_single_provider_streams,
};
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
use crate::extensions::security::compare_versions;
use crate::extensions::types::{
    AnimeMatch, AnimeQuery, DiscoveryResult, ExtensionDeviceConfig, ExtensionEpisode,
    ExtensionError, ExtensionHealthSnapshot, ExtensionManifest, ExtensionTrustState,
    InstalledExtensionRecord, NetworkPermissions, PlaybackSource, RepositoryManifest,
    RepositoryRecord, RuntimePoolStats, RuntimeTestStats, StreamPreferences, TaskPriority,
};
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::fs;
use std::path::PathBuf;
use std::sync::{Arc, Mutex, RwLock};
use std::time::{Duration, Instant};

const STATE_FILE: &str = "state.json";

#[derive(Clone, Debug, Default, Serialize, Deserialize)]
struct PersistedState {
    repositories: Vec<RepositoryRecord>,
    repo_manifests: HashMap<String, RepositoryManifest>,
    installed: HashMap<String, InstalledExtensionRecord>,
    previous_manifests: HashMap<String, ExtensionManifest>,
}

pub struct ExtensionManager {
    storage_root: RwLock<Option<PathBuf>>,
    state: Mutex<PersistedState>,
    cache: Arc<ExtensionCache>,
    network: Arc<ExtensionNetworkBridge>,
    storage: Arc<ExtensionStorage>,
    scheduler: Arc<PriorityScheduler>,
    runtime: Mutex<Option<Arc<ExtensionRuntimeHost>>>,
    active_cancels: Mutex<HashMap<String, CancelHandle>>,
    allow_loopback_tests: bool,
}

impl ExtensionManager {
    pub fn new(allow_loopback_tests: bool) -> Result<Self, ExtensionError> {
        let network = Arc::new(ExtensionNetworkBridge::new(allow_loopback_tests)?);
        Ok(Self {
            storage_root: RwLock::new(None),
            state: Mutex::new(PersistedState::default()),
            cache: Arc::new(ExtensionCache::default()),
            network,
            storage: Arc::new(ExtensionStorage::default()),
            scheduler: Arc::new(PriorityScheduler::new(2)),
            runtime: Mutex::new(None),
            active_cancels: Mutex::new(HashMap::new()),
            allow_loopback_tests,
        })
    }

    pub fn configure_dirs(
        &self,
        storage_dir: PathBuf,
        cache_dir: PathBuf,
    ) -> Result<(), ExtensionError> {
        fs::create_dir_all(&storage_dir).map_err(|e| ExtensionError::Internal {
            message: format!("Failed creating extension storage dir: {e}"),
        })?;
        fs::create_dir_all(&cache_dir).map_err(|e| ExtensionError::Internal {
            message: format!("Failed creating extension cache dir: {e}"),
        })?;
        self.cache.configure_root(cache_dir);
        let state_path = storage_dir.join(STATE_FILE);
        let loaded = if state_path.exists() {
            fs::read_to_string(&state_path)
                .ok()
                .and_then(|s| serde_json::from_str::<PersistedState>(&s).ok())
                .unwrap_or_default()
        } else {
            PersistedState::default()
        };
        *self.storage_root.write().unwrap_or_else(|e| e.into_inner()) = Some(storage_dir);
        *self.state.lock().unwrap_or_else(|e| e.into_inner()) = loaded;
        Ok(())
    }

    pub fn configure_device(&self, config: ExtensionDeviceConfig) {
        self.scheduler.configure_device(&config);
        if (config.is_low_ram_device || config.total_ram_mb < 3200)
            && let Some(rt) = self
                .runtime
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .as_ref()
        {
            rt.set_memory_limit(LOW_MEMORY_LIMIT_BYTES);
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
        self.scheduler.set_memory_pressure(level);
        if level >= 10 {
            self.cache.trim_memory();
        }
        if let Some(rt) = self
            .runtime
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .as_ref()
        {
            if level >= 15 {
                rt.set_memory_limit(LOW_MEMORY_LIMIT_BYTES);
                rt.trim_idle(true);
            } else if level >= 10 {
                rt.trim_idle(false);
            } else {
                rt.set_memory_limit(DEFAULT_MEMORY_LIMIT_BYTES);
            }
        }
    }

    pub fn pool_stats(&self) -> RuntimePoolStats {
        self.scheduler.stats()
    }

    fn require_root(&self) -> Result<PathBuf, ExtensionError> {
        self.storage_root
            .read()
            .unwrap_or_else(|e| e.into_inner())
            .clone()
            .ok_or_else(|| ExtensionError::InitFailed {
                message: "Extension storage directories are not configured".to_owned(),
            })
    }

    fn persist_state_locked(&self, state: &PersistedState) -> Result<(), ExtensionError> {
        let root = self.require_root()?;
        let raw = serde_json::to_vec_pretty(state).map_err(|e| ExtensionError::Internal {
            message: format!("Failed serializing extension state: {e}"),
        })?;
        atomic_write_json(&root.join(STATE_FILE), &raw)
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
                if rec.last_error.is_none() {
                    rec.last_error = h.last_error;
                }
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
        let guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        let mut out = Vec::new();
        for repo in &guard.repositories {
            if repo.trust_state == ExtensionTrustState::Revoked {
                continue;
            }
            if let Some(manifest) = guard.repo_manifests.get(&repo.id) {
                for ext in &manifest.extensions {
                    if !out
                        .iter()
                        .any(|existing: &ExtensionManifest| existing.id == ext.id)
                    {
                        out.push(ext.clone());
                    }
                }
            }
        }
        out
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
            return Err(ExtensionError::RepositoryError {
                message: format!("Repository '{}' is already added", rec.name),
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
            url::Url::parse(repo_url.trim()).map_err(|_| ExtensionError::RepositoryError {
                message: "Invalid repository URL".to_owned(),
            })?;
        let host = parsed
            .host_str()
            .ok_or_else(|| ExtensionError::RepositoryError {
                message: "Repository URL missing host".to_owned(),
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
            return Err(ExtensionError::RepositoryError {
                message: format!("Repository returned HTTP {}", resp.status),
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
                .ok_or_else(|| ExtensionError::RepositoryError {
                    message: "Repository not found".to_owned(),
                })?
        };
        let parsed = url::Url::parse(&url).map_err(|_| ExtensionError::RepositoryError {
            message: "Invalid stored repository URL".to_owned(),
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
                    .ok_or_else(|| ExtensionError::RepositoryError {
                        message: "Repository removed during refresh".to_owned(),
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
                Err(ExtensionError::RepositoryError {
                    message: format!(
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
            .ok_or_else(|| ExtensionError::RepositoryError {
                message: "Repository not found".to_owned(),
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
        if trust_state == ExtensionTrustState::Revoked {
            return Err(ExtensionError::Untrusted {
                message: "Extension publisher/repository is revoked".to_owned(),
            });
        }
        verify_extension_package(&manifest, script_bytes, pinned_key_hex, require_signature)?;

        let root = self.require_root()?;
        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        let mut previous_version = None;
        let mut priority = guard.installed.len() as i32;
        let mut settings_json = "{}".to_owned();
        let mut enabled = trust_state == ExtensionTrustState::Trusted;

        if let Some(existing) = guard.installed.get(&manifest.id) {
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
        };
        guard.installed.insert(manifest.id.clone(), rec.clone());
        self.persist_state_locked(&guard)?;
        drop(guard);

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
                .ok_or_else(|| ExtensionError::RepositoryError {
                    message: "Repository not found".to_owned(),
                })?;
            let repo_manifest = guard.repo_manifests.get(repo_id).ok_or_else(|| {
                ExtensionError::RepositoryError {
                    message: "Repository manifest not cached; refresh first".to_owned(),
                }
            })?;
            let ext = repo_manifest
                .extensions
                .iter()
                .find(|e| e.id == extension_id)
                .cloned()
                .ok_or_else(|| ExtensionError::RepositoryError {
                    message: format!("Extension '{extension_id}' not found in repository"),
                })?;
            (
                repo.url.clone(),
                repo.trust_state,
                repo.publisher_key_hex.clone(),
                ext,
            )
        };
        let entry_url = resolve_entry_url(&repo_url, &manifest.entry_point)?;
        let parsed = url::Url::parse(&entry_url).map_err(|_| ExtensionError::RepositoryError {
            message: "Invalid extension entry URL".to_owned(),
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
            return Err(ExtensionError::RepositoryError {
                message: format!("Failed downloading extension (HTTP {})", resp.status),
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
            .ok_or_else(|| ExtensionError::RepositoryError {
                message: "No previous version metadata available for rollback".to_owned(),
            })?;
        rollback_script(&root, extension_id)?;
        let rec = guard.installed.get_mut(extension_id).ok_or_else(|| {
            ExtensionError::RepositoryError {
                message: "Extension is not installed".to_owned(),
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
        self.persist_state_locked(&guard)?;
        drop(guard);

        let _ = fs::remove_dir_all(script_dir_for(&root, extension_id));
        self.storage.clear_extension(extension_id);
        self.cache.invalidate_extension(extension_id);
        self.network.reset_provider(extension_id);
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
            ExtensionError::RepositoryError {
                message: "Extension is not installed".to_owned(),
            }
        })?;
        if enabled && rec.trust_state != ExtensionTrustState::Trusted {
            return Err(ExtensionError::Untrusted {
                message: "Trust this extension's repository before enabling it".to_owned(),
            });
        }
        rec.enabled = enabled;
        self.persist_state_locked(&guard)?;
        drop(guard);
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
            ExtensionError::RepositoryError {
                message: "Extension is not installed".to_owned(),
            }
        })?;
        rec.priority = priority;
        self.persist_state_locked(&guard)
    }

    pub fn set_extension_settings(
        &self,
        extension_id: &str,
        settings_json: &str,
    ) -> Result<(), ExtensionError> {
        serde_json::from_str::<serde_json::Value>(settings_json).map_err(|_| {
            ExtensionError::InvalidManifest {
                message: "Settings must be valid JSON".to_owned(),
            }
        })?;
        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        let rec = guard.installed.get_mut(extension_id).ok_or_else(|| {
            ExtensionError::RepositoryError {
                message: "Extension is not installed".to_owned(),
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
        let root = self.require_root()?;
        let guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        let mut out = Vec::new();
        for rec in guard.installed.values() {
            if !rec.enabled || rec.trust_state != ExtensionTrustState::Trusted {
                continue;
            }
            if let Some(pid) = preferred_id
                && rec.manifest.id != pid
            {
                continue;
            }
            let path = active_script_path(&root, &rec.manifest.id);
            let Ok(script) = fs::read_to_string(&path) else {
                continue;
            };
            out.push(EnabledExtension {
                manifest: rec.manifest.clone(),
                script,
                settings_json: rec.settings_json.clone(),
                priority: rec.priority,
            });
        }
        Ok(out)
    }

    pub fn cancel_request(&self, request_key: &str) {
        if let Some(handle) = self
            .active_cancels
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .remove(request_key)
        {
            handle.cancel();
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
        let providers = self.load_enabled_providers(Some(provider_id))?;
        let provider =
            providers
                .into_iter()
                .next()
                .ok_or_else(|| ExtensionError::ProviderUnavailable {
                    message: format!("Extension '{provider_id}' is not enabled or trusted"),
                })?;
        let cancel = self.register_cancel(&format!("ep:{provider_id}"));
        let _permit = self.scheduler.acquire(priority, cancel.clone()).await?;
        let runtime = self.ensure_runtime();

        let match_arg = serde_json::to_string(&query).unwrap_or_else(|_| "{}".to_owned());
        let (raw_match, _) = runtime
            .call_json(
                provider.manifest.clone(),
                provider.script.clone(),
                provider.settings_json.clone(),
                "resolveAnime",
                match_arg,
                None,
                DEFAULT_EXEC_TIMEOUT,
                cancel.raw(),
            )
            .await?;
        let matched: AnimeMatch = serde_json::from_str::<Option<AnimeMatch>>(&raw_match)
            .ok()
            .flatten()
            .ok_or_else(|| ExtensionError::AnimeNotFound {
                message: format!("{} did not match '{}'", provider.manifest.name, query.title),
            })?;

        let ep_arg = serde_json::to_string(&matched).unwrap_or_else(|_| "{}".to_owned());
        let (raw_eps, _) = runtime
            .call_json(
                provider.manifest.clone(),
                provider.script.clone(),
                provider.settings_json.clone(),
                "getEpisodes",
                ep_arg,
                None,
                DEFAULT_EXEC_TIMEOUT,
                cancel.raw(),
            )
            .await?;
        let episodes: Vec<ExtensionEpisode> =
            serde_json::from_str(&raw_eps).map_err(|_| ExtensionError::EpisodeUnavailable {
                message: "Invalid episode list JSON".to_owned(),
            })?;
        Ok((matched, episodes))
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
        let providers = self.load_enabled_providers(None)?;
        let cancel = self.register_cancel(request_key);
        let runtime = self.ensure_runtime();
        let res = discover_sources_progressive(
            providers,
            preferred_provider_id.as_deref(),
            query,
            episode_number,
            preferences,
            runtime,
            Arc::clone(&self.cache),
            Arc::clone(&self.network),
            Arc::clone(&self.scheduler),
            priority,
            cancel,
            DEFAULT_EXEC_TIMEOUT,
            self.allow_loopback_tests,
        )
        .await;
        self.active_cancels
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .remove(request_key);
        Ok(res)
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
                    message: format!("Extension '{provider_id}' is not enabled"),
                })?;
        if !provider.manifest.capabilities.refresh_stream {
            return Err(ExtensionError::ExpiredStream {
                message: "Provider does not support refreshing expired streams".to_owned(),
            });
        }
        let cancel = self.register_cancel(&format!("refresh:{provider_id}"));
        let _permit = self
            .scheduler
            .acquire(TaskPriority::Critical, cancel.clone())
            .await?;
        let runtime = self.ensure_runtime();
        let arg = serde_json::to_string(&source).unwrap_or_else(|_| "{}".to_owned());
        let (raw, _) = runtime
            .call_json(
                provider.manifest.clone(),
                provider.script.clone(),
                provider.settings_json.clone(),
                "refreshStream",
                arg,
                None,
                Duration::from_secs(10),
                cancel.raw(),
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
                message: "Refreshed stream did not pass native playback validation".to_owned(),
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
            script,
            settings_json: "{}".to_owned(),
            priority: 0,
        };
        // Cold call warms context & caches.
        let (_, sources, _) = resolve_single_provider_streams(
            &provider,
            &query,
            episode_number,
            &preferences,
            &runtime,
            &self.cache,
            &self.network,
            &self.scheduler,
            TaskPriority::High,
            CancelHandle::new(),
            DEFAULT_EXEC_TIMEOUT,
            self.allow_loopback_tests,
        )
        .await?;
        let warm_start = Instant::now();
        let _ = runtime
            .call_json(
                provider.manifest.clone(),
                provider.script.clone(),
                provider.settings_json.clone(),
                "searchAnime",
                serde_json::to_string(&query.title).unwrap_or_default(),
                None,
                DEFAULT_EXEC_TIMEOUT,
                CancelHandle::new().raw(),
            )
            .await?;
        let warm_init_us = warm_start.elapsed().as_micros() as u64;

        let cache_start = Instant::now();
        let _ = resolve_single_provider_streams(
            &provider,
            &query,
            episode_number,
            &preferences,
            &runtime,
            &self.cache,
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

    pub fn clear_cache(&self) {
        self.cache.clear_all();
    }
}
