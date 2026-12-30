use crate::extensions::cache::{
    CacheFreshness, CacheNamespace, EPISODE_STALE_GRACE, EPISODE_TTL, ExtensionCache,
    ExtensionCacheKey, MAPPING_STALE_GRACE, MAPPING_TTL, WINNER_TTL, unix_ms,
};
use crate::extensions::latency::{self, Metric};
use crate::extensions::network_bridge::ExtensionNetworkBridge;
use crate::extensions::runtime::ExtensionRuntimeHost;
use crate::extensions::scheduler::{CancelHandle, PriorityScheduler, WorkerPermit};
use crate::extensions::security::validate_media_url;
use crate::extensions::types::{
    AnimeMatch, AnimeQuery, AudioVariant, DiscoveredEpisodeItem, DiscoveryResult, DiscoveryUpdate,
    EpisodeAvailabilityStatus, EpisodeCacheFreshness, EpisodeDiscoveryRequest,
    EpisodeDiscoverySnapshot, EpisodeLookupHint, ExtensionEpisode, ExtensionError,
    ExtensionManifest, PlaybackSource, ProviderDiscoveryOutcome, ProviderHealthStatus,
    StreamPreferences, StreamTransport, SubtitleTrack, TaskPriority,
};
use futures_util::{StreamExt, stream};
use serde::Deserialize;
use std::collections::HashSet;
use std::sync::Arc;
use std::time::{Duration, Instant};

#[derive(Clone)]
pub struct EnabledExtension {
    pub manifest: ExtensionManifest,
    pub script: Arc<str>,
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
            detail: "Extension returned invalid playback sources JSON".to_owned(),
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
        let mut safe_subs = Vec::with_capacity(item.subtitles.len());
        let mut dropped_subs = 0usize;
        let mut last_drop_reason = "";
        for sub in item.subtitles {
            match crate::extensions::security::validate_subtitle_url(&sub.url, allow_loopback_tests)
            {
                Ok(_) => safe_subs.push(sub),
                Err(err) => {
                    dropped_subs += 1;
                    last_drop_reason = match err {
                        ExtensionError::UnsupportedMedia { .. } => "unsupported-url",
                        _ => "rejected",
                    };
                }
            }
        }
        if dropped_subs > 0 {
            let detail = crate::extensions::security::sanitize_log_message(&format!(
                "Dropped {dropped_subs} subtitle track(s) for provider={provider_id} reason={last_drop_reason}"
            ));
            eprintln!("{detail}");
        }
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
    if let (Some(expected_season), Some(actual_season)) = (query.season, matched.season)
        && expected_season != actual_season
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

pub fn mapping_key(provider: &EnabledExtension, query: &AnimeQuery) -> String {
    ExtensionCacheKey::mapping_with_content(
        &provider.manifest.id,
        &provider.manifest.version,
        &provider.manifest.sha256,
        query.anilist_id.unwrap_or(0),
        query.season,
        &provider.settings_json,
    )
}

pub fn episodes_key(provider: &EnabledExtension, matched: &AnimeMatch) -> String {
    ExtensionCacheKey::episodes_with_content(
        &provider.manifest.id,
        &provider.manifest.version,
        &provider.manifest.sha256,
        &matched.provider_anime_id,
        &provider.settings_json,
    )
}

fn cached_mapping(
    provider: &EnabledExtension,
    query: &AnimeQuery,
    cache: &ExtensionCache,
) -> Option<AnimeMatch> {
    cached_mapping_with_freshness(provider, query, cache, false).map(|(m, _)| m)
}

fn cached_mapping_with_freshness(
    provider: &EnabledExtension,
    query: &AnimeQuery,
    cache: &ExtensionCache,
    allow_stale: bool,
) -> Option<(AnimeMatch, CacheFreshness)> {
    query.anilist_id.filter(|id| *id > 0)?;
    cache
        .get_mapping_with_freshness(&mapping_key(provider, query), allow_stale)
        .filter(|(matched, _)| anime_match_is_compatible(query, matched))
}

pub fn cached_provider_episodes(
    provider: &EnabledExtension,
    query: &AnimeQuery,
    cache: &ExtensionCache,
) -> Option<(AnimeMatch, Vec<ExtensionEpisode>)> {
    cached_provider_episodes_with_freshness(provider, query, cache, false)
        .map(|(matched, episodes, _)| (matched, episodes))
}

pub fn cached_provider_episodes_with_freshness(
    provider: &EnabledExtension,
    query: &AnimeQuery,
    cache: &ExtensionCache,
    allow_stale: bool,
) -> Option<(AnimeMatch, Vec<ExtensionEpisode>, CacheFreshness)> {
    let (matched, map_fresh) = cached_mapping_with_freshness(provider, query, cache, allow_stale)?;
    let (episodes, ep_fresh) =
        cache.get_episodes_with_freshness(&episodes_key(provider, &matched), allow_stale)?;
    let freshness = if map_fresh == CacheFreshness::Fresh && ep_fresh == CacheFreshness::Fresh {
        CacheFreshness::Fresh
    } else {
        CacheFreshness::Stale
    };
    Some((matched, episodes, freshness))
}

#[allow(clippy::too_many_arguments)]
pub async fn load_provider_episodes(
    provider: &EnabledExtension,
    query: &AnimeQuery,
    runtime: &ExtensionRuntimeHost,
    cache: &ExtensionCache,
    permit: &WorkerPermit,
    cancel: CancelHandle,
    per_provider_timeout: Duration,
    force_refresh: bool,
) -> Result<(AnimeMatch, Vec<ExtensionEpisode>), ExtensionError> {
    let deadline = Arc::new(std::sync::Mutex::new(Instant::now() + per_provider_timeout));
    load_provider_episodes_with_deadline(
        provider,
        query,
        runtime,
        cache,
        permit,
        cancel,
        deadline,
        force_refresh,
    )
    .await
}

#[allow(clippy::too_many_arguments)]
pub async fn load_provider_episodes_with_deadline(
    provider: &EnabledExtension,
    query: &AnimeQuery,
    runtime: &ExtensionRuntimeHost,
    cache: &ExtensionCache,
    permit: &WorkerPermit,
    cancel: CancelHandle,
    deadline: Arc<std::sync::Mutex<Instant>>,
    force_refresh: bool,
) -> Result<(AnimeMatch, Vec<ExtensionEpisode>), ExtensionError> {
    let current_deadline = || *deadline.lock().unwrap_or_else(|e| e.into_inner());
    let remaining_for = |stage: &str| -> Result<Duration, ExtensionError> {
        let left = current_deadline().saturating_duration_since(Instant::now());
        if left.is_zero() {
            latency::add(Metric::TimeoutRuntime, 1);
            return Err(ExtensionError::Timeout {
                detail: format!("Episode lookup timed out (stage={stage})"),
            });
        }
        Ok(left)
    };
    let al_id = query.anilist_id.unwrap_or(0);
    let map_key = mapping_key(provider, query);
    let missing_key = format!("{map_key}:missing");
    // Preserve previous valid cached mapping/episodes across refresh until the
    // replacement is validated and non-empty (transactional refresh).
    let previous_mapping = cached_mapping(provider, query, cache);
    if force_refresh && al_id > 0 {
        cache.remove(CacheNamespace::Mappings, &missing_key);
    }

    let mut pending_new_mapping: Option<AnimeMatch> = None;
    let resolved_match = if !force_refresh
        && let Some(hit) = previous_mapping.clone()
    {
        latency::add(Metric::MappingHit, 1);
        hit
    } else {
        if !force_refresh
            && al_id > 0
            && cache.get::<bool>(CacheNamespace::Mappings, &missing_key) == Some(true)
        {
            return Err(ExtensionError::AnimeNotFound {
                detail: "Provider has no exact anime match".to_owned(),
            });
        }
        let budget = remaining_for("resolve-anime")?;
        let arg = serde_json::to_string(query).unwrap_or_else(|_| "{}".to_owned());
        let (raw, _) = runtime
            .call_json(
                permit,
                provider.manifest.clone(),
                provider.script.clone(),
                provider.settings_json.clone(),
                "resolveAnime",
                arg,
                None,
                budget,
                cancel.clone(),
            )
            .await
            .map_err(|err| match err {
                ExtensionError::Timeout { .. } => {
                    latency::add(Metric::TimeoutRuntime, 1);
                    ExtensionError::Timeout {
                        detail: "Episode lookup timed out (stage=resolve-anime)".to_owned(),
                    }
                }
                ExtensionError::NetworkTimeout { detail } => {
                    latency::add(Metric::TimeoutUpstream, 1);
                    ExtensionError::NetworkTimeout { detail }
                }
                other => other,
            })?;
        // Malformed JSON is a transient/provider error, never a verified absence.
        let matched: Option<AnimeMatch> =
            serde_json::from_str(&raw).map_err(|_| ExtensionError::ProviderUnavailable {
                detail: format!("{} returned invalid anime match payload", provider.manifest.name),
            })?;
        let Some(matched) = matched else {
            if al_id > 0 && !force_refresh && previous_mapping.is_none() {
                // Memory-only negative sentinel: only written when the provider
                // explicitly returned `null` without error and no valid cache exists.
                cache.put_memory_only(
                    CacheNamespace::Mappings,
                    &missing_key,
                    &provider.manifest.id,
                    &provider.manifest.version,
                    &true,
                    Duration::from_secs(30),
                );
            }
            return Err(ExtensionError::AnimeNotFound {
                detail: format!("{} did not match '{}'", provider.manifest.name, query.title),
            });
        };
        if !anime_match_is_compatible(query, &matched) {
            return Err(ExtensionError::AnimeNotFound {
                detail: format!(
                    "{} matched a different anime/season/year",
                    provider.manifest.name
                ),
            });
        }
        if al_id > 0 {
            if force_refresh {
                // Defer committing the new mapping until getEpisodes succeeds with
                // a valid non-empty catalog so a failed refresh preserves old data.
                pending_new_mapping = Some(matched.clone());
            } else {
                cache.remove(CacheNamespace::Mappings, &missing_key);
                cache.put_with_stale(
                    CacheNamespace::Mappings,
                    &map_key,
                    &provider.manifest.id,
                    &provider.manifest.version,
                    &matched,
                    MAPPING_TTL,
                    MAPPING_STALE_GRACE,
                );
            }
        }
        matched
    };

    let ep_key = episodes_key(provider, &resolved_match);
    let episodes: Vec<ExtensionEpisode> =
        if !force_refresh && let Some(cached) = cache.get_episodes(&ep_key) {
            cached
        } else {
            let budget = remaining_for("get-episodes")?;
            let arg = serde_json::to_string(&resolved_match).unwrap_or_else(|_| "{}".to_owned());
            let (raw, _) = runtime
                .call_json(
                    permit,
                    provider.manifest.clone(),
                    provider.script.clone(),
                    provider.settings_json.clone(),
                    "getEpisodes",
                    arg,
                    None,
                    budget,
                    cancel.clone(),
                )
                .await
                .map_err(|err| match err {
                    ExtensionError::Timeout { .. } => {
                        latency::add(Metric::TimeoutRuntime, 1);
                        ExtensionError::Timeout {
                            detail: "Episode lookup timed out (stage=get-episodes)".to_owned(),
                        }
                    }
                    ExtensionError::NetworkTimeout { detail } => {
                        latency::add(Metric::TimeoutUpstream, 1);
                        ExtensionError::NetworkTimeout { detail }
                    }
                    other => other,
                })?;
            let list: Vec<ExtensionEpisode> =
                serde_json::from_str(&raw).map_err(|_| ExtensionError::ProviderUnavailable {
                    detail: format!(
                        "{} returned invalid episode list payload",
                        provider.manifest.name
                    ),
                })?;
            if !list.is_empty() {
                if al_id > 0 && force_refresh {
                    // Transactionally commit validated replacement before retiring old keys.
                    cache.invalidate_episode_references(&provider.manifest.id, Some(al_id));
                    cache.invalidate_episode_streams(provider, al_id);
                    if let Some(prev) = previous_mapping.as_ref()
                        && prev.provider_anime_id != resolved_match.provider_anime_id
                    {
                        cache.remove(CacheNamespace::Episodes, &episodes_key(provider, prev));
                    }
                    cache.remove(CacheNamespace::Mappings, &missing_key);
                    if let Some(ref new_map) = pending_new_mapping {
                        cache.put_with_stale(
                            CacheNamespace::Mappings,
                            &map_key,
                            &provider.manifest.id,
                            &provider.manifest.version,
                            new_map,
                            MAPPING_TTL,
                            MAPPING_STALE_GRACE,
                        );
                    }
                }
                cache.put_with_stale(
                    CacheNamespace::Episodes,
                    &ep_key,
                    &provider.manifest.id,
                    &provider.manifest.version,
                    &list,
                    EPISODE_TTL,
                    EPISODE_STALE_GRACE,
                );
            } else if !force_refresh && previous_mapping.is_none() {
                // Avoid long-lived disk caching of empty episode lists, and never
                // overwrite valid cached episodes during a failed/empty refresh.
                cache.put_memory_only(
                    CacheNamespace::Episodes,
                    &ep_key,
                    &provider.manifest.id,
                    &provider.manifest.version,
                    &list,
                    Duration::from_secs(15),
                );
            }
            list
        };

    Ok((resolved_match, episodes))
}

#[allow(clippy::too_many_arguments)]
pub async fn resolve_single_provider_streams(
    provider: &EnabledExtension,
    query: &AnimeQuery,
    episode_number: u32,
    required_episode_id: Option<&str>,
    force_refresh: bool,
    prefs: &StreamPreferences,
    runtime: &Arc<ExtensionRuntimeHost>,
    cache: &Arc<ExtensionCache>,
    episode_hint: Option<&EpisodeLookupHint>,
    network: &Arc<ExtensionNetworkBridge>,
    scheduler: &Arc<PriorityScheduler>,
    priority: TaskPriority,
    cancel: CancelHandle,
    per_provider_timeout: Duration,
    allow_loopback_tests: bool,
) -> Result<(AnimeMatch, Vec<PlaybackSource>, bool), ExtensionError> {
    let al_id = query.anilist_id.unwrap_or(0);
    let verified_reference = || {
        episode_hint.and_then(|hint| {
            cache.resolve_episode_reference(
                provider,
                query,
                episode_number,
                required_episode_id,
                hint,
            )
        })
    };
    let make_stream_key = |reference: Option<&(AnimeMatch, ExtensionEpisode)>| {
        format!(
            "{}:s={}:quality={:?}:server={:?}:episode_id={:?}",
            ExtensionCacheKey::stream_with_content(
                &provider.manifest.id,
                &provider.manifest.version,
                &provider.manifest.sha256,
                al_id,
                episode_number,
                prefs.audio,
                &provider.settings_json,
            ),
            query.season.unwrap_or(0),
            prefs.preferred_quality,
            prefs.server_id,
            required_episode_id.or_else(|| reference.map(|(_, episode)| episode.id.as_str())),
        )
    };
    let cached_stream = |reference: Option<&(AnimeMatch, ExtensionEpisode)>, stream_key: &str| {
        if force_refresh {
            return None;
        }
        let sources = cache.get_streams(stream_key)?;
        let matched = reference
            .map(|(matched, _)| matched.clone())
            .or_else(|| cached_mapping(provider, query, cache))?;
        Some((matched, sources))
    };
    let reference = verified_reference();
    if let Some((matched, sources)) =
        cached_stream(reference.as_ref(), &make_stream_key(reference.as_ref()))
    {
        latency::add(Metric::StreamsHit, 1);
        return Ok((matched, sources, true));
    }

    let permit = scheduler
        .acquire_for(Some(&provider.manifest.id), priority, cancel.clone())
        .await?;
    let started = Instant::now();
    let deadline = started + per_provider_timeout;
    let remaining_for = |stage: &str| -> Result<Duration, ExtensionError> {
        let left = deadline.saturating_duration_since(Instant::now());
        if left.is_zero() {
            latency::add(Metric::TimeoutRuntime, 1);
            return Err(ExtensionError::Timeout {
                detail: format!("Stream lookup timed out (stage={stage})"),
            });
        }
        Ok(left)
    };

    // A refresh or equivalent lookup may have completed while this request was
    // waiting for the same provider's worker.
    let reference = verified_reference();
    let stream_key = make_stream_key(reference.as_ref());
    if let Some((matched, sources)) = cached_stream(reference.as_ref(), &stream_key) {
        latency::add(Metric::StreamsHit, 1);
        return Ok((matched, sources, true));
    }
    let (resolved_match, target_ep) = if let Some(reference) = reference {
        latency::add(Metric::MappingHit, 1);
        latency::add(Metric::EpisodesHit, 1);
        reference
    } else {
        let budget = remaining_for("episode-resolve")?;
        let (resolved_match, episodes) = load_provider_episodes(
            provider,
            query,
            runtime,
            cache,
            &permit,
            cancel.clone(),
            budget,
            false,
        )
        .await?;

        let single_feature = episode_number == 1
            && episodes.len() == 1
            && query.format.as_deref().is_some_and(|format| {
                ["MOVIE", "OVA", "ONA", "SPECIAL"]
                    .iter()
                    .any(|single| single.eq_ignore_ascii_case(format))
            });
        let mut matches = episodes.into_iter().filter(|episode| {
            (episode.number == episode_number || (single_feature && episode.number == 0))
                && required_episode_id.is_none_or(|id| id == episode.id)
        });
        let target_ep = matches
            .next()
            .ok_or_else(|| ExtensionError::EpisodeUnavailable {
                detail: format!(
                    "Episode {episode_number} is unavailable on {}",
                    provider.manifest.name
                ),
            })?;
        if matches.next().is_some() {
            return Err(ExtensionError::EpisodeUnavailable {
                detail: format!(
                    "Episode {episode_number} is ambiguous on {}",
                    provider.manifest.name
                ),
            });
        }
        (resolved_match, target_ep)
    };
    if prefs.audio == AudioVariant::Sub && !target_ep.has_sub {
        return Err(ExtensionError::AudioUnavailable {
            detail: format!("SUB is unavailable on {}", provider.manifest.name),
        });
    }
    if prefs.audio == AudioVariant::Dub && !target_ep.has_dub {
        return Err(ExtensionError::AudioUnavailable {
            detail: format!("DUB is unavailable on {}", provider.manifest.name),
        });
    }

    let stream_budget = remaining_for("get-streams")?;
    let ep_arg = serde_json::to_string(&target_ep).unwrap_or_else(|_| "{}".to_owned());
    let pref_arg = serde_json::to_string(prefs).unwrap_or_else(|_| "{}".to_owned());
    let (raw_streams, _) = runtime
        .call_json(
            &permit,
            provider.manifest.clone(),
            provider.script.clone(),
            provider.settings_json.clone(),
            "getStreams",
            ep_arg,
            Some(pref_arg),
            stream_budget,
            cancel.clone(),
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
            detail: format!(
                "No valid native {} streams from {}",
                prefs.audio.as_str(),
                provider.manifest.name
            ),
        });
    }

    let elapsed = started.elapsed().as_millis() as u64;
    network.record_outcome(&provider.manifest.id, true, elapsed, None);
    if al_id > 0 {
        cache.put_streams(
            &stream_key,
            &provider.manifest.id,
            &provider.manifest.version,
            &sources,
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
    required_episode_id: Option<&str>,
    episode_hint: Option<&EpisodeLookupHint>,
    force_refresh: bool,
    prefs: StreamPreferences,
    runtime: Arc<ExtensionRuntimeHost>,
    cache: Arc<ExtensionCache>,
    network: Arc<ExtensionNetworkBridge>,
    scheduler: Arc<PriorityScheduler>,
    priority: TaskPriority,
    cancel: CancelHandle,
    per_provider_timeout: Duration,
    allow_loopback_tests: bool,
    trace_id: u64,
    report: Option<&(dyn Fn(DiscoveryUpdate) + Send + Sync)>,
) -> DiscoveryResult {
    let started = Instant::now();
    let deadline = tokio::time::Instant::now() + per_provider_timeout;
    let winner_key = query
        .anilist_id
        .map(|id| ExtensionCacheKey::winner(id, prefs.audio));
    let winner_id = winner_key
        .as_ref()
        .and_then(|key| cache.get::<String>(CacheNamespace::Winner, key));
    let mut ranked = rank_providers(providers, preferred_id, winner_id.as_deref(), &network);
    if required_episode_id.is_some() {
        ranked.retain(|provider| Some(provider.manifest.id.as_str()) == preferred_id);
    }

    // Admit preferred and recently successful providers in ranked order. Only a
    // small window of contenders can queue; the scheduler bounds real execution.
    let mut providers = stream::iter(ranked.into_iter().map(|provider| {
        let query = &query;
        let prefs = &prefs;
        let runtime = &runtime;
        let cache = &cache;
        let network = &network;
        let scheduler = &scheduler;
        let cancel = cancel.clone();
        async move {
            let started = Instant::now();
            let id = &provider.manifest.id;
            let result = tokio::time::timeout_at(
                deadline,
                latency::measure(
                    trace_id,
                    "streams",
                    resolve_single_provider_streams(
                        &provider,
                        query,
                        episode_number,
                        required_episode_id,
                        force_refresh,
                        prefs,
                        runtime,
                        cache,
                        episode_hint,
                        network,
                        scheduler,
                        priority,
                        cancel,
                        per_provider_timeout,
                        allow_loopback_tests,
                    ),
                ),
            )
            .await
            .unwrap_or_else(|_| {
                Err(ExtensionError::Timeout {
                    detail: "Provider source lookup exceeded its deadline".to_owned(),
                })
            });
            let latency_ms = started.elapsed().as_millis() as u64;
            let title_key = query
                .anilist_id
                .map(|al| format!("al:{al}"))
                .unwrap_or_else(|| query.title.to_ascii_lowercase());
            let (matched, sources, error_kind, error_message) = match result {
                Ok((matched, sources, _)) => {
                    network.record_playback_outcome(id, &title_key, true);
                    (Some(matched), sources, None, None)
                }
                Err(error) => {
                    let label = error_kind_label(&error).to_owned();
                    let message = error.to_string();
                    // Do not double-count failures already recorded by network_bridge, and never
                    // penalize provider health for cancellations, queue congestion, empty content,
                    // or upstream Retry-After rejections.
                    match &error {
                        ExtensionError::Timeout { .. }
                        | ExtensionError::InitFailed { .. }
                        | ExtensionError::MemoryLimit { .. }
                        | ExtensionError::IntegrityMismatch { .. } => {
                            network.record_outcome(id, false, latency_ms, Some(message.clone()));
                        }
                        ExtensionError::UnsupportedMedia { .. } => {
                            network.record_playback_outcome(id, &title_key, false);
                        }
                        _ => {}
                    }
                    (None, Vec::new(), Some(label), Some(message))
                }
            };
            let outcome = ProviderDiscoveryOutcome {
                provider_id: provider.manifest.id,
                provider_name: provider.manifest.name,
                succeeded: error_kind.is_none(),
                source_count: sources.len() as u32,
                latency_ms,
                error_kind,
                error_message,
            };
            (outcome, matched, sources, provider.manifest.version)
        }
    }))
    .buffer_unordered((scheduler.stats().max_workers as usize + 1).max(2));

    let mut all_sources = Vec::new();
    let mut seen = HashSet::new();
    let mut outcomes = Vec::new();
    let mut first_match = None;
    let mut first_source_ms = None;
    loop {
        let cancelled = std::pin::pin!(cancel.cancelled());
        let result = futures_util::future::select(cancelled, providers.next()).await;
        let futures_util::future::Either::Right((
            Some((outcome, matched, sources, provider_version)),
            _,
        )) = result
        else {
            break;
        };
        let sources: Vec<_> = sources
            .into_iter()
            .filter(|source| seen.insert((source.provider_id.clone(), source.url.clone())))
            .collect();
        if first_source_ms.is_none() && !sources.is_empty() {
            first_match = matched;
            first_source_ms = Some(started.elapsed().as_millis() as u64);
            if let Some(key) = winner_key.as_ref() {
                cache.put(
                    CacheNamespace::Winner,
                    key,
                    &outcome.provider_id,
                    &provider_version,
                    &outcome.provider_id,
                    WINNER_TTL,
                );
            }
        }
        if let Some(report) = report {
            report(DiscoveryUpdate {
                outcome: outcome.clone(),
                sources: sources.clone(),
            });
        }
        all_sources.extend(sources);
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
        ExtensionError::RepositoryFailed { .. } => "RepositoryFailed",
        ExtensionError::QueueFull { .. } => "QueueFull",
        ExtensionError::Cancelled { .. } => "Cancelled",
        ExtensionError::Internal { .. } => "Internal",
    }
}

pub const NO_EXTENSIONS_ENABLED_MESSAGE: &str =
    "No playback extensions are enabled. Add and trust an extension in Settings → Extensions.";

pub fn is_movie_or_single_format(format: Option<&str>, episode_count_hint: Option<u32>) -> bool {
    match format.map(|f| f.trim().to_ascii_uppercase()).as_deref() {
        Some("MOVIE") => true,
        Some("OVA" | "SPECIAL" | "ONA") if episode_count_hint == Some(1) => true,
        _ => false,
    }
}

pub fn episode_request_key(base_key: &str, provider_id: &str) -> String {
    format!("{base_key}|{provider_id}")
}

#[allow(clippy::too_many_arguments)]
pub fn map_discovered_episodes(
    anilist_id: u32,
    anime_title: &str,
    format: Option<&str>,
    duration_minutes: Option<u32>,
    provider_id: &str,
    provider_name: &str,
    raw_episodes: &[ExtensionEpisode],
    catalog_reference: Option<u64>,
) -> Vec<DiscoveredEpisodeItem> {
    let is_single = is_movie_or_single_format(format, None);
    let duration_ms = duration_minutes
        .filter(|m| *m > 0)
        .map(|m| m as u64 * 60_000);
    let mut number_counts = std::collections::HashMap::<u32, usize>::new();
    for ep in raw_episodes {
        *number_counts.entry(ep.number).or_insert(0) += 1;
    }
    let mut sorted: Vec<&ExtensionEpisode> = raw_episodes.iter().collect();
    sorted.sort_by(|a, b| a.number.cmp(&b.number).then_with(|| a.id.cmp(&b.id)));
    let mut out = Vec::with_capacity(sorted.len());
    for ep in sorted {
        let ep_num = if ep.number == 0 && is_single && raw_episodes.len() == 1 {
            1
        } else {
            ep.number
        };
        if ep_num == 0 || ep.id.trim().is_empty() {
            continue;
        }
        let base_key = format!("al-{anilist_id}-ep-{ep_num}");
        let key = if number_counts.get(&ep.number).copied().unwrap_or(0) == 1 {
            base_key
        } else {
            format!("{base_key}-{}", ep.id)
        };
        let title = ep
            .title
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_owned)
            .unwrap_or_else(|| {
                if is_single {
                    if anime_title.trim().is_empty() {
                        "Movie".to_owned()
                    } else {
                        anime_title.trim().to_owned()
                    }
                } else {
                    format!("Episode {ep_num}")
                }
            });
        let thumbnail_url = ep
            .thumbnail_url
            .as_deref()
            .map(str::trim)
            .filter(|s| s.starts_with("https://"))
            .map(str::to_owned);
        let release_label = ep
            .release_info
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_owned);
        out.push(DiscoveredEpisodeItem {
            key,
            number: ep_num,
            title,
            thumbnail_url,
            duration_ms,
            release_label,
            has_sub: ep.has_sub,
            has_dub: ep.has_dub,
            provider_id: provider_id.to_owned(),
            provider_name: provider_name.to_owned(),
            provider_episode_id: ep.id.clone(),
            catalog_reference,
        });
    }
    out
}

pub struct ClassifiedEpisodeError {
    pub kind: String,
    pub title: String,
    pub message: String,
    pub can_retry: bool,
    pub open_settings: bool,
}

pub fn is_retryable_extension_error(err: &ExtensionError) -> bool {
    matches!(
        err,
        ExtensionError::NetworkTimeout { .. }
            | ExtensionError::Timeout { .. }
            | ExtensionError::RateLimited { .. }
            | ExtensionError::QueueFull { .. }
            | ExtensionError::ProviderUnavailable { .. }
    )
}

pub fn classify_non_retryable_episode_error(
    provider_name: &str,
    err: &ExtensionError,
) -> Option<ClassifiedEpisodeError> {
    match err {
        ExtensionError::InitFailed { detail } => Some(ClassifiedEpisodeError {
            kind: "InitFailed".to_owned(),
            title: "Extension failed to initialize".to_owned(),
            message: format!(
                "{provider_name} failed to start: {detail}. Update or reinstall it in Settings → Extensions."
            ),
            can_retry: false,
            open_settings: true,
        }),
        ExtensionError::PermissionViolation { detail } => Some(ClassifiedEpisodeError {
            kind: "PermissionViolation".to_owned(),
            title: "Permission denied".to_owned(),
            message: format!("{provider_name} attempted an unauthorized request: {detail}."),
            can_retry: false,
            open_settings: true,
        }),
        ExtensionError::InvalidManifest { detail } => Some(ClassifiedEpisodeError {
            kind: "InvalidManifest".to_owned(),
            title: "Invalid extension manifest".to_owned(),
            message: format!("{provider_name} has an invalid manifest: {detail}."),
            can_retry: false,
            open_settings: true,
        }),
        ExtensionError::IncompatibleSdk { detail } => Some(ClassifiedEpisodeError {
            kind: "IncompatibleSdk".to_owned(),
            title: "Incompatible extension SDK".to_owned(),
            message: format!("{provider_name} requires a different SDK version: {detail}."),
            can_retry: false,
            open_settings: true,
        }),
        ExtensionError::Untrusted { .. } => Some(ClassifiedEpisodeError {
            kind: "Untrusted".to_owned(),
            title: "Extension not trusted".to_owned(),
            message: format!(
                "{provider_name} is untrusted and disabled. Trust its repository in Settings → Extensions."
            ),
            can_retry: false,
            open_settings: true,
        }),
        ExtensionError::MemoryLimit { .. } => Some(ClassifiedEpisodeError {
            kind: "MemoryLimit".to_owned(),
            title: "Extension memory limit exceeded".to_owned(),
            message: format!("{provider_name} exceeded the runtime memory limit."),
            can_retry: true,
            open_settings: true,
        }),
        ExtensionError::IntegrityMismatch { detail } => Some(ClassifiedEpisodeError {
            kind: "IntegrityMismatch".to_owned(),
            title: "Extension integrity check failed".to_owned(),
            message: format!(
                "{provider_name} failed checksum verification: {detail}. Reinstall it in Settings → Extensions."
            ),
            can_retry: false,
            open_settings: true,
        }),
        ExtensionError::Internal { detail } => Some(ClassifiedEpisodeError {
            kind: "Internal".to_owned(),
            title: "Internal extension error".to_owned(),
            message: format!("{provider_name} hit an internal error: {detail}."),
            can_retry: true,
            open_settings: false,
        }),
        ExtensionError::AnimeNotFound { .. }
        | ExtensionError::EpisodeUnavailable { .. }
        | ExtensionError::AudioUnavailable { .. }
        | ExtensionError::Cancelled { .. } => None,
        other => Some(ClassifiedEpisodeError {
            kind: error_kind_label(other).to_owned(),
            title: "Extension error".to_owned(),
            message: other.to_string(),
            can_retry: true,
            open_settings: false,
        }),
    }
}

struct CancelHandlesGuard(Vec<CancelHandle>);

impl Drop for CancelHandlesGuard {
    fn drop(&mut self) {
        for handle in &self.0 {
            handle.cancel();
        }
    }
}

struct ProviderCancelGuard<F: Fn(&str, &CancelHandle)> {
    per_key: String,
    handle: CancelHandle,
    clear: Arc<F>,
}

impl<F: Fn(&str, &CancelHandle)> Drop for ProviderCancelGuard<F> {
    fn drop(&mut self) {
        self.handle.cancel();
        (self.clear)(&self.per_key, &self.handle);
    }
}

#[allow(clippy::too_many_arguments)]
pub async fn discover_episodes_concurrently(
    request: EpisodeDiscoveryRequest,
    providers: Vec<EnabledExtension>,
    operation_generation: u64,
    deadline: Arc<std::sync::Mutex<Instant>>,
    promoted: Arc<std::sync::atomic::AtomicBool>,
    runtime: Arc<ExtensionRuntimeHost>,
    cache: Arc<ExtensionCache>,
    network: Arc<ExtensionNetworkBridge>,
    scheduler: Arc<PriorityScheduler>,
    op_cancel: CancelHandle,
    mut expand_rx: Option<tokio::sync::watch::Receiver<bool>>,
    pinned_matches: std::collections::HashMap<String, AnimeMatch>,
    register_provider_cancel: impl Fn(&str, CancelHandle) + Send + Sync + 'static,
    clear_provider_cancel: impl Fn(&str, &CancelHandle) + Send + Sync + 'static,
    on_provider_ready: impl Fn(&str),
    on_provider_failed: impl Fn(&str, &ExtensionError),
) -> EpisodeDiscoverySnapshot {
    let started = Instant::now();
    let is_single = is_movie_or_single_format(request.query.format.as_deref(), None);
    let status_upper = request
        .anime_status
        .as_deref()
        .map(|s| s.trim().to_ascii_uppercase())
        .unwrap_or_default();
    let clear_cb = Arc::new(clear_provider_cancel);

    let empty_base = |status: EpisodeAvailabilityStatus, message: String, has_ext: bool| {
        EpisodeDiscoverySnapshot {
            request_key: request.request_key.clone(),
            operation_generation,
            status,
            status_message: message,
            anime_match: None,
            episodes: Vec::new(),
            is_movie_or_single: is_single,
            active_provider_id: None,
            active_provider_name: None,
            has_enabled_extensions: has_ext,
            available_provider_ids: Vec::new(),
            available_provider_names: Vec::new(),
            cache_freshness: EpisodeCacheFreshness::None,
            is_initializing: false,
            error_title: None,
            error_kind: None,
            can_retry: false,
            open_extensions_settings: false,
            provider_outcomes: Vec::new(),
            cancelled: false,
            first_catalog_ms: None,
            total_ms: started.elapsed().as_millis() as u64,
        }
    };

    if status_upper == "NOT_YET_RELEASED" {
        return empty_base(
            EpisodeAvailabilityStatus::NotYetAired,
            "This title has not aired yet.".to_owned(),
            !providers.is_empty(),
        );
    }

    if providers.is_empty() {
        return empty_base(
            EpisodeAvailabilityStatus::Unavailable,
            NO_EXTENSIONS_ENABLED_MESSAGE.to_owned(),
            false,
        );
    }

    // Order eligible providers: preferred first, then health tier, priority, and ID.
    let ranked = rank_providers(
        providers,
        request.preferred_provider_id.as_deref(),
        None,
        &network,
    );
    let all_provider_ids: Vec<String> = ranked.iter().map(|p| p.manifest.id.clone()).collect();
    let all_provider_names: Vec<String> = ranked.iter().map(|p| p.manifest.name.clone()).collect();
    let anilist_id = request.query.anilist_id.unwrap_or(0);

    // Check fast in-memory/disk cache across ranked providers before launching worker tasks.
    if !request.force_refresh && anilist_id > 0 {
        for provider in &ranked {
            if let Some((matched, episodes, freshness)) =
                cached_provider_episodes_with_freshness(provider, &request.query, &cache, false)
                && !episodes.is_empty()
            {
                let reference =
                    cache.remember_episode_reference(provider, &request.query, &matched, &episodes);
                let items = map_discovered_episodes(
                    anilist_id,
                    &request.query.title,
                    request.query.format.as_deref(),
                    request.duration_minutes,
                    &provider.manifest.id,
                    &provider.manifest.name,
                    &episodes,
                    reference,
                );
                if !items.is_empty() {
                    latency::add(Metric::MappingHit, 1);
                    latency::add(Metric::EpisodesHit, 1);
                    latency::set_outcome("cache-hit");
                    return EpisodeDiscoverySnapshot {
                        request_key: request.request_key.clone(),
                        operation_generation,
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
                        available_provider_ids: all_provider_ids,
                        available_provider_names: all_provider_names,
                        cache_freshness: match freshness {
                            CacheFreshness::Fresh => EpisodeCacheFreshness::Fresh,
                            CacheFreshness::Stale => EpisodeCacheFreshness::Stale,
                        },
                        is_initializing: false,
                        error_title: None,
                        error_kind: None,
                        can_retry: false,
                        open_extensions_settings: false,
                        provider_outcomes: vec![ProviderDiscoveryOutcome {
                            provider_id: provider.manifest.id.clone(),
                            provider_name: provider.manifest.name.clone(),
                            succeeded: true,
                            source_count: episodes.len() as u32,
                            latency_ms: started.elapsed().as_millis() as u64,
                            error_kind: None,
                            error_message: None,
                        }],
                        cancelled: false,
                        first_catalog_ms: Some(started.elapsed().as_millis() as u64),
                        total_ms: started.elapsed().as_millis() as u64,
                    };
                }
            }
        }
    }

    let (initial_providers, mut pending_extras): (Vec<_>, Vec<_>) = if request.speculative
        && !promoted.load(std::sync::atomic::Ordering::Acquire)
        && expand_rx.as_ref().is_some_and(|rx| !*rx.borrow())
        && ranked.len() > 1
    {
        let mut iter = ranked.into_iter();
        let first = iter.next().into_iter().collect();
        let rest = iter.collect();
        (first, rest)
    } else {
        (ranked, Vec::new())
    };

    let mut cancel_guard = CancelHandlesGuard(Vec::new());
    let mut active_futures = futures_util::stream::FuturesUnordered::new();

    let spawn_provider = |provider: EnabledExtension,
                          active_futures: &mut futures_util::stream::FuturesUnordered<_>,
                          cancel_guard: &mut CancelHandlesGuard| {
        let provider_id = provider.manifest.id.clone();
        let provider_name = provider.manifest.name.clone();
        let per_key = episode_request_key(&request.request_key, &provider_id);
        let cancel = CancelHandle::new_in_group(Arc::clone(&promoted));
        register_provider_cancel(&per_key, cancel.clone());
        cancel_guard.0.push(cancel.clone());
        let reg_guard = ProviderCancelGuard {
            per_key: per_key.clone(),
            handle: cancel.clone(),
            clear: Arc::clone(&clear_cb),
        };

        let pinned = pinned_matches.get(&provider_id).cloned();
        let query = request.query.clone();
        let runtime = Arc::clone(&runtime);
        let cache = Arc::clone(&cache);
        let scheduler = Arc::clone(&scheduler);
        let deadline = Arc::clone(&deadline);
        let promoted = Arc::clone(&promoted);
        let base_priority = request.priority;
        let force_refresh = request.force_refresh && pinned.is_none();
        let trace_id = request.trace_id;
        let started_p = Instant::now();

        active_futures.push(latency::measure(trace_id, "episodes", async move {
            let _reg_guard = reg_guard;
            latency::set_provider(&provider_id);
            let res: Result<(AnimeMatch, Vec<ExtensionEpisode>), ExtensionError> = async {
                if let Some(ref p) = pinned
                    && anilist_id > 0
                {
                    let map_k = mapping_key(&provider, &query);
                    cache.put_with_stale(
                        CacheNamespace::Mappings,
                        &map_k,
                        &provider.manifest.id,
                        &provider.manifest.version,
                        p,
                        MAPPING_TTL,
                        MAPPING_STALE_GRACE,
                    );
                }
                let effective_priority = if promoted.load(std::sync::atomic::Ordering::Acquire) {
                    TaskPriority::High
                } else {
                    base_priority
                };
                // Acquire permit honoring any dynamic foreground deadline extension.
                let permit = loop {
                    let dl = *deadline.lock().unwrap_or_else(|e| e.into_inner());
                    let remaining_queue = dl.saturating_duration_since(Instant::now());
                    if remaining_queue.is_zero() {
                        latency::add(Metric::TimeoutScheduler, 1);
                        latency::set_outcome("timeout-scheduler");
                        return Err(ExtensionError::Timeout {
                            detail: "Episode lookup timed out waiting for worker (stage=scheduler-queue)".to_owned(),
                        });
                    }
                    match tokio::time::timeout(
                        remaining_queue,
                        scheduler.acquire_for(
                            Some(&provider_id),
                            effective_priority,
                            cancel.clone(),
                        ),
                    )
                    .await
                    {
                        Ok(res) => break res?,
                        Err(_) => {
                            let updated_dl = *deadline.lock().unwrap_or_else(|e| e.into_inner());
                            if updated_dl > dl && updated_dl > Instant::now() {
                                continue;
                            }
                            latency::add(Metric::TimeoutScheduler, 1);
                            latency::set_outcome("timeout-scheduler");
                            return Err(ExtensionError::Timeout {
                                detail: "Episode lookup timed out waiting for worker (stage=scheduler-queue)".to_owned(),
                            });
                        }
                    }
                };
                if cancel.is_cancelled() {
                    latency::add(Metric::CancelledCount, 1);
                    latency::set_outcome("cancelled");
                    return Err(ExtensionError::Cancelled {
                        detail: "Episode lookup cancelled before execution".to_owned(),
                    });
                }
                let remaining_exec = deadline
                    .lock()
                    .unwrap_or_else(|e| e.into_inner())
                    .saturating_duration_since(Instant::now());
                if remaining_exec.is_zero() {
                    latency::add(Metric::TimeoutRuntime, 1);
                    latency::set_outcome("timeout-runtime");
                    return Err(ExtensionError::Timeout {
                        detail: "Episode lookup timed out (stage=provider-exec)".to_owned(),
                    });
                }
                load_provider_episodes_with_deadline(
                    &provider,
                    &query,
                    &runtime,
                    &cache,
                    &permit,
                    cancel.clone(),
                    Arc::clone(&deadline),
                    force_refresh,
                )
                .await
            }
            .await;
            let latency_ms = started_p.elapsed().as_millis() as u64;
            (provider, provider_name, res, latency_ms)
        }));
    };

    for provider in initial_providers {
        spawn_provider(provider, &mut active_futures, &mut cancel_guard);
    }

    let mut outcomes = Vec::new();
    let mut retryable_error: Option<String> = None;
    let mut non_retryable_error: Option<ClassifiedEpisodeError> = None;
    let mut matched_without_episodes: Option<String> = None;
    let mut expanded = pending_extras.is_empty();

    loop {
        if op_cancel.is_cancelled() {
            return EpisodeDiscoverySnapshot {
                request_key: request.request_key,
                operation_generation,
                status: EpisodeAvailabilityStatus::Unavailable,
                status_message: "Cancelled".to_owned(),
                anime_match: None,
                episodes: Vec::new(),
                is_movie_or_single: is_single,
                active_provider_id: None,
                active_provider_name: None,
                has_enabled_extensions: true,
                available_provider_ids: all_provider_ids,
                available_provider_names: all_provider_names,
                cache_freshness: EpisodeCacheFreshness::None,
                is_initializing: false,
                error_title: None,
                error_kind: Some("Cancelled".to_owned()),
                can_retry: true,
                open_extensions_settings: false,
                provider_outcomes: outcomes,
                cancelled: true,
                first_catalog_ms: None,
                total_ms: started.elapsed().as_millis() as u64,
            };
        }

        // Pull any late foreground promotion expansion immediately if queued.
        if !expanded
            && (promoted.load(std::sync::atomic::Ordering::Acquire)
                || expand_rx.as_ref().is_some_and(|rx| *rx.borrow()))
        {
            expanded = true;
            for provider in pending_extras.drain(..) {
                spawn_provider(provider, &mut active_futures, &mut cancel_guard);
            }
        }

        let next_item = if !expanded && let Some(ref mut rx) = expand_rx {
            let expand_event = {
                let cancel_fut = std::pin::pin!(op_cancel.cancelled());
                let next_fut = std::pin::pin!(active_futures.next());
                let expand_fut = std::pin::pin!(rx.changed());
                match futures_util::future::select(
                    cancel_fut,
                    futures_util::future::select(expand_fut, next_fut),
                )
                .await
                {
                    futures_util::future::Either::Left(_) => None,
                    futures_util::future::Either::Right((
                        futures_util::future::Either::Left((_, _)),
                        _,
                    )) => Some(Err(())),
                    futures_util::future::Either::Right((
                        futures_util::future::Either::Right((item, _)),
                        _,
                    )) => Some(Ok(item)),
                }
            };
            match expand_event {
                None => continue,
                Some(Err(())) => {
                    if *rx.borrow() || promoted.load(std::sync::atomic::Ordering::Acquire) {
                        expanded = true;
                        for provider in pending_extras.drain(..) {
                            spawn_provider(provider, &mut active_futures, &mut cancel_guard);
                        }
                    }
                    continue;
                }
                Some(Ok(item)) => item,
            }
        } else {
            let cancel_fut = std::pin::pin!(op_cancel.cancelled());
            let next_fut = std::pin::pin!(active_futures.next());
            match futures_util::future::select(cancel_fut, next_fut).await {
                futures_util::future::Either::Left(_) => continue,
                futures_util::future::Either::Right((item, _)) => item,
            }
        };

        let Some((provider, provider_name, result, latency_ms)) = next_item else {
            break;
        };

        match result {
            Ok((matched, episodes)) => {
                on_provider_ready(&provider.manifest.id);
                let reference =
                    cache.remember_episode_reference(&provider, &request.query, &matched, &episodes);
                let items = map_discovered_episodes(
                    anilist_id,
                    &request.query.title,
                    request.query.format.as_deref(),
                    request.duration_minutes,
                    &provider.manifest.id,
                    &provider_name,
                    &episodes,
                    reference,
                );
                outcomes.push(ProviderDiscoveryOutcome {
                    provider_id: provider.manifest.id.clone(),
                    provider_name: provider_name.clone(),
                    succeeded: true,
                    source_count: items.len() as u32,
                    latency_ms,
                    error_kind: None,
                    error_message: None,
                });
                if !items.is_empty() {
                    let elapsed_ms = started.elapsed().as_millis() as u64;
                    // Dropping `active_futures` and `cancel_guard` cancels and unregisters all losing providers immediately.
                    return EpisodeDiscoverySnapshot {
                        request_key: request.request_key,
                        operation_generation,
                        status: EpisodeAvailabilityStatus::Available,
                        status_message: format!(
                            "{} episode(s) ready via {}",
                            items.len(),
                            provider_name
                        ),
                        anime_match: Some(matched),
                        episodes: items,
                        is_movie_or_single: is_single,
                        active_provider_id: Some(provider.manifest.id),
                        active_provider_name: Some(provider_name),
                        has_enabled_extensions: true,
                        available_provider_ids: all_provider_ids,
                        available_provider_names: all_provider_names,
                        cache_freshness: EpisodeCacheFreshness::Fresh,
                        is_initializing: false,
                        error_title: None,
                        error_kind: None,
                        can_retry: false,
                        open_extensions_settings: false,
                        provider_outcomes: outcomes,
                        cancelled: false,
                        first_catalog_ms: Some(elapsed_ms),
                        total_ms: elapsed_ms,
                    };
                }
                matched_without_episodes = Some(provider_name);
            }
            Err(err) => {
                on_provider_failed(&provider.manifest.id, &err);
                let kind_label = error_kind_label(&err).to_owned();
                let msg = err.to_string();
                outcomes.push(ProviderDiscoveryOutcome {
                    provider_id: provider.manifest.id.clone(),
                    provider_name: provider_name.clone(),
                    succeeded: false,
                    source_count: 0,
                    latency_ms,
                    error_kind: Some(kind_label),
                    error_message: Some(msg.clone()),
                });
                if is_retryable_extension_error(&err) {
                    retryable_error = Some(format!("{provider_name}: {msg}"));
                } else if let Some(classified) =
                    classify_non_retryable_episode_error(&provider_name, &err)
                    && non_retryable_error.is_none()
                {
                    non_retryable_error = Some(classified);
                }
            }
        }
    }

    let total_ms = started.elapsed().as_millis() as u64;
    if let Some(msg) = retryable_error {
        return EpisodeDiscoverySnapshot {
            request_key: request.request_key,
            operation_generation,
            status: EpisodeAvailabilityStatus::RetryableError,
            status_message: msg,
            anime_match: None,
            episodes: Vec::new(),
            is_movie_or_single: is_single,
            active_provider_id: None,
            active_provider_name: None,
            has_enabled_extensions: true,
            available_provider_ids: all_provider_ids,
            available_provider_names: all_provider_names,
            cache_freshness: EpisodeCacheFreshness::None,
            is_initializing: false,
            error_title: Some("Temporary provider error".to_owned()),
            error_kind: None,
            can_retry: true,
            open_extensions_settings: false,
            provider_outcomes: outcomes,
            cancelled: false,
            first_catalog_ms: None,
            total_ms,
        };
    }
    if let Some(classified) = non_retryable_error {
        return EpisodeDiscoverySnapshot {
            request_key: request.request_key,
            operation_generation,
            status: EpisodeAvailabilityStatus::Unavailable,
            status_message: classified.message,
            anime_match: None,
            episodes: Vec::new(),
            is_movie_or_single: is_single,
            active_provider_id: None,
            active_provider_name: None,
            has_enabled_extensions: true,
            available_provider_ids: all_provider_ids,
            available_provider_names: all_provider_names,
            cache_freshness: EpisodeCacheFreshness::None,
            is_initializing: false,
            error_title: Some(classified.title),
            error_kind: Some(classified.kind),
            can_retry: classified.can_retry,
            open_extensions_settings: classified.open_settings,
            provider_outcomes: outcomes,
            cancelled: false,
            first_catalog_ms: None,
            total_ms,
        };
    }
    let empty_message = if let Some(name) = matched_without_episodes {
        format!("Matched on {name}, but no episodes are published yet.")
    } else if status_upper == "RELEASING"
        && let Some(next_ep) = request.next_airing_episode
    {
        format!("Not yet available from enabled extensions. Episode {next_ep} airs soon.")
    } else {
        "No enabled extension matched this title.".to_owned()
    };
    EpisodeDiscoverySnapshot {
        request_key: request.request_key,
        operation_generation,
        status: EpisodeAvailabilityStatus::Unavailable,
        status_message: empty_message,
        anime_match: None,
        episodes: Vec::new(),
        is_movie_or_single: is_single,
        active_provider_id: None,
        active_provider_name: None,
        has_enabled_extensions: true,
        available_provider_ids: all_provider_ids,
        available_provider_names: all_provider_names,
        cache_freshness: EpisodeCacheFreshness::None,
        is_initializing: false,
        error_title: None,
        error_kind: None,
        can_retry: false,
        open_extensions_settings: false,
        provider_outcomes: outcomes,
        cancelled: false,
        first_catalog_ms: None,
        total_ms,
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
            confidence: None,
            is_pinned: false,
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
