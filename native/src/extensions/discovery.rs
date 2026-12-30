use crate::extensions::cache::{
    CacheNamespace, EPISODE_TTL, ExtensionCache, ExtensionCacheKey, MAPPING_TTL, WINNER_TTL,
    unix_ms,
};
use crate::extensions::latency::{self, Metric};
use crate::extensions::network_bridge::ExtensionNetworkBridge;
use crate::extensions::runtime::ExtensionRuntimeHost;
use crate::extensions::scheduler::{CancelHandle, PriorityScheduler, WorkerPermit};
use crate::extensions::security::validate_media_url;
use crate::extensions::types::{
    AnimeMatch, AnimeQuery, AudioVariant, DiscoveryResult, DiscoveryUpdate, EpisodeLookupHint,
    ExtensionEpisode, ExtensionError, ExtensionManifest, PlaybackSource, ProviderDiscoveryOutcome,
    ProviderHealthStatus, StreamPreferences, StreamTransport, SubtitleTrack, TaskPriority,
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

fn mapping_key(provider: &EnabledExtension, query: &AnimeQuery) -> String {
    ExtensionCacheKey::mapping(
        &provider.manifest.id,
        &provider.manifest.version,
        query.anilist_id.unwrap_or(0),
        query.season,
        &provider.settings_json,
    )
}

fn episodes_key(provider: &EnabledExtension, matched: &AnimeMatch) -> String {
    ExtensionCacheKey::episodes(
        &provider.manifest.id,
        &provider.manifest.version,
        &matched.provider_anime_id,
        &provider.settings_json,
    )
}

fn cached_mapping(
    provider: &EnabledExtension,
    query: &AnimeQuery,
    cache: &ExtensionCache,
) -> Option<AnimeMatch> {
    query.anilist_id.filter(|id| *id > 0)?;
    cache
        .get_mapping(&mapping_key(provider, query))
        .filter(|matched| anime_match_is_compatible(query, matched))
}

pub fn cached_provider_episodes(
    provider: &EnabledExtension,
    query: &AnimeQuery,
    cache: &ExtensionCache,
) -> Option<(AnimeMatch, Vec<ExtensionEpisode>)> {
    let matched = cached_mapping(provider, query, cache)?;
    cache
        .get_episodes(&episodes_key(provider, &matched))
        .map(|episodes| (matched, episodes))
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
    let deadline = Instant::now() + per_provider_timeout;
    let remaining_for = |stage: &str| -> Result<Duration, ExtensionError> {
        let left = deadline.saturating_duration_since(Instant::now());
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
    if force_refresh && al_id > 0 {
        cache.invalidate_episode_references(&provider.manifest.id, Some(al_id));
        cache.invalidate_episode_streams(provider, al_id);
        if let Some(previous) = cached_mapping(provider, query, cache) {
            cache.remove(CacheNamespace::Episodes, &episodes_key(provider, &previous));
        }
        cache.remove(CacheNamespace::Mappings, &map_key);
        cache.remove(CacheNamespace::Mappings, &missing_key);
    }
    let resolved_match = if let Some(hit) = cached_mapping(provider, query, cache) {
        latency::add(Metric::MappingHit, 1);
        hit
    } else {
        if al_id > 0 && cache.get::<bool>(CacheNamespace::Mappings, &missing_key) == Some(true) {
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
        let matched: Option<AnimeMatch> =
            serde_json::from_str(&raw).map_err(|_| ExtensionError::AnimeNotFound {
                detail: format!("{} returned invalid anime match", provider.manifest.name),
            })?;
        let Some(matched) = matched else {
            if al_id > 0 {
                cache.put(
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
                serde_json::from_str(&raw).map_err(|_| ExtensionError::EpisodeUnavailable {
                    detail: format!("{} returned invalid episode list", provider.manifest.name),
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
            ExtensionCacheKey::stream(
                &provider.manifest.id,
                &provider.manifest.version,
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
            let health = network.health_snapshot(id);
            let result = if health.status == ProviderHealthStatus::Cooldown
                && preferred_id != Some(id.as_str())
            {
                Err(ExtensionError::RateLimited {
                    detail: format!(
                        "Cooling down ({}s remaining)",
                        health.cooldown_remaining_secs
                    ),
                })
            } else {
                tokio::time::timeout_at(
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
                })
            };
            let latency_ms = started.elapsed().as_millis() as u64;
            let (matched, sources, error_kind, error_message) = match result {
                Ok((matched, sources, _)) => (Some(matched), sources, None, None),
                Err(error) => {
                    let label = error_kind_label(&error).to_owned();
                    let message = error.to_string();
                    if !matches!(
                        error,
                        ExtensionError::Cancelled { .. }
                            | ExtensionError::AnimeNotFound { .. }
                            | ExtensionError::EpisodeUnavailable { .. }
                            | ExtensionError::AudioUnavailable { .. }
                            | ExtensionError::RateLimited { .. }
                            | ExtensionError::QueueFull { .. }
                    ) {
                        network.record_outcome(id, false, latency_ms, Some(message.clone()));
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
