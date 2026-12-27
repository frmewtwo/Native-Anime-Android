use crate::{
    cache,
    network::{self, CatalogError, Origin},
};
use serde::{Deserialize, Deserializer, Serialize};
use std::{
    collections::{HashSet, VecDeque},
    sync::Mutex,
    time::{Duration, Instant},
};
use unicode_normalization::UnicodeNormalization;

const DEFAULT_BASE_URL: &str = "https://anikotoapi.site";
const RECENT_PER_PAGE: u32 = 100;
const MAX_RECENT_PAGES_TO_SCAN: u32 = 12;
const CACHE_TTL: Duration = Duration::from_secs(15 * 60);
const MEMORY_CACHE_LIMIT: usize = 64;

static MEMORY_CACHE: Mutex<VecDeque<(String, Instant, serde_json::Value)>> =
    Mutex::new(VecDeque::new());

pub(crate) fn clear_memory_cache() {
    MEMORY_CACHE
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .clear();
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct AnikotoSeriesMatch {
    pub series_id: u32,
    pub anilist_id: Option<u32>,
    pub title: String,
    pub slug: String,
    pub sub_count: u32,
    pub dub_count: u32,
    pub total_episodes: Option<u32>,
    pub status: Option<String>,
    pub is_movie_or_single: bool,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct AnikotoEpisodeInfo {
    pub id: u32,
    pub number: u32,
    pub title: String,
    pub jp_title: Option<String>,
    pub has_sub: bool,
    pub has_dub: bool,
    pub updated_at: Option<String>,
    pub has_native_source: bool,
    pub has_embed_only: bool,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct AnikotoSeriesEpisodes {
    pub series: AnikotoSeriesMatch,
    pub episodes: Vec<AnikotoEpisodeInfo>,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Enum)]
pub enum AnikotoStreamKind {
    Hls,
    Mp4,
    Dash,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct AnikotoHeader {
    pub name: String,
    pub value: String,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct AnikotoTrackInfo {
    pub url: String,
    pub language: String,
    pub label: String,
    pub is_default: bool,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct AnikotoResolvedStream {
    pub url: String,
    pub kind: AnikotoStreamKind,
    pub audio: String,
    pub headers: Vec<AnikotoHeader>,
    pub subtitles: Vec<AnikotoTrackInfo>,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct AnikotoHealth {
    pub reachable: bool,
    pub catalog_count: u32,
    pub supports_native_streams: bool,
    pub status_message: String,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
struct RecentAnimeResponse {
    #[serde(default)]
    ok: bool,
    #[serde(default)]
    pagination: Option<Pagination>,
    #[serde(default)]
    data: Vec<RawAnime>,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
struct Pagination {
    #[serde(default, deserialize_with = "deserialize_opt_u32")]
    page: Option<u32>,
    #[serde(default, deserialize_with = "deserialize_opt_u32")]
    per_page: Option<u32>,
    #[serde(default, deserialize_with = "deserialize_opt_u32")]
    total: Option<u32>,
    #[serde(default, deserialize_with = "deserialize_opt_u32")]
    total_pages: Option<u32>,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
struct SeriesResponse {
    #[serde(default)]
    ok: bool,
    data: Option<SeriesData>,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
struct SeriesData {
    anime: RawAnime,
    #[serde(default)]
    episodes: Vec<RawEpisode>,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
struct RawAnime {
    #[serde(deserialize_with = "deserialize_u32")]
    id: u32,
    #[serde(default)]
    title: Option<String>,
    #[serde(default)]
    alternative: Option<String>,
    #[serde(default)]
    titles: Option<String>,
    #[serde(default)]
    native: Option<String>,
    #[serde(default)]
    slug: Option<String>,
    #[serde(default, deserialize_with = "deserialize_opt_u32")]
    is_sub: Option<u32>,
    #[serde(default, deserialize_with = "deserialize_opt_u32")]
    is_dub: Option<u32>,
    #[serde(default)]
    status: Option<String>,
    #[serde(default, deserialize_with = "deserialize_opt_u32")]
    episodes: Option<u32>,
    #[serde(default, deserialize_with = "deserialize_opt_u32")]
    ani_id: Option<u32>,
    #[serde(default, deserialize_with = "deserialize_opt_u16")]
    year: Option<u16>,
    #[serde(default)]
    terms_by_type: Option<TermsByType>,
}

#[derive(Clone, Debug, Default, Deserialize, Serialize)]
struct TermsByType {
    #[serde(default, rename = "type")]
    media_types: Vec<String>,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
struct RawEpisode {
    #[serde(deserialize_with = "deserialize_u32")]
    id: u32,
    #[serde(default, deserialize_with = "deserialize_opt_u32")]
    number: Option<u32>,
    #[serde(default)]
    title: Option<String>,
    #[serde(default)]
    jp_title: Option<String>,
    #[serde(default)]
    episode_embed_id: Option<serde_json::Value>,
    #[serde(default)]
    embed_url: Option<EmbedUrls>,
    #[serde(default)]
    updated_at: Option<String>,
    #[serde(default)]
    direct_stream_url: Option<String>,
    #[serde(default)]
    stream_url: Option<String>,
    #[serde(default)]
    sources: Option<serde_json::Value>,
    #[serde(default)]
    headers: Option<Vec<RawHeader>>,
    #[serde(default)]
    subtitles: Option<Vec<RawTrack>>,
}

#[derive(Clone, Debug, Default, Deserialize, Serialize)]
struct EmbedUrls {
    #[serde(default)]
    sub: Option<String>,
    #[serde(default)]
    dub: Option<String>,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
struct RawHeader {
    name: String,
    value: String,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
struct RawTrack {
    url: String,
    #[serde(default)]
    language: Option<String>,
    #[serde(default)]
    label: Option<String>,
    #[serde(default)]
    is_default: bool,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
struct RawSource {
    #[serde(default)]
    url: Option<String>,
    #[serde(default)]
    file: Option<String>,
    #[serde(default)]
    src: Option<String>,
    #[serde(default)]
    kind: Option<String>,
    #[serde(default, rename = "type")]
    media_type: Option<String>,
    #[serde(default)]
    audio: Option<String>,
    #[serde(default)]
    headers: Option<Vec<RawHeader>>,
    #[serde(default)]
    subtitles: Option<Vec<RawTrack>>,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
struct CachedSeriesPayload {
    result: AnikotoSeriesEpisodes,
    resolved_streams: Vec<EpisodeStreamCandidate>,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
struct EpisodeStreamCandidate {
    episode_id: u32,
    stream: AnikotoResolvedStream,
}

#[uniffi::export(async_runtime = "tokio")]
pub async fn check_anikoto_health() -> Result<AnikotoHealth, CatalogError> {
    check_anikoto_health_at(DEFAULT_BASE_URL, None).await
}

#[uniffi::export(async_runtime = "tokio")]
pub async fn lookup_anikoto_series(
    anilist_id: u32,
    title_hints: Vec<String>,
    season_year: Option<u16>,
    format: Option<String>,
) -> Result<Option<AnikotoSeriesMatch>, CatalogError> {
    lookup_anikoto_series_at(
        DEFAULT_BASE_URL,
        None,
        anilist_id,
        title_hints,
        season_year,
        format,
    )
    .await
}

#[uniffi::export(async_runtime = "tokio")]
pub async fn load_anikoto_episodes(series_id: u32) -> Result<AnikotoSeriesEpisodes, CatalogError> {
    load_anikoto_episodes_at(DEFAULT_BASE_URL, None, series_id)
        .await
        .map(|payload| payload.result)
}

#[uniffi::export(async_runtime = "tokio")]
pub async fn resolve_anikoto_stream(
    series_id: u32,
    episode_id: u32,
    anilist_id: u32,
    audio: String,
) -> Result<AnikotoResolvedStream, CatalogError> {
    resolve_anikoto_stream_at(
        DEFAULT_BASE_URL,
        None,
        series_id,
        episode_id,
        Some(anilist_id),
        audio,
    )
    .await
}

async fn check_anikoto_health_at(
    base_url: &str,
    custom: Option<(&reqwest::Client, &network::Budget)>,
) -> Result<AnikotoHealth, CatalogError> {
    let page = fetch_recent_page(base_url, custom, 1).await?;
    let total = page
        .pagination
        .as_ref()
        .and_then(|p| p.total)
        .unwrap_or(page.data.len() as u32);
    Ok(AnikotoHealth {
        reachable: true,
        catalog_count: total,
        supports_native_streams: false,
        status_message: format!(
            "AniKoto catalog reachable ({total} indexed titles; embed-only unless direct stream contract is supplied)"
        ),
    })
}

async fn lookup_anikoto_series_at(
    base_url: &str,
    custom: Option<(&reqwest::Client, &network::Budget)>,
    anilist_id: u32,
    title_hints: Vec<String>,
    season_year: Option<u16>,
    format: Option<String>,
) -> Result<Option<AnikotoSeriesMatch>, CatalogError> {
    let hints_fp = cache::fingerprint((&title_hints, season_year, &format));
    let lookup_key = format!("anikoto:lookup:v2:{base_url}:{anilist_id}:{hints_fp:016x}");
    let _gate = cache::request(&lookup_key).await;

    if let Some(hit) = read_memory_cache::<Option<AnikotoSeriesMatch>>(&lookup_key) {
        return Ok(hit);
    }
    if custom.is_none()
        && let Some((hit, _)) = cache::get::<Option<AnikotoSeriesMatch>>(&lookup_key).await
    {
        write_memory_cache(lookup_key, &hit);
        return Ok(hit);
    }

    let normalized_hints: HashSet<String> = title_hints
        .iter()
        .map(|h| normalize(h))
        .filter(|h| !h.is_empty())
        .collect();

    let mut fallback_matches = Vec::new();
    let mut complete = false;
    let mut page_num = 1u32;

    while page_num <= MAX_RECENT_PAGES_TO_SCAN {
        let response = fetch_recent_page(base_url, custom, page_num).await?;
        let total_pages = response
            .pagination
            .as_ref()
            .and_then(|p| p.total_pages)
            .unwrap_or(page_num);

        let mut exact = response
            .data
            .iter()
            .filter(|item| item.ani_id == Some(anilist_id) && anilist_id != 0);
        if let Some(item) = exact.next() {
            if exact.any(|other| other.id != item.id) {
                return Ok(None);
            }
            let matched = Some(item.to_match());
            write_memory_cache(lookup_key, &matched);
            return Ok(matched);
        }

        for item in &response.data {
            if matches_title_year_format(
                item,
                anilist_id,
                &normalized_hints,
                season_year,
                format.as_deref(),
            ) && !fallback_matches
                .iter()
                .any(|other: &AnikotoSeriesMatch| other.series_id == item.id)
            {
                fallback_matches.push(item.to_match());
            }
        }

        if response.data.is_empty() || page_num >= total_pages {
            complete = true;
            break;
        }
        page_num += 1;
    }

    Ok(if complete && fallback_matches.len() == 1 {
        fallback_matches.pop()
    } else {
        None
    })
}

async fn load_anikoto_episodes_at(
    base_url: &str,
    custom: Option<(&reqwest::Client, &network::Budget)>,
    series_id: u32,
) -> Result<CachedSeriesPayload, CatalogError> {
    if series_id == 0 {
        return Err(CatalogError::InvalidResponse);
    }
    let key = format!("anikoto:series-metadata:v2:{base_url}:{series_id}");
    let _gate = cache::request(&key).await;
    if let Some(result) = read_memory_cache(&key) {
        return Ok(CachedSeriesPayload {
            result,
            resolved_streams: Vec::new(),
        });
    }
    let mut payload = fetch_series_payload(base_url, custom, series_id).await?;
    write_memory_cache(key, &payload.result);
    payload.resolved_streams.clear();
    Ok(payload)
}

async fn fetch_series_payload(
    base_url: &str,
    custom: Option<(&reqwest::Client, &network::Budget)>,
    series_id: u32,
) -> Result<CachedSeriesPayload, CatalogError> {
    let url = format!("{}/series/{series_id}", base_url.trim_end_matches('/'));
    let response: SeriesResponse = get_json(url, custom).await?;
    if !response.ok && response.data.is_none() {
        return Err(CatalogError::Unavailable);
    }
    let data = response.data.ok_or(CatalogError::Unavailable)?;

    let series = data.anime.to_match();
    if series.series_id != series_id {
        return Err(CatalogError::InvalidResponse);
    }
    let is_single = series.is_movie_or_single && data.episodes.len() == 1;
    let mut episode_ids = HashSet::new();
    let mut episodes = Vec::with_capacity(data.episodes.len());
    let mut resolved_streams = Vec::new();

    for raw in data.episodes {
        if raw.id == 0 || !episode_ids.insert(raw.id) {
            return Err(CatalogError::InvalidResponse);
        }
        let Some(number) = raw
            .number
            .filter(|&number| number > 0)
            .or(is_single.then_some(1))
        else {
            continue;
        };
        let title = raw
            .title
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_owned)
            .unwrap_or_else(|| format!("Episode {number}"));
        let jp_title = raw
            .jp_title
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_owned);
        let updated_at = raw
            .updated_at
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_owned);

        let embed_sub = raw
            .embed_url
            .as_ref()
            .and_then(|e| e.sub.as_deref())
            .map(str::trim)
            .filter(|s| !s.is_empty());
        let embed_dub = raw
            .embed_url
            .as_ref()
            .and_then(|e| e.dub.as_deref())
            .map(str::trim)
            .filter(|s| !s.is_empty());

        let candidates = extract_direct_streams(&raw, embed_sub, embed_dub);
        let has_native_source = !candidates.is_empty();

        let has_sub = embed_sub.is_some()
            || candidates
                .iter()
                .any(|c| c.audio.eq_ignore_ascii_case("sub"));
        let has_dub = embed_dub.is_some()
            || candidates
                .iter()
                .any(|c| c.audio.eq_ignore_ascii_case("dub"));
        let has_embed_only = !has_native_source
            && (embed_sub.is_some()
                || embed_dub.is_some()
                || raw.episode_embed_id.as_ref().is_some_and(|v| !v.is_null()));

        for stream in candidates {
            resolved_streams.push(EpisodeStreamCandidate {
                episode_id: raw.id,
                stream,
            });
        }

        episodes.push(AnikotoEpisodeInfo {
            id: raw.id,
            number,
            title,
            jp_title,
            has_sub,
            has_dub,
            updated_at,
            has_native_source,
            has_embed_only,
        });
    }

    episodes.sort_by_key(|ep| (ep.number, ep.id));

    Ok(CachedSeriesPayload {
        result: AnikotoSeriesEpisodes { series, episodes },
        resolved_streams,
    })
}

async fn resolve_anikoto_stream_at(
    base_url: &str,
    custom: Option<(&reqwest::Client, &network::Budget)>,
    series_id: u32,
    episode_id: u32,
    anilist_id: Option<u32>,
    audio: String,
) -> Result<AnikotoResolvedStream, CatalogError> {
    let payload = fetch_series_payload(base_url, custom, series_id).await?;
    if let (Some(expected), Some(actual)) = (anilist_id, payload.result.series.anilist_id)
        && expected != actual
    {
        return Err(CatalogError::InvalidResponse);
    }
    let wanted_audio = audio.trim().to_ascii_lowercase();

    payload
        .resolved_streams
        .into_iter()
        .filter(|item| item.episode_id == episode_id)
        .map(|item| item.stream)
        .find(|stream| wanted_audio.is_empty() || stream.audio == wanted_audio)
        .ok_or(CatalogError::Unavailable)
}

async fn fetch_recent_page(
    base_url: &str,
    custom: Option<(&reqwest::Client, &network::Budget)>,
    page: u32,
) -> Result<RecentAnimeResponse, CatalogError> {
    let key = format!("anikoto:recent:v1:{base_url}:{page}:{RECENT_PER_PAGE}");
    let _gate = cache::request(&key).await;

    if let Some(hit) = read_memory_cache::<RecentAnimeResponse>(&key) {
        return Ok(hit);
    }
    if custom.is_none()
        && let Some((hit, _)) = cache::get::<RecentAnimeResponse>(&key).await
    {
        write_memory_cache(key, &hit);
        return Ok(hit);
    }

    let url = format!(
        "{}/recent-anime?page={page}&per_page={RECENT_PER_PAGE}",
        base_url.trim_end_matches('/')
    );
    let response: RecentAnimeResponse = get_json(url, custom).await?;
    if !response.ok && response.data.is_empty() {
        return Err(CatalogError::Unavailable);
    }

    write_memory_cache(key.clone(), &response);
    if custom.is_none() {
        cache::put(&key, response.clone(), CACHE_TTL).await;
    }
    Ok(response)
}

async fn get_json<T: serde::de::DeserializeOwned>(
    url: String,
    custom: Option<(&reqwest::Client, &network::Budget)>,
) -> Result<T, CatalogError> {
    match custom {
        Some((client, budget)) => {
            let request = client.get(&url);
            network::json_with_budget(budget, request).await
        }
        None => {
            let request = network::client()?.get(&url);
            network::json(Origin::AniKoto, request).await
        }
    }
}

impl RawAnime {
    fn to_match(&self) -> AnikotoSeriesMatch {
        let title = self
            .title
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .or_else(|| {
                self.alternative
                    .as_deref()
                    .map(str::trim)
                    .filter(|s| !s.is_empty())
            })
            .unwrap_or("Unknown")
            .to_owned();
        let slug = self.slug.clone().unwrap_or_default();
        let media_types = self
            .terms_by_type
            .as_ref()
            .map(|t| t.media_types.as_slice())
            .unwrap_or(&[]);
        let is_movie = media_types.iter().any(|t| t.eq_ignore_ascii_case("movie"));
        let is_single_special = media_types.iter().any(|t| {
            t.eq_ignore_ascii_case("ova")
                || t.eq_ignore_ascii_case("special")
                || t.eq_ignore_ascii_case("ona")
        }) && self.episodes.unwrap_or(1) <= 1;

        AnikotoSeriesMatch {
            series_id: self.id,
            anilist_id: self.ani_id.filter(|&id| id > 0),
            title,
            slug,
            sub_count: self.is_sub.unwrap_or(0),
            dub_count: self.is_dub.unwrap_or(0),
            total_episodes: self.episodes.filter(|&c| c > 0),
            status: self.status.clone().filter(|s| !s.trim().is_empty()),
            is_movie_or_single: is_movie || is_single_special,
        }
    }
}

fn matches_title_year_format(
    item: &RawAnime,
    anilist_id: u32,
    normalized_hints: &HashSet<String>,
    season_year: Option<u16>,
    expected_format: Option<&str>,
) -> bool {
    if anilist_id > 0
        && let Some(item_ani_id) = item.ani_id
        && item_ani_id > 0
        && item_ani_id != anilist_id
    {
        return false;
    }

    let (Some(expected_year), Some(item_year), Some(fmt)) =
        (season_year, item.year, expected_format)
    else {
        return false;
    };
    let item_types = item
        .terms_by_type
        .as_ref()
        .map(|t| t.media_types.as_slice())
        .unwrap_or(&[]);
    if expected_year != item_year || item_types.is_empty() || !formats_compatible(fmt, item_types) {
        return false;
    }

    let mut candidates = Vec::new();
    if let Some(t) = item.title.as_deref() {
        candidates.push(t);
    }
    if let Some(a) = item.alternative.as_deref() {
        candidates.push(a);
    }
    if let Some(n) = item.native.as_deref() {
        candidates.push(n);
    }
    if let Some(list) = item.titles.as_deref() {
        for part in list.split([',', ';']) {
            candidates.push(part);
        }
    }

    candidates
        .into_iter()
        .map(normalize)
        .filter(|norm| !norm.is_empty())
        .any(|norm| normalized_hints.contains(&norm))
}

fn formats_compatible(anilist_format: &str, anikoto_types: &[String]) -> bool {
    let target = anilist_format.trim().to_ascii_uppercase();
    let normalized_types: Vec<String> = anikoto_types
        .iter()
        .map(|t| t.trim().to_ascii_uppercase())
        .collect();
    match target.as_str() {
        "TV" => normalized_types.iter().any(|t| t == "TV"),
        "TV_SHORT" => normalized_types
            .iter()
            .any(|t| t == "TV_SHORT" || t == "TV SHORT"),
        "MOVIE" => normalized_types.iter().any(|t| t == "MOVIE"),
        "OVA" => normalized_types.iter().any(|t| t == "OVA"),
        "ONA" => normalized_types.iter().any(|t| t == "ONA"),
        "SPECIAL" => normalized_types.iter().any(|t| t == "SPECIAL"),
        _ => false,
    }
}

fn extract_direct_streams(
    raw: &RawEpisode,
    embed_sub: Option<&str>,
    embed_dub: Option<&str>,
) -> Vec<AnikotoResolvedStream> {
    let mut out = Vec::new();
    let default_headers: Vec<AnikotoHeader> = raw
        .headers
        .as_deref()
        .unwrap_or(&[])
        .iter()
        .map(|h| AnikotoHeader {
            name: h.name.clone(),
            value: h.value.clone(),
        })
        .collect();
    let default_subs: Vec<AnikotoTrackInfo> = raw
        .subtitles
        .as_deref()
        .unwrap_or(&[])
        .iter()
        .filter(|s| is_valid_https_media_url(&s.url))
        .map(|s| AnikotoTrackInfo {
            url: s.url.clone(),
            language: s.language.clone().unwrap_or_else(|| "und".to_owned()),
            label: s.label.clone().unwrap_or_else(|| "Subtitles".to_owned()),
            is_default: s.is_default,
        })
        .collect();

    if let Some(sources) = raw.sources.as_ref() {
        if let Some(arr) = sources.as_array() {
            for item in arr {
                if let Ok(source) = serde_json::from_value::<RawSource>(item.clone())
                    && let Some(url) = source
                        .url
                        .or(source.file)
                        .or(source.src)
                        .filter(|u| is_direct_media_url(u, embed_sub, embed_dub))
                {
                    let Some(kind) = detect_stream_kind(
                        &url,
                        source.kind.as_deref().or(source.media_type.as_deref()),
                    ) else {
                        continue;
                    };
                    let headers = source
                        .headers
                        .map(|hs| {
                            hs.into_iter()
                                .map(|h| AnikotoHeader {
                                    name: h.name,
                                    value: h.value,
                                })
                                .collect()
                        })
                        .unwrap_or_else(|| default_headers.clone());
                    let subtitles = source
                        .subtitles
                        .map(|subs| {
                            subs.into_iter()
                                .filter(|s| is_valid_https_media_url(&s.url))
                                .map(|s| AnikotoTrackInfo {
                                    url: s.url,
                                    language: s.language.unwrap_or_else(|| "und".to_owned()),
                                    label: s.label.unwrap_or_else(|| "Subtitles".to_owned()),
                                    is_default: s.is_default,
                                })
                                .collect()
                        })
                        .unwrap_or_else(|| default_subs.clone());
                    out.push(AnikotoResolvedStream {
                        url,
                        kind,
                        audio: source
                            .audio
                            .as_deref()
                            .unwrap_or_default()
                            .trim()
                            .to_ascii_lowercase(),
                        headers,
                        subtitles,
                    });
                }
            }
        } else if let Some(obj) = sources.as_object() {
            for (audio_key, val) in obj {
                if let Some(url) = val
                    .as_str()
                    .filter(|u| is_direct_media_url(u, embed_sub, embed_dub))
                    && let Some(kind) = detect_stream_kind(url, None)
                {
                    out.push(AnikotoResolvedStream {
                        url: url.to_owned(),
                        kind,
                        audio: audio_key.to_ascii_lowercase(),
                        headers: default_headers.clone(),
                        subtitles: default_subs.clone(),
                    });
                }
            }
        }
    }

    for url in [raw.direct_stream_url.as_deref(), raw.stream_url.as_deref()]
        .into_iter()
        .flatten()
    {
        if is_direct_media_url(url, embed_sub, embed_dub)
            && !out.iter().any(|existing| existing.url == url)
            && let Some(kind) = detect_stream_kind(url, None)
        {
            out.push(AnikotoResolvedStream {
                url: url.to_owned(),
                kind,
                audio: String::new(),
                headers: default_headers.clone(),
                subtitles: default_subs.clone(),
            });
        }
    }

    out
}

fn is_valid_https_media_url(raw: &str) -> bool {
    reqwest::Url::parse(raw).is_ok_and(|url| {
        raw == raw.trim()
            && !raw.chars().any(char::is_whitespace)
            && url.scheme() == "https"
            && url.host_str().is_some()
            && url.username().is_empty()
            && url.password().is_none()
    })
}

fn is_direct_media_url(raw: &str, embed_sub: Option<&str>, embed_dub: Option<&str>) -> bool {
    let trimmed = raw.trim();
    if !is_valid_https_media_url(trimmed) {
        return false;
    }
    if embed_sub.is_some_and(|e| e.trim() == trimmed)
        || embed_dub.is_some_and(|e| e.trim() == trimmed)
    {
        return false;
    }
    let lower = trimmed.to_ascii_lowercase();
    let path_only = lower.split(['?', '#']).next().unwrap_or("");
    !(path_only.ends_with(".html")
        || path_only.ends_with(".htm")
        || path_only.contains("/embed")
        || path_only.contains("/stream/s-")
        || lower.contains("megaplay.buzz"))
}

fn detect_stream_kind(url: &str, explicit: Option<&str>) -> Option<AnikotoStreamKind> {
    if let Some(kind) = explicit {
        let lower = kind.trim().to_ascii_lowercase();
        if lower.contains("hls") || lower.contains("m3u8") {
            return Some(AnikotoStreamKind::Hls);
        }
        if lower.contains("dash") || lower.contains("mpd") {
            return Some(AnikotoStreamKind::Dash);
        }
        if lower.contains("mp4") {
            return Some(AnikotoStreamKind::Mp4);
        }
    }
    let path = url.to_ascii_lowercase();
    let path_only = path.split(['?', '#']).next().unwrap_or("");
    if path_only.ends_with(".m3u8") {
        Some(AnikotoStreamKind::Hls)
    } else if path_only.ends_with(".mpd") {
        Some(AnikotoStreamKind::Dash)
    } else if path_only.ends_with(".mp4") {
        Some(AnikotoStreamKind::Mp4)
    } else {
        None
    }
}

fn normalize(text: &str) -> String {
    text.nfkc()
        .flat_map(char::to_lowercase)
        .filter(|c| c.is_alphanumeric())
        .collect()
}

fn read_memory_cache<T: serde::de::DeserializeOwned>(key: &str) -> Option<T> {
    let mut entries = MEMORY_CACHE.lock().unwrap_or_else(|e| e.into_inner());
    let now = Instant::now();
    entries.retain(|(_, inserted, _)| now.duration_since(*inserted) < CACHE_TTL);
    entries
        .iter()
        .find(|(entry, _, _)| entry == key)
        .and_then(|(_, _, data)| T::deserialize(data).ok())
}

fn write_memory_cache<T: Serialize>(key: String, value: &T) {
    let Ok(data) = serde_json::to_value(value) else {
        return;
    };
    let mut entries = MEMORY_CACHE.lock().unwrap_or_else(|e| e.into_inner());
    let now = Instant::now();
    entries
        .retain(|(entry, inserted, _)| entry != &key && now.duration_since(*inserted) < CACHE_TTL);
    if entries.len() >= MEMORY_CACHE_LIMIT {
        entries.pop_front();
    }
    entries.push_back((key, now, data));
}

fn deserialize_u32<'de, D>(deserializer: D) -> Result<u32, D::Error>
where
    D: Deserializer<'de>,
{
    deserialize_opt_u32(deserializer)?
        .ok_or_else(|| serde::de::Error::custom("expected integer or numeric string"))
}

fn deserialize_opt_u32<'de, D>(deserializer: D) -> Result<Option<u32>, D::Error>
where
    D: Deserializer<'de>,
{
    let val = Option::<serde_json::Value>::deserialize(deserializer)?;
    Ok(match val {
        None | Some(serde_json::Value::Null) => None,
        Some(serde_json::Value::Number(n)) => n.as_u64().and_then(|v| u32::try_from(v).ok()),
        Some(serde_json::Value::String(s)) => {
            let trimmed = s.trim();
            if trimmed.is_empty() {
                None
            } else {
                trimmed.parse::<u32>().ok()
            }
        }
        Some(serde_json::Value::Bool(b)) => Some(u32::from(b)),
        _ => None,
    })
}

fn deserialize_opt_u16<'de, D>(deserializer: D) -> Result<Option<u16>, D::Error>
where
    D: Deserializer<'de>,
{
    Ok(deserialize_opt_u32(deserializer)?.and_then(|v| u16::try_from(v).ok()))
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::{Read, Write};
    use std::net::TcpListener;
    use std::sync::{
        Arc,
        atomic::{AtomicUsize, Ordering},
    };

    fn test_runtime() -> tokio::runtime::Runtime {
        tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap()
    }

    fn test_client() -> reqwest::Client {
        reqwest::Client::builder()
            .connect_timeout(Duration::from_secs(2))
            .timeout(Duration::from_secs(2))
            .build()
            .unwrap()
    }

    fn spawn_mock_server(
        responses: Vec<(&'static str, String)>,
    ) -> (String, Arc<AtomicUsize>, std::thread::JoinHandle<()>) {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        let hits = Arc::new(AtomicUsize::new(0));
        let hits_server = Arc::clone(&hits);
        let handle = std::thread::spawn(move || {
            for (status, body) in responses {
                let (mut stream, _) = listener.accept().unwrap();
                let mut buf = [0u8; 2048];
                let _ = stream.read(&mut buf);
                hits_server.fetch_add(1, Ordering::SeqCst);
                let reply = format!(
                    "HTTP/1.1 {status}\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
                    body.len()
                );
                stream.write_all(reply.as_bytes()).unwrap();
            }
        });
        (format!("http://{addr}"), hits, handle)
    }

    #[test]
    fn matches_by_exact_ani_id_first_then_title_year_format_and_caches_responses() {
        clear_memory_cache();
        let page1 = serde_json::json!({
            "ok": true,
            "pagination": { "page": 1, "per_page": 100, "total": 2, "total_pages": 1 },
            "data": [
                {
                    "id": 9039,
                    "title": "Even the Student Council Has Its Holes!",
                    "alternative": "Seitokai ni mo Ana wa Aru!",
                    "native": "生徒会にも穴はある！",
                    "slug": "student-council-holes",
                    "is_sub": 12,
                    "is_dub": 9,
                    "episodes": "12",
                    "ani_id": "191656",
                    "status": "Finished Airing",
                    "year": 2026,
                    "terms_by_type": { "type": ["TV"] }
                },
                {
                    "id": 4401,
                    "title": "Whispered Movie",
                    "alternative": "Sasayaku Movie",
                    "slug": "whispered-movie",
                    "is_sub": 1,
                    "is_dub": 0,
                    "episodes": "1",
                    "ani_id": "",
                    "status": "Finished Airing",
                    "year": 2025,
                    "terms_by_type": { "type": ["Movie"] }
                }
            ]
        })
        .to_string();

        let (base_url, hits, server) = spawn_mock_server(vec![("200 OK", page1)]);
        let rt = test_runtime();
        let client = test_client();
        let budget = network::Budget::new(25);

        let exact = rt
            .block_on(lookup_anikoto_series_at(
                &base_url,
                Some((&client, &budget)),
                191656,
                vec!["Different Hint".into()],
                Some(2026),
                Some("TV".into()),
            ))
            .unwrap()
            .expect("expected exact ani_id match");
        assert_eq!(exact.series_id, 9039);
        assert_eq!(exact.anilist_id, Some(191656));
        assert_eq!(exact.sub_count, 12);
        assert_eq!(exact.dub_count, 9);
        assert!(!exact.is_movie_or_single);

        // Second lookup hits cached page 1 and matches movie by normalized title + year + format.
        let movie = rt
            .block_on(lookup_anikoto_series_at(
                &base_url,
                Some((&client, &budget)),
                888888,
                vec!["Whispered Movie".into()],
                Some(2025),
                Some("MOVIE".into()),
            ))
            .unwrap()
            .expect("expected title+year+format movie match");
        assert_eq!(movie.series_id, 4401);
        assert!(movie.is_movie_or_single);

        // Wrong year should not match Whispered Movie.
        let wrong_year = rt
            .block_on(lookup_anikoto_series_at(
                &base_url,
                Some((&client, &budget)),
                888889,
                vec!["Whispered Movie".into()],
                Some(2024),
                Some("MOVIE".into()),
            ))
            .unwrap();
        assert!(wrong_year.is_none());

        assert_eq!(hits.load(Ordering::SeqCst), 1);
        server.join().unwrap();
    }

    #[test]
    fn ambiguous_title_is_not_selected() {
        let page = serde_json::json!({
            "ok": true,
            "pagination": { "total_pages": 1 },
            "data": [
                { "id": 10, "title": "Same title", "year": 2025, "terms_by_type": { "type": ["TV"] } },
                { "id": 11, "title": "Same title", "year": 2025, "terms_by_type": { "type": ["TV"] } }
            ]
        })
        .to_string();
        let (base_url, _, server) = spawn_mock_server(vec![("200 OK", page)]);
        let client = test_client();
        let budget = network::Budget::new(25);
        let found = test_runtime()
            .block_on(lookup_anikoto_series_at(
                &base_url,
                Some((&client, &budget)),
                101,
                vec!["Same title".into()],
                Some(2025),
                Some("TV".into()),
            ))
            .unwrap();
        assert!(found.is_none());
        server.join().unwrap();
    }

    #[test]
    fn embed_only_series_surfaces_episodes_and_rejects_stream_resolution() {
        clear_memory_cache();
        let series_json = serde_json::json!({
            "ok": true,
            "data": {
                "anime": {
                    "id": 9039,
                    "title": "Test Series",
                    "slug": "test-series",
                    "is_sub": 2,
                    "is_dub": 1,
                    "episodes": "12",
                    "ani_id": "191656",
                    "status": "Currently Airing",
                    "year": 2026,
                    "terms_by_type": { "type": ["TV"] }
                },
                "episodes": [
                    {
                        "id": 135582,
                        "number": 1,
                        "title": "Opening Act",
                        "jp_title": "第一話",
                        "episode_embed_id": "195484",
                        "embed_url": {
                            "sub": "https://megaplay.buzz/stream/s-2/195484/sub",
                            "dub": "https://megaplay.buzz/stream/s-2/195484/dub"
                        },
                        "updated_at": "2026-10-03 18:55:03"
                    },
                    {
                        "id": 135749,
                        "number": 2,
                        "title": "Second Step",
                        "jp_title": null,
                        "episode_embed_id": "871177",
                        "embed_url": {
                            "sub": "https://megaplay.buzz/stream/s-2/871177/sub",
                            "dub": null
                        },
                        "updated_at": "2026-10-10 17:01:59"
                    }
                ]
            }
        })
        .to_string();

        let (base_url, hits, server) = spawn_mock_server(vec![("200 OK", series_json); 2]);
        let rt = test_runtime();
        let client = test_client();
        let budget = network::Budget::new(25);

        let loaded = rt
            .block_on(load_anikoto_episodes_at(
                &base_url,
                Some((&client, &budget)),
                9039,
            ))
            .unwrap()
            .result;

        assert_eq!(loaded.episodes.len(), 2);
        assert!(loaded.episodes[0].has_sub);
        assert!(loaded.episodes[0].has_dub);
        assert!(loaded.episodes[0].has_embed_only);
        assert!(!loaded.episodes[0].has_native_source);
        assert!(loaded.episodes[1].has_sub);
        assert!(!loaded.episodes[1].has_dub);
        assert!(loaded.episodes[1].has_embed_only);

        let err = rt
            .block_on(resolve_anikoto_stream_at(
                &base_url,
                Some((&client, &budget)),
                9039,
                135582,
                None,
                "sub".into(),
            ))
            .unwrap_err();
        assert!(matches!(err, CatalogError::Unavailable));
        assert_eq!(hits.load(Ordering::SeqCst), 2);
        server.join().unwrap();
    }

    #[test]
    fn resolves_direct_native_stream_when_contract_provides_hls_or_mp4() {
        clear_memory_cache();
        let series_json = serde_json::json!({
            "ok": true,
            "data": {
                "anime": {
                    "id": 777,
                    "title": "Direct Contract Anime",
                    "slug": "direct-contract",
                    "is_sub": 1,
                    "is_dub": 1,
                    "episodes": 1,
                    "ani_id": 7770,
                    "terms_by_type": { "type": ["OVA"] }
                },
                "episodes": [
                    {
                        "id": 9001,
                        "number": 1,
                        "title": "OVA 1",
                        "embed_url": {
                            "sub": "https://megaplay.buzz/stream/s-2/9001/sub"
                        },
                        "sources": [
                            {
                                "url": "https://cdn.example.com/ova/master.m3u8",
                                "kind": "hls",
                                "audio": "sub",
                                "headers": [{ "name": "Referer", "value": "https://cdn.example.com/" }],
                                "subtitles": [{ "url": "https://cdn.example.com/ova/en.vtt", "language": "en", "label": "English", "is_default": true }]
                            },
                            {
                                "url": "https://cdn.example.com/ova/dub.mp4",
                                "kind": "mp4",
                                "audio": "dub"
                            }
                        ]
                    }
                ]
            }
        })
        .to_string();

        let (base_url, _, server) = spawn_mock_server(vec![("200 OK", series_json); 4]);
        let rt = test_runtime();
        let client = test_client();
        let budget = network::Budget::new(25);

        let loaded = rt
            .block_on(load_anikoto_episodes_at(
                &base_url,
                Some((&client, &budget)),
                777,
            ))
            .unwrap()
            .result;
        assert!(loaded.series.is_movie_or_single);
        assert!(!loaded.episodes[0].has_embed_only);
        assert!(loaded.episodes[0].has_native_source);

        let sub_stream = rt
            .block_on(resolve_anikoto_stream_at(
                &base_url,
                Some((&client, &budget)),
                777,
                9001,
                None,
                "sub".into(),
            ))
            .unwrap();
        assert_eq!(sub_stream.kind, AnikotoStreamKind::Hls);
        assert_eq!(sub_stream.headers.len(), 1);
        assert_eq!(sub_stream.subtitles.len(), 1);

        let dub_stream = rt
            .block_on(resolve_anikoto_stream_at(
                &base_url,
                Some((&client, &budget)),
                777,
                9001,
                None,
                "dub".into(),
            ))
            .unwrap();
        assert_eq!(dub_stream.kind, AnikotoStreamKind::Mp4);
        assert_eq!(dub_stream.url, "https://cdn.example.com/ova/dub.mp4");

        assert!(matches!(
            rt.block_on(resolve_anikoto_stream_at(
                &base_url,
                Some((&client, &budget)),
                777,
                42,
                None,
                "dub".into()
            )),
            Err(CatalogError::Unavailable)
        ));

        server.join().unwrap();
    }

    #[test]
    fn unlabeled_native_stream_does_not_claim_a_provider_audio_variant() {
        let episode: RawEpisode = serde_json::from_value(serde_json::json!({
            "id": 18,
            "stream_url": "https://cdn.example.com/episode.mp4"
        }))
        .unwrap();
        let sources = extract_direct_streams(&episode, None, None);
        assert_eq!(sources.len(), 1);
        assert!(sources[0].audio.is_empty());
    }

    #[test]
    fn health_check_and_429_retry_after_cooldown_are_respected() {
        clear_memory_cache();
        let ok_page = serde_json::json!({
            "ok": true,
            "pagination": { "page": 1, "per_page": 100, "total": 11193, "total_pages": 112 },
            "data": []
        })
        .to_string();

        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        let server = std::thread::spawn(move || {
            for idx in 0..2 {
                let (mut stream, _) = listener.accept().unwrap();
                let mut buf = [0u8; 1024];
                let _ = stream.read(&mut buf);
                let reply = if idx == 0 {
                    format!(
                        "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{ok_page}",
                        ok_page.len()
                    )
                } else {
                    "HTTP/1.1 429 Too Many Requests\r\nRetry-After: 45\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".to_string()
                };
                stream.write_all(reply.as_bytes()).unwrap();
            }
        });

        let base_url = format!("http://{addr}");
        let rt = test_runtime();
        let client = test_client();
        let budget = network::Budget::new(25);

        let health = rt
            .block_on(check_anikoto_health_at(&base_url, Some((&client, &budget))))
            .unwrap();
        assert!(health.reachable);
        assert_eq!(health.catalog_count, 11193);
        assert!(!health.supports_native_streams);

        let err = rt
            .block_on(load_anikoto_episodes_at(
                &base_url,
                Some((&client, &budget)),
                1234,
            ))
            .unwrap_err();
        assert!(matches!(err, CatalogError::RateLimited));

        server.join().unwrap();
    }
}
