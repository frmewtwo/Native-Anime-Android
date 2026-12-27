use crate::extensions::cache::{
    CacheNamespace, EPISODE_TTL, ExtensionCache, ExtensionCacheKey, MAPPING_TTL, WINNER_TTL,
    unix_ms,
};
use crate::extensions::network_bridge::ExtensionNetworkBridge;
use crate::extensions::runtime::ExtensionRuntimeHost;
use crate::extensions::scheduler::{CancelHandle, PriorityScheduler};
use crate::extensions::security::validate_media_url;
use crate::extensions::types::{
    AnimeMatch, AnimeQuery, AudioVariant, DiscoveryResult, ExtensionEpisode, ExtensionError,
    ExtensionManifest, PlaybackSource, ProviderDiscoveryOutcome, ProviderHealthStatus,
    StreamPreferences, StreamTransport, SubtitleTrack, TaskPriority,
};
use serde::Deserialize;
use std::collections::HashSet;
use std::sync::Arc;
use std::time::{Duration, Instant};
use tokio::sync::mpsc;

#[derive(Clone)]
pub struct EnabledExtension {
    pub manifest: ExtensionManifest,
    pub script: String,
    pub settings_json: String,
    pub priority: i32,
}

#[derive(Deserialize)]
struct RawPlaybackSource {
    url: String,
    #[serde(default)]
    transport: Option<String>,
    #[serde(default)]
    audio: Option<String>,
    #[serde(default)]
    server_id: Option<String>,
    #[serde(default)]
    server_name: Option<String>,
    #[serde(default)]
    quality: Option<String>,
    #[serde(default)]
    headers: Vec<crate::extensions::types::ExtensionHeader>,
    #[serde(default)]
    subtitles: Vec<SubtitleTrack>,
    #[serde(default)]
    expires_at_ms: Option<u64>,
    #[serde(default)]
    refresh_token: Option<String>,
    #[serde(default)]
    can_refresh: bool,
}

pub fn rank_providers(
    mut providers: Vec<EnabledExtension>,
    preferred_id: Option<&str>,
    last_winner_id: Option<&str>,
    network: &ExtensionNetworkBridge,
) -> Vec<EnabledExtension> {
    providers.sort_by_key(|p| {
        let health = network.health_snapshot(&p.manifest.id);
        let tier = if preferred_id == Some(p.manifest.id.as_str()) {
            0
        } else if last_winner_id == Some(p.manifest.id.as_str())
            && health.status == ProviderHealthStatus::Healthy
        {
            1
        } else {
            match health.status {
                ProviderHealthStatus::Healthy => 2,
                ProviderHealthStatus::Degraded => 3,
                ProviderHealthStatus::Cooldown => 4,
                ProviderHealthStatus::Broken => 5,
            }
        };
        (tier, p.priority, p.manifest.id.clone())
    });
    providers
}

pub fn validate_and_filter_sources(
    provider_id: &str,
    provider_name: &str,
    raw_json: &str,
    wanted_audio: AudioVariant,
    allow_loopback_tests: bool,
) -> Result<Vec<PlaybackSource>, ExtensionError> {
    let raw_list: Vec<RawPlaybackSource> =
        serde_json::from_str(raw_json).map_err(|_| ExtensionError::UnsupportedMedia {
            message: "Extension returned invalid playback sources JSON".to_owned(),
        })?;
    let now_ms = unix_ms();
    let mut out = Vec::new();
    let mut seen_urls = HashSet::new();

    for item in raw_list {
        let Ok(url) = validate_media_url(&item.url, allow_loopback_tests) else {
            continue;
        };
        let Some(transport) = detect_transport(url.as_str(), item.transport.as_deref()) else {
            continue;
        };
        let audio = item
            .audio
            .as_deref()
            .map(AudioVariant::parse)
            .unwrap_or(AudioVariant::Unknown);

        // Strict Sub/Dub preservation: never substitute Sub for Dub or vice versa.
        if wanted_audio != AudioVariant::Unknown && audio != wanted_audio {
            continue;
        }
        if item.expires_at_ms.is_some_and(|exp| exp <= now_ms) {
            continue;
        }
        let safe_headers = match crate::extensions::security::sanitize_headers(&item.headers) {
            Ok(h) => h,
            Err(_) => continue,
        };
        let safe_subs: Vec<SubtitleTrack> = item
            .subtitles
            .into_iter()
            .filter(|sub| validate_media_url(&sub.url, allow_loopback_tests).is_ok())
            .collect();
        let canonical = url.to_string();
        if !seen_urls.insert(canonical.clone()) {
            continue;
        }
        out.push(PlaybackSource {
            provider_id: provider_id.to_owned(),
            provider_name: provider_name.to_owned(),
            url: canonical,
            transport,
            audio,
            server_id: item.server_id,
            server_name: item.server_name,
            quality: item.quality,
            headers: safe_headers,
            subtitles: safe_subs,
            expires_at_ms: item.expires_at_ms,
            refresh_token: item.refresh_token,
            can_refresh: item.can_refresh,
        });
    }
    Ok(out)
}

fn detect_transport(url: &str, declared: Option<&str>) -> Option<StreamTransport> {
    match declared.map(|s| s.trim().to_ascii_lowercase()).as_deref() {
        Some("hls" | "m3u8") => return Some(StreamTransport::Hls),
        Some("dash" | "mpd") => return Some(StreamTransport::Dash),
        Some("mp4" | "direct") => return Some(StreamTransport::Mp4),
        Some("embed" | "iframe" | "html" | "webview") => return None,
        _ => {}
    }
    let path = url.split('?').next().unwrap_or(url).to_ascii_lowercase();
    if path.ends_with(".m3u8") {
        Some(StreamTransport::Hls)
    } else if path.ends_with(".mpd") {
        Some(StreamTransport::Dash)
    } else if path.ends_with(".mp4") {
        Some(StreamTransport::Mp4)
    } else {
        None
    }
}

pub fn anime_match_is_compatible(query: &AnimeQuery, matched: &AnimeMatch) -> bool {
    if let (Some(expected), Some(actual)) = (query.anilist_id, matched.anilist_id)
        && expected > 0
        && actual > 0
        && expected != actual
    {
        return false;
    }
    if let (Some(expected_year), Some(actual_year)) = (query.release_year, matched.release_year)
        && expected_year != actual_year
    {
        return false;
    }
    if let (Some(expected_fmt), Some(actual_fmt)) =
        (query.format.as_deref(), matched.format.as_deref())
        && !expected_fmt.trim().eq_ignore_ascii_case(actual_fmt.trim())
    {
        return false;
    }
    true
}

#[allow(clippy::too_many_arguments)]
pub async fn resolve_single_provider_streams(
    provider: &EnabledExtension,
    query: &AnimeQuery,
    episode_number: u32,
    prefs: &StreamPreferences,
    runtime: &Arc<ExtensionRuntimeHost>,
    cache: &Arc<ExtensionCache>,
    network: &Arc<ExtensionNetworkBridge>,
    scheduler: &Arc<PriorityScheduler>,
    priority: TaskPriority,
    cancel: CancelHandle,
    per_provider_timeout: Duration,
    allow_loopback_tests: bool,
) -> Result<(AnimeMatch, Vec<PlaybackSource>, bool), ExtensionError> {
    let al_id = query.anilist_id.unwrap_or(0);
    let stream_key = ExtensionCacheKey::stream(
        &provider.manifest.id,
        &provider.manifest.version,
        al_id,
        episode_number,
        prefs.audio,
        &provider.settings_json,
    );
    let map_key = ExtensionCacheKey::mapping(
        &provider.manifest.id,
        &provider.manifest.version,
        al_id,
        query.season,
        &provider.settings_json,
    );

    if let Some(cached_match) = (al_id > 0).then(|| cache.get_mapping(&map_key)).flatten()
        && let Some(cached_sources) = cache.get_streams(&stream_key)
        && anime_match_is_compatible(query, &cached_match)
    {
        return Ok((cached_match, cached_sources, true));
    }

    let _permit = scheduler.acquire(priority, cancel.clone()).await?;
    let started = Instant::now();

    let resolved_match =
        if let Some(hit) = (al_id > 0).then(|| cache.get_mapping(&map_key)).flatten() {
            hit
        } else {
            let arg = serde_json::to_string(query).unwrap_or_else(|_| "{}".to_owned());
            let (raw, _) = runtime
                .call_json(
                    provider.manifest.clone(),
                    provider.script.clone(),
                    provider.settings_json.clone(),
                    "resolveAnime",
                    arg,
                    None,
                    per_provider_timeout,
                    cancel.raw(),
                )
                .await?;
            let matched: Option<AnimeMatch> =
                serde_json::from_str(&raw).map_err(|_| ExtensionError::AnimeNotFound {
                    message: format!("{} returned invalid anime match", provider.manifest.name),
                })?;
            let matched = matched.ok_or_else(|| ExtensionError::AnimeNotFound {
                message: format!("{} did not match '{}'", provider.manifest.name, query.title),
            })?;
            if !anime_match_is_compatible(query, &matched) {
                return Err(ExtensionError::AnimeNotFound {
                    message: format!(
                        "{} matched a different anime/season/year",
                        provider.manifest.name
                    ),
                });
            }
            if al_id > 0 {
                cache.put(
                    CacheNamespace::Mappings,
                    &map_key,
                    &provider.manifest.id,
                    &provider.manifest.version,
                    &matched,
                    MAPPING_TTL,
                );
            }
            matched
        };

    let ep_key = ExtensionCacheKey::episodes(
        &provider.manifest.id,
        &provider.manifest.version,
        &resolved_match.provider_anime_id,
        &provider.settings_json,
    );
    let episodes: Vec<ExtensionEpisode> = if let Some(cached) = cache.get_episodes(&ep_key) {
        cached
    } else {
        let arg = serde_json::to_string(&resolved_match).unwrap_or_else(|_| "{}".to_owned());
        let (raw, _) = runtime
            .call_json(
                provider.manifest.clone(),
                provider.script.clone(),
                provider.settings_json.clone(),
                "getEpisodes",
                arg,
                None,
                per_provider_timeout,
                cancel.raw(),
            )
            .await?;
        let list: Vec<ExtensionEpisode> =
            serde_json::from_str(&raw).map_err(|_| ExtensionError::EpisodeUnavailable {
                message: format!("{} returned invalid episode list", provider.manifest.name),
            })?;
        cache.put(
            CacheNamespace::Episodes,
            &ep_key,
            &provider.manifest.id,
            &provider.manifest.version,
            &list,
            EPISODE_TTL,
        );
        list
    };

    let target_ep = episodes
        .into_iter()
        .find(|e| e.number == episode_number)
        .ok_or_else(|| ExtensionError::EpisodeUnavailable {
            message: format!(
                "Episode {episode_number} is unavailable on {}",
                provider.manifest.name
            ),
        })?;
    if prefs.audio == AudioVariant::Sub && !target_ep.has_sub {
        return Err(ExtensionError::AudioUnavailable {
            message: format!("SUB is unavailable on {}", provider.manifest.name),
        });
    }
    if prefs.audio == AudioVariant::Dub && !target_ep.has_dub {
        return Err(ExtensionError::AudioUnavailable {
            message: format!("DUB is unavailable on {}", provider.manifest.name),
        });
    }

    let ep_arg = serde_json::to_string(&target_ep).unwrap_or_else(|_| "{}".to_owned());
    let pref_arg = serde_json::to_string(prefs).unwrap_or_else(|_| "{}".to_owned());
    let (raw_streams, _) = runtime
        .call_json(
            provider.manifest.clone(),
            provider.script.clone(),
            provider.settings_json.clone(),
            "getStreams",
            ep_arg,
            Some(pref_arg),
            per_provider_timeout,
            cancel.raw(),
        )
        .await?;

    let sources = validate_and_filter_sources(
        &provider.manifest.id,
        &provider.manifest.name,
        &raw_streams,
        prefs.audio,
        allow_loopback_tests,
    )?;
    if sources.is_empty() {
        return Err(ExtensionError::AudioUnavailable {
            message: format!(
                "No valid native {} streams from {}",
                prefs.audio.as_str(),
                provider.manifest.name
            ),
        });
    }

    let elapsed = started.elapsed().as_millis() as u64;
    network.record_outcome(&provider.manifest.id, true, elapsed, None);
    cache.put_streams(
        &stream_key,
        &provider.manifest.id,
        &provider.manifest.version,
        &sources,
    );
    if al_id > 0 {
        let win_key = ExtensionCacheKey::winner(al_id, prefs.audio);
        cache.put(
            CacheNamespace::Winner,
            &win_key,
            &provider.manifest.id,
            &provider.manifest.version,
            &provider.manifest.id,
            WINNER_TTL,
        );
    }
    Ok((resolved_match, sources, false))
}

#[allow(clippy::too_many_arguments)]
pub async fn discover_sources_progressive(
    providers: Vec<EnabledExtension>,
    preferred_id: Option<&str>,
    query: AnimeQuery,
    episode_number: u32,
    prefs: StreamPreferences,
    runtime: Arc<ExtensionRuntimeHost>,
    cache: Arc<ExtensionCache>,
    network: Arc<ExtensionNetworkBridge>,
    scheduler: Arc<PriorityScheduler>,
    priority: TaskPriority,
    cancel: CancelHandle,
    per_provider_timeout: Duration,
    allow_loopback_tests: bool,
) -> DiscoveryResult {
    let started = Instant::now();
    let winner_id = query.anilist_id.and_then(|id| {
        let key = ExtensionCacheKey::winner(id, prefs.audio);
        cache.get::<String>(CacheNamespace::Winner, &key)
    });
    let ranked = rank_providers(providers, preferred_id, winner_id.as_deref(), &network);
    if ranked.is_empty() {
        return DiscoveryResult {
            anime_match: None,
            sources: vec![],
            outcomes: vec![],
            cancelled: false,
            first_source_ms: None,
            total_ms: 0,
        };
    }

    let (tx, mut rx) = mpsc::channel::<(
        ProviderDiscoveryOutcome,
        Option<AnimeMatch>,
        Vec<PlaybackSource>,
    )>(ranked.len().max(1));
    let expected = ranked.len();

    let has_preferred = preferred_id.is_some();
    for provider in ranked {
        let tx = tx.clone();
        let query = query.clone();
        let prefs = prefs.clone();
        let runtime = Arc::clone(&runtime);
        let cache = Arc::clone(&cache);
        let network = Arc::clone(&network);
        let scheduler = Arc::clone(&scheduler);
        let cancel = cancel.clone();
        tokio::spawn(async move {
            let p_start = Instant::now();
            let health = network.health_snapshot(&provider.manifest.id);
            if health.status == ProviderHealthStatus::Cooldown && !has_preferred {
                let _ = tx
                    .send((
                        ProviderDiscoveryOutcome {
                            provider_id: provider.manifest.id,
                            provider_name: provider.manifest.name,
                            succeeded: false,
                            source_count: 0,
                            latency_ms: 0,
                            error_kind: Some("RateLimited".to_owned()),
                            error_message: Some(format!(
                                "Cooling down ({}s remaining)",
                                health.cooldown_remaining_secs
                            )),
                        },
                        None,
                        vec![],
                    ))
                    .await;
                return;
            }
            let res = resolve_single_provider_streams(
                &provider,
                &query,
                episode_number,
                &prefs,
                &runtime,
                &cache,
                &network,
                &scheduler,
                priority,
                cancel,
                per_provider_timeout,
                allow_loopback_tests,
            )
            .await;
            let latency_ms = p_start.elapsed().as_millis() as u64;
            match res {
                Ok((matched, sources, _)) => {
                    let count = sources.len() as u32;
                    let _ = tx
                        .send((
                            ProviderDiscoveryOutcome {
                                provider_id: provider.manifest.id,
                                provider_name: provider.manifest.name,
                                succeeded: true,
                                source_count: count,
                                latency_ms,
                                error_kind: None,
                                error_message: None,
                            },
                            Some(matched),
                            sources,
                        ))
                        .await;
                }
                Err(err) => {
                    let kind = error_kind_label(&err).to_owned();
                    let msg = err.to_string();
                    if !matches!(
                        err,
                        ExtensionError::Cancelled { .. }
                            | ExtensionError::AnimeNotFound { .. }
                            | ExtensionError::EpisodeUnavailable { .. }
                            | ExtensionError::AudioUnavailable { .. }
                    ) {
                        network.record_outcome(
                            &provider.manifest.id,
                            false,
                            latency_ms,
                            Some(msg.clone()),
                        );
                    }
                    let _ = tx
                        .send((
                            ProviderDiscoveryOutcome {
                                provider_id: provider.manifest.id,
                                provider_name: provider.manifest.name,
                                succeeded: false,
                                source_count: 0,
                                latency_ms,
                                error_kind: Some(kind),
                                error_message: Some(msg),
                            },
                            None,
                            vec![],
                        ))
                        .await;
                }
            }
        });
    }
    drop(tx);

    let mut all_sources = Vec::new();
    let mut seen_urls = HashSet::new();
    let mut outcomes = Vec::with_capacity(expected);
    let mut first_match = None;
    let mut first_source_ms = None;

    while let Some((outcome, matched, sources)) = rx.recv().await {
        if first_match.is_none() && matched.is_some() {
            first_match = matched;
        }
        for s in sources {
            if seen_urls.insert(s.url.clone()) {
                if first_source_ms.is_none() {
                    first_source_ms = Some(started.elapsed().as_millis() as u64);
                }
                all_sources.push(s);
            }
        }
        outcomes.push(outcome);
    }

    DiscoveryResult {
        anime_match: first_match,
        sources: all_sources,
        outcomes,
        cancelled: cancel.is_cancelled(),
        first_source_ms,
        total_ms: started.elapsed().as_millis() as u64,
    }
}

pub fn error_kind_label(err: &ExtensionError) -> &'static str {
    match err {
        ExtensionError::InitFailed { .. } => "InitFailed",
        ExtensionError::IncompatibleSdk { .. } => "IncompatibleSdk",
        ExtensionError::InvalidManifest { .. } => "InvalidManifest",
        ExtensionError::Untrusted { .. } => "Untrusted",
        ExtensionError::PermissionViolation { .. } => "PermissionViolation",
        ExtensionError::Timeout { .. } => "Timeout",
        ExtensionError::MemoryLimit { .. } => "MemoryLimit",
        ExtensionError::NetworkTimeout { .. } => "NetworkTimeout",
        ExtensionError::RateLimited { .. } => "RateLimited",
        ExtensionError::ProviderUnavailable { .. } => "ProviderUnavailable",
        ExtensionError::AnimeNotFound { .. } => "AnimeNotFound",
        ExtensionError::EpisodeUnavailable { .. } => "EpisodeUnavailable",
        ExtensionError::AudioUnavailable { .. } => "AudioUnavailable",
        ExtensionError::UnsupportedMedia { .. } => "UnsupportedMedia",
        ExtensionError::ExpiredStream { .. } => "ExpiredStream",
        ExtensionError::IntegrityMismatch { .. } => "IntegrityMismatch",
        ExtensionError::RepositoryError { .. } => "RepositoryError",
        ExtensionError::QueueFull { .. } => "QueueFull",
        ExtensionError::Cancelled { .. } => "Cancelled",
        ExtensionError::Internal { .. } => "Internal",
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rejects_embed_urls_wrong_audio_and_deduplicates_sources() {
        let raw = r#"[
          {"url":"https://site.example/embed/123","transport":"hls","audio":"sub"},
          {"url":"https://cdn.example/ep1-dub.m3u8","transport":"hls","audio":"dub"},
          {"url":"https://cdn.example/ep1-sub.m3u8","transport":"hls","audio":"sub","quality":"1080p"},
          {"url":"https://cdn.example/ep1-sub.m3u8","transport":"hls","audio":"sub","quality":"1080p"},
          {"url":"https://cdn.example/ep1.mp4","transport":"mp4","audio":"sub","quality":"720p"}
        ]"#;
        let sub =
            validate_and_filter_sources("demo", "Demo", raw, AudioVariant::Sub, false).unwrap();
        assert_eq!(sub.len(), 2);
        assert!(sub.iter().all(|s| s.audio == AudioVariant::Sub));
        let dub =
            validate_and_filter_sources("demo", "Demo", raw, AudioVariant::Dub, false).unwrap();
        assert_eq!(dub.len(), 1);
        assert_eq!(dub[0].audio, AudioVariant::Dub);
    }

    #[test]
    fn rejects_mismatched_anilist_id_year_or_format() {
        let query = AnimeQuery {
            anilist_id: Some(21),
            title: "One Piece".to_owned(),
            title_hints: vec![],
            season: Some(1),
            format: Some("TV".to_owned()),
            release_year: Some(1999),
        };
        let wrong_id = AnimeMatch {
            provider_id: "p".to_owned(),
            provider_anime_id: "x".to_owned(),
            anilist_id: Some(999),
            title: "One Piece".to_owned(),
            season: Some(1),
            format: Some("TV".to_owned()),
            release_year: Some(1999),
        };
        assert!(!anime_match_is_compatible(&query, &wrong_id));
        let wrong_fmt = AnimeMatch {
            anilist_id: Some(21),
            format: Some("MOVIE".to_owned()),
            ..wrong_id.clone()
        };
        assert!(!anime_match_is_compatible(&query, &wrong_fmt));
    }
}
