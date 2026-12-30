use serde::{Deserialize, Serialize};
use std::fmt;

pub const STILL_SDK_VERSION: &str = "1.0.0";
pub const MANIFEST_SCHEMA_VERSION: u32 = 1;
pub const REPO_SCHEMA_VERSION: u32 = 1;

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Error)]
pub enum ExtensionError {
    InitFailed { detail: String },
    IncompatibleSdk { detail: String },
    InvalidManifest { detail: String },
    Untrusted { detail: String },
    PermissionViolation { detail: String },
    Timeout { detail: String },
    MemoryLimit { detail: String },
    NetworkTimeout { detail: String },
    RateLimited { detail: String },
    ProviderUnavailable { detail: String },
    AnimeNotFound { detail: String },
    EpisodeUnavailable { detail: String },
    AudioUnavailable { detail: String },
    UnsupportedMedia { detail: String },
    ExpiredStream { detail: String },
    IntegrityMismatch { detail: String },
    RepositoryFailed { detail: String },
    QueueFull { detail: String },
    Cancelled { detail: String },
    Internal { detail: String },
}

impl fmt::Display for ExtensionError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::InitFailed { detail }
            | Self::IncompatibleSdk { detail }
            | Self::InvalidManifest { detail }
            | Self::Untrusted { detail }
            | Self::PermissionViolation { detail }
            | Self::Timeout { detail }
            | Self::MemoryLimit { detail }
            | Self::NetworkTimeout { detail }
            | Self::RateLimited { detail }
            | Self::ProviderUnavailable { detail }
            | Self::AnimeNotFound { detail }
            | Self::EpisodeUnavailable { detail }
            | Self::AudioUnavailable { detail }
            | Self::UnsupportedMedia { detail }
            | Self::ExpiredStream { detail }
            | Self::IntegrityMismatch { detail }
            | Self::RepositoryFailed { detail }
            | Self::QueueFull { detail }
            | Self::Cancelled { detail }
            | Self::Internal { detail } => f.write_str(detail),
        }
    }
}

impl std::error::Error for ExtensionError {}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize, uniffi::Enum)]
pub enum StreamTransport {
    Hls,
    Dash,
    Mp4,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize, uniffi::Enum)]
pub enum AudioVariant {
    Sub,
    Dub,
    Unknown,
}

impl AudioVariant {
    pub fn parse(raw: &str) -> Self {
        match raw.trim().to_ascii_lowercase().as_str() {
            "sub" | "ja" | "jpn" | "japanese" => Self::Sub,
            "dub" | "en" | "eng" | "english" => Self::Dub,
            _ => Self::Unknown,
        }
    }

    pub fn as_str(&self) -> &'static str {
        match self {
            Self::Sub => "sub",
            Self::Dub => "dub",
            Self::Unknown => "",
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize, uniffi::Enum)]
pub enum ExtensionTrustState {
    Trusted,
    Unverified,
    Revoked,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize, uniffi::Enum)]
pub enum ProviderHealthStatus {
    Healthy,
    Degraded,
    Cooldown,
    Broken,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Hash, Serialize, Deserialize, uniffi::Enum)]
pub enum ExtensionLifecycleState {
    Installing,
    Validating,
    #[default]
    Registered,
    Initializing,
    Ready,
    Disabled,
    Updating,
    Failed,
    Untrusted,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize, uniffi::Enum)]
pub enum MatchConfidence {
    Verified,
    High,
    Medium,
    Low,
    Rejected,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize, uniffi::Enum)]
pub enum TaskPriority {
    Critical,
    High,
    Normal,
    Low,
}

impl TaskPriority {
    pub fn rank(self) -> u8 {
        match self {
            Self::Critical => 0,
            Self::High => 1,
            Self::Normal => 2,
            Self::Low => 3,
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct ExtensionHeader {
    pub name: String,
    pub value: String,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct SubtitleTrack {
    pub url: String,
    pub language: String,
    pub label: String,
    pub is_default: bool,
    #[serde(default, alias = "mime_type", alias = "mimeType")]
    pub format: Option<String>,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct ExtensionCapabilities {
    pub search: bool,
    pub resolve_anime: bool,
    pub episodes: bool,
    pub streams: bool,
    pub servers: bool,
    pub subtitles: bool,
    pub refresh_stream: bool,
    pub settings: bool,
}

impl Default for ExtensionCapabilities {
    fn default() -> Self {
        Self {
            search: true,
            resolve_anime: true,
            episodes: true,
            streams: true,
            servers: false,
            subtitles: false,
            refresh_stream: false,
            settings: false,
        }
    }
}

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct NetworkPermissions {
    #[serde(default)]
    pub domains: Vec<String>,
    #[serde(default)]
    pub allow_http_loopback_for_tests: bool,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct ExtensionSignature {
    pub algorithm: String,
    pub public_key_hex: String,
    pub signature_hex: String,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct ExtensionSettingOption {
    pub value: String,
    pub label: String,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct ExtensionSettingDescriptor {
    pub key: String,
    pub label: String,
    pub description: Option<String>,
    #[serde(rename = "type")]
    pub setting_type: String,
    pub default_json: String,
    #[serde(default)]
    pub options: Vec<ExtensionSettingOption>,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct ExtensionManifest {
    #[serde(default = "default_manifest_schema")]
    pub schema_version: u32,
    pub id: String,
    pub name: String,
    #[serde(default)]
    pub description: String,
    #[serde(default)]
    pub author: String,
    pub version: String,
    pub sdk_version: String,
    pub entry_point: String,
    #[serde(default)]
    pub icon: Option<String>,
    #[serde(default = "default_language")]
    pub language: String,
    #[serde(default)]
    pub capabilities: ExtensionCapabilities,
    #[serde(default)]
    pub network_permissions: NetworkPermissions,
    pub sha256: String,
    #[serde(default)]
    pub signature: Option<ExtensionSignature>,
    #[serde(default)]
    pub publisher_id: Option<String>,
    #[serde(default)]
    pub settings: Vec<ExtensionSettingDescriptor>,
    #[serde(default)]
    pub nsfw: bool,
}

fn default_manifest_schema() -> u32 {
    MANIFEST_SCHEMA_VERSION
}

fn default_language() -> String {
    "en".to_owned()
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct RepositoryManifest {
    #[serde(default = "default_repo_schema")]
    pub schema_version: u32,
    pub id: String,
    pub name: String,
    #[serde(default)]
    pub description: String,
    #[serde(default)]
    pub author: String,
    #[serde(default)]
    pub publisher_key_hex: Option<String>,
    pub extensions: Vec<ExtensionManifest>,
}

fn default_repo_schema() -> u32 {
    REPO_SCHEMA_VERSION
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct RepositoryRecord {
    pub id: String,
    pub url: String,
    pub name: String,
    pub description: String,
    pub trust_state: ExtensionTrustState,
    pub publisher_key_hex: Option<String>,
    pub last_refreshed_ms: Option<u64>,
    pub last_error: Option<String>,
    pub extension_count: u32,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct InstalledExtensionRecord {
    pub manifest: ExtensionManifest,
    pub repository_id: Option<String>,
    pub enabled: bool,
    pub priority: i32,
    pub trust_state: ExtensionTrustState,
    pub installed_at_ms: u64,
    pub previous_version: Option<String>,
    pub has_update: bool,
    pub available_version: Option<String>,
    pub settings_json: String,
    pub health_status: ProviderHealthStatus,
    pub last_error: Option<String>,
    pub consecutive_failures: u32,
    #[serde(default)]
    pub lifecycle_state: ExtensionLifecycleState,
    #[serde(default)]
    pub cooldown_remaining_secs: u64,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct AvailableExtensionRecord {
    pub manifest: ExtensionManifest,
    pub repository_id: String,
    pub repository_name: String,
    pub trust_state: ExtensionTrustState,
    pub is_installed: bool,
    pub is_update: bool,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct AnimeQuery {
    pub anilist_id: Option<u32>,
    pub title: String,
    #[serde(default)]
    pub title_hints: Vec<String>,
    pub season: Option<u32>,
    pub format: Option<String>,
    pub release_year: Option<u16>,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct AnimeMatch {
    pub provider_id: String,
    pub provider_anime_id: String,
    pub anilist_id: Option<u32>,
    pub title: String,
    pub season: Option<u32>,
    pub format: Option<String>,
    pub release_year: Option<u16>,
    #[serde(default)]
    pub confidence: Option<MatchConfidence>,
    #[serde(default)]
    pub is_pinned: bool,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize, uniffi::Record)]
pub struct AnimeMatchCandidate {
    pub matched: AnimeMatch,
    pub confidence: MatchConfidence,
    pub score: f64,
    pub reason: String,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct ExtensionEpisode {
    pub id: String,
    pub number: u32,
    pub title: Option<String>,
    pub thumbnail_url: Option<String>,
    pub has_sub: bool,
    pub has_dub: bool,
    pub release_info: Option<String>,
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct ExtensionEpisodeCatalog {
    pub episodes: Vec<ExtensionEpisode>,
    pub reference: Option<u64>,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct EpisodeLookupHint {
    pub catalog_reference: u64,
    pub episode_id: String,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct ServerOption {
    pub id: String,
    pub name: String,
    pub audio: AudioVariant,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct StreamPreferences {
    pub audio: AudioVariant,
    pub preferred_quality: Option<String>,
    pub server_id: Option<String>,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct PlaybackSource {
    pub provider_id: String,
    pub provider_name: String,
    pub url: String,
    pub transport: StreamTransport,
    pub audio: AudioVariant,
    pub server_id: Option<String>,
    pub server_name: Option<String>,
    pub quality: Option<String>,
    #[serde(default)]
    pub headers: Vec<ExtensionHeader>,
    #[serde(default)]
    pub subtitles: Vec<SubtitleTrack>,
    pub expires_at_ms: Option<u64>,
    pub refresh_token: Option<String>,
    pub can_refresh: bool,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct ProviderDiscoveryOutcome {
    pub provider_id: String,
    pub provider_name: String,
    pub succeeded: bool,
    pub source_count: u32,
    pub latency_ms: u64,
    pub error_kind: Option<String>,
    pub error_message: Option<String>,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct ProgressiveDiscoveryRequest {
    pub request_key: String,
    pub preferred_provider_id: Option<String>,
    pub query: AnimeQuery,
    pub episode_number: u32,
    pub preferences: StreamPreferences,
    pub priority: TaskPriority,
    pub required_episode_id: Option<String>,
    pub force_refresh: bool,
    pub episode_hint: Option<EpisodeLookupHint>,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct DiscoveryUpdate {
    pub outcome: ProviderDiscoveryOutcome,
    pub sources: Vec<PlaybackSource>,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct DiscoveryResult {
    pub anime_match: Option<AnimeMatch>,
    pub sources: Vec<PlaybackSource>,
    pub outcomes: Vec<ProviderDiscoveryOutcome>,
    pub cancelled: bool,
    pub first_source_ms: Option<u64>,
    pub total_ms: u64,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct ExtensionHealthSnapshot {
    pub provider_id: String,
    pub status: ProviderHealthStatus,
    pub consecutive_failures: u32,
    pub cooldown_remaining_secs: u64,
    pub last_error: Option<String>,
    pub last_latency_ms: Option<u64>,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct RuntimePoolStats {
    pub max_workers: u32,
    pub effective_workers: u32,
    pub active_workers: u32,
    pub warm_runtimes: u32,
    pub queued_tasks: u32,
    pub active_playback_throttled: bool,
    pub memory_pressure_level: u32,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct ExtensionDeviceConfig {
    pub total_ram_mb: u64,
    pub cpu_cores: u32,
    pub is_low_ram_device: bool,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct RuntimeTestStats {
    pub warm_init_us: u64,
    pub cached_episode_us: u64,
    pub source_count: u32,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize, uniffi::Enum)]
pub enum RegistryReadiness {
    Uninitialized,
    Initializing,
    Ready,
    NoExtensionsInstalled,
    NoExtensionsEnabled,
    CorruptedRegistry,
    MissingScripts,
    InitFailed,
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct RegistryStatusSnapshot {
    pub readiness: RegistryReadiness,
    pub sdk_version: String,
    pub registry_generation: u64,
    pub availability_generation: u64,
    pub installed_count: u32,
    pub enabled_count: u32,
    pub healthy_enabled_count: u32,
    pub missing_script_ids: Vec<String>,
    pub detail: Option<String>,
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct ExtensionStateSnapshot {
    pub sdk_version: String,
    pub registry_generation: u64,
    pub registry_status: RegistryStatusSnapshot,
    pub repositories: Vec<RepositoryRecord>,
    pub installed: Vec<InstalledExtensionRecord>,
    pub available_entries: Vec<AvailableExtensionRecord>,
    pub pool_stats: RuntimePoolStats,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize, uniffi::Enum)]
pub enum EpisodeAvailabilityStatus {
    Available,
    Unavailable,
    RetryableError,
    NotYetAired,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize, uniffi::Enum)]
pub enum EpisodeCacheFreshness {
    None,
    Fresh,
    Stale,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct EpisodeDiscoveryRequest {
    pub request_key: String,
    pub query: AnimeQuery,
    #[serde(default)]
    pub anime_status: Option<String>,
    #[serde(default)]
    pub next_airing_episode: Option<u32>,
    #[serde(default)]
    pub duration_minutes: Option<u32>,
    #[serde(default)]
    pub preferred_provider_id: Option<String>,
    #[serde(default)]
    pub force_refresh: bool,
    #[serde(default)]
    pub speculative: bool,
    pub priority: TaskPriority,
    #[serde(default)]
    pub trace_id: u64,
    #[serde(default)]
    pub subscriber_id: u64,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct DiscoveredEpisodeItem {
    pub key: String,
    pub number: u32,
    pub title: String,
    pub thumbnail_url: Option<String>,
    pub duration_ms: Option<u64>,
    pub release_label: Option<String>,
    pub has_sub: bool,
    pub has_dub: bool,
    pub provider_id: String,
    pub provider_name: String,
    pub provider_episode_id: String,
    pub catalog_reference: Option<u64>,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct EpisodeDiscoverySnapshot {
    pub request_key: String,
    pub operation_generation: u64,
    pub status: EpisodeAvailabilityStatus,
    pub status_message: String,
    pub anime_match: Option<AnimeMatch>,
    pub episodes: Vec<DiscoveredEpisodeItem>,
    pub is_movie_or_single: bool,
    pub active_provider_id: Option<String>,
    pub active_provider_name: Option<String>,
    pub has_enabled_extensions: bool,
    pub available_provider_ids: Vec<String>,
    pub available_provider_names: Vec<String>,
    pub cache_freshness: EpisodeCacheFreshness,
    pub is_initializing: bool,
    pub error_title: Option<String>,
    pub error_kind: Option<String>,
    pub can_retry: bool,
    pub open_extensions_settings: bool,
    pub provider_outcomes: Vec<ProviderDiscoveryOutcome>,
    pub cancelled: bool,
    pub first_catalog_ms: Option<u64>,
    pub total_ms: u64,
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct EpisodeProviderSummary {
    pub id: String,
    pub name: String,
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct EpisodeProviderRoster {
    pub registry_generation: u64,
    pub providers: Vec<EpisodeProviderSummary>,
    pub cache_fingerprint: String,
}

