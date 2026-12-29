use crate::{
    anilist::{AnimeSummary, Details, ReleaseDate},
    cache,
    network::{self, CatalogError, Origin},
};
use serde::{Deserialize, Serialize};
use std::{
    collections::{HashMap, HashSet},
    sync::{LazyLock, Mutex, RwLock},
    time::{Duration, Instant},
};
use tokio::sync::RwLock as AsyncRwLock;
use unicode_normalization::UnicodeNormalization;

const API: &str = "https://api.themoviedb.org/3";
const CDN: &str = "https://image.tmdb.org/t/p/";
static CONFIGURATION: AsyncRwLock<Option<ImageConfiguration>> = AsyncRwLock::const_new(None);
static SCOPE: RwLock<String> = RwLock::new(String::new());
static CACHE: LazyLock<Mutex<HashMap<String, CachedArtwork>>> =
    LazyLock::new(|| Mutex::new(HashMap::new()));
static REVIEWED_FINGERPRINT: LazyLock<u64> =
    LazyLock::new(|| cache::fingerprint(include_str!("reviewed_artwork.json")));
static REVIEWED_ENTRIES: LazyLock<Result<Vec<Reviewed>, ()>> =
    LazyLock::new(|| serde_json::from_str(include_str!("reviewed_artwork.json")).map_err(|_| ()));

pub(crate) fn clear_memory_cache() {
    CACHE.lock().unwrap_or_else(|e| e.into_inner()).clear();
    if let Ok(mut guard) = CONFIGURATION.try_write() {
        *guard = None;
    }
}

#[derive(Clone, Deserialize, Serialize, Debug, PartialEq, Eq, uniffi::Record)]
pub struct Artwork {
    pub poster: Option<String>,
    pub backdrop: Option<String>,
    pub logo: Option<String>,
    pub episodes: Vec<EpisodeArtwork>,
}

#[derive(Clone, Deserialize, Serialize, Debug, PartialEq, Eq, uniffi::Record)]
pub struct EpisodeArtwork {
    pub number: u32,
    pub url: String,
}

struct CachedArtwork {
    expires: Instant,
    value: Option<Artwork>,
    full: bool,
}

#[derive(Deserialize)]
struct Reviewed {
    anilist_id: u32,
    // Every non-revoked row is reviewed against this locator before committing image paths.
    tmdb_id: Option<u32>,
    season: Option<u32>,
    evidence: String,
    poster: Option<String>,
    backdrop: Option<String>,
    logo: Option<String>,
    #[serde(default)]
    episodes: Vec<ReviewedEpisode>,
}

#[derive(Deserialize)]
struct ReviewedEpisode {
    number: u32,
    still: String,
}

#[derive(Deserialize)]
struct ConfigurationResponse {
    images: ImageConfiguration,
}

#[derive(Clone, Deserialize)]
struct ImageConfiguration {
    secure_base_url: String,
    poster_sizes: Vec<String>,
    backdrop_sizes: Vec<String>,
    logo_sizes: Vec<String>,
    still_sizes: Vec<String>,
}

#[derive(Deserialize)]
struct SearchResponse {
    results: Vec<Candidate>,
}

#[derive(Deserialize)]
struct Candidate {
    id: u32,
    #[serde(default)]
    adult: bool,
    original_language: String,
    title: Option<String>,
    original_title: Option<String>,
    name: Option<String>,
    original_name: Option<String>,
    release_date: Option<String>,
    first_air_date: Option<String>,
    #[serde(default)]
    genre_ids: Vec<u32>,
    poster_path: Option<String>,
    backdrop_path: Option<String>,
}

#[derive(Deserialize)]
struct TvSeason {
    season_number: u32,
    air_date: Option<String>,
    episodes: Vec<TvEpisode>,
}

#[derive(Deserialize)]
struct TvEpisode {
    episode_number: u32,
    still_path: Option<String>,
}

#[derive(Deserialize)]
struct TvShow {
    seasons: Vec<SeasonPreview>,
    poster_path: Option<String>,
    backdrop_path: Option<String>,
}

#[derive(Deserialize)]
struct SeasonPreview {
    season_number: u32,
    air_date: Option<String>,
    episode_count: u32,
    poster_path: Option<String>,
}

#[derive(Clone, Deserialize, Serialize, Default)]
struct ImagesResponse {
    #[serde(default)]
    backdrops: Vec<ImageAsset>,
    #[serde(default)]
    logos: Vec<ImageAsset>,
}

#[derive(Clone, Deserialize, Serialize)]
struct ImageAsset {
    file_path: String,
    iso_639_1: Option<String>,
    #[serde(default)]
    width: u32,
    #[serde(default)]
    vote_average: f64,
}

#[uniffi::export(async_runtime = "tokio")]
pub async fn load_poster(
    summary: AnimeSummary,
    read_token: String,
) -> Result<Option<String>, CatalogError> {
    let details = Details {
        id: summary.id,
        title: summary.title,
        synonyms: Vec::new(),
        description: None,
        format: summary.format,
        status: summary.status,
        duration: summary.duration,
        season: None,
        season_year: summary.season_year,
        genres: Vec::new(),
        studios: Vec::new(),
        episodes: summary.episodes,
        average_score: summary.average_score,
        start_date: summary.start_date.unwrap_or(ReleaseDate {
            year: summary.season_year,
            month: None,
            day: None,
        }),
        cover_image: summary.cover_image,
        banner_image: summary.banner_image,
        trailer: None,
        next_airing_episode: None,
        related: Vec::new(),
        has_prequel: false,
    };
    Ok(lookup_artwork(details, read_token, false)
        .await?
        .and_then(|art| art.poster))
}

#[uniffi::export(async_runtime = "tokio")]
pub async fn load_artwork(
    anime: Details,
    read_token: String,
) -> Result<Option<Artwork>, CatalogError> {
    lookup_artwork(anime, read_token, true).await
}

#[derive(uniffi::Record)]
pub struct HeroArtworkResult {
    pub artwork: Option<Artwork>,
    pub cache_hit: bool,
}

#[uniffi::export(async_runtime = "tokio")]
pub async fn load_hero_artwork(
    anilist_id: u32,
    read_token: String,
) -> Result<HeroArtworkResult, CatalogError> {
    if read_token.trim().is_empty() {
        return Ok(HeroArtworkResult {
            artwork: None,
            cache_hit: false,
        });
    }
    let scope = SCOPE.read().unwrap_or_else(|e| e.into_inner()).clone();
    let key = artwork_key(API, &scope, anilist_id);
    for candidate in [&key, &format!("{key}:hero")] {
        if let Some(artwork) = cached_artwork(candidate, true) {
            return Ok(HeroArtworkResult {
                artwork,
                cache_hit: true,
            });
        }
        if let Some((artwork, ttl)) =
            cache::get::<Option<Artwork>>(&format!("{candidate}:full")).await
        {
            remember_artwork(candidate, true, artwork.clone(), ttl);
            return Ok(HeroArtworkResult {
                artwork,
                cache_hit: true,
            });
        }
    }
    // Only the uncached path needs verified details for prequel and season checks.
    let details = crate::anilist::load_anime(anilist_id).await?;
    let artwork =
        lookup_artwork_at_mode(API, None, details, read_token, true, true, &scope).await?;
    Ok(HeroArtworkResult {
        artwork,
        cache_hit: false,
    })
}

fn artwork_key(api_base: &str, scope: &str, anilist_id: u32) -> String {
    format!(
        "tmdb:3:{api_base}:{scope}:{:016x}:{anilist_id}",
        *REVIEWED_FINGERPRINT
    )
}

#[uniffi::export]
pub fn set_tmdb_artwork_scope(scope: String) {
    if scope.len() <= 64
        && scope
            .bytes()
            .all(|c| c.is_ascii_alphanumeric() || c == b'-')
    {
        *SCOPE.write().unwrap_or_else(|e| e.into_inner()) = scope;
    }
}

async fn lookup_artwork(
    anime: Details,
    read_token: String,
    full: bool,
) -> Result<Option<Artwork>, CatalogError> {
    lookup_artwork_at(API, None, anime, read_token, full).await
}

async fn lookup_artwork_at(
    api_base: &str,
    custom: Option<(&reqwest::Client, &network::Budget)>,
    anime: Details,
    read_token: String,
    full: bool,
) -> Result<Option<Artwork>, CatalogError> {
    let scope = SCOPE.read().unwrap_or_else(|e| e.into_inner()).clone();
    lookup_artwork_at_mode(api_base, custom, anime, read_token, full, false, &scope).await
}

async fn lookup_artwork_at_mode(
    api_base: &str,
    custom: Option<(&reqwest::Client, &network::Budget)>,
    anime: Details,
    read_token: String,
    full: bool,
    hero: bool,
    scope: &str,
) -> Result<Option<Artwork>, CatalogError> {
    let token = read_token.trim();
    if token.is_empty() {
        return Ok(None);
    }
    let shared_key = artwork_key(api_base, scope, anime.id);
    let key = if hero {
        format!("{shared_key}:hero")
    } else {
        shared_key.clone()
    };
    if custom.is_none()
        && let Some(value) = cached_artwork(&key, full)
    {
        return Ok(value);
    }
    let _request = cache::request(&shared_key).await;
    if hero && custom.is_none() {
        if let Some(artwork) = cached_artwork(&shared_key, true) {
            return Ok(artwork);
        }
        if let Some((artwork, _)) =
            cache::get::<Option<Artwork>>(&format!("{shared_key}:full")).await
        {
            return Ok(artwork);
        }
    }
    if custom.is_none()
        && let Some(value) = cached_artwork(&key, full)
    {
        return Ok(value);
    }
    let full_key = format!("{key}:full");
    if custom.is_none()
        && let Some((value, ttl)) = cache::get::<Option<Artwork>>(&full_key).await
        && (full || reusable_poster(value.as_ref()))
    {
        remember_artwork(&key, true, value.clone(), ttl);
        return Ok(value);
    }
    let poster_key = format!("{key}:poster");
    if custom.is_none()
        && !full
        && let Some((value, ttl)) = cache::get::<Option<Artwork>>(&poster_key).await
    {
        remember_artwork(&key, false, value.clone(), ttl);
        return Ok(value);
    }
    let reviewed = REVIEWED_ENTRIES
        .as_ref()
        .map_err(|()| CatalogError::InvalidResponse)?;
    let result = if let Some(entry) = reviewed.iter().find(|entry| entry.anilist_id == anime.id) {
        reviewed_artwork(api_base, custom, entry, token).await?
    } else {
        find_artwork(
            api_base,
            custom,
            &anime,
            token,
            full,
            !hero,
            scope,
            &poster_key,
        )
        .await?
    };
    if custom.is_none() {
        let positive = result
            .as_ref()
            .is_some_and(|artwork| full || artwork.poster.is_some());
        let ttl = Duration::from_secs(24 * 3600 * if positive { 30 } else { 1 });
        remember_artwork(&key, full, result.clone(), ttl);
        cache::put(
            if full { &full_key } else { &poster_key },
            result.clone(),
            ttl,
        )
        .await;
    }
    Ok(result)
}

fn cached_artwork(key: &str, full: bool) -> Option<Option<Artwork>> {
    let cache = CACHE.lock().unwrap_or_else(|e| e.into_inner());
    let entry = cache.get(key)?;
    let covers_request = if full {
        entry.full
    } else {
        !entry.full || reusable_poster(entry.value.as_ref())
    };
    (entry.expires > Instant::now() && covers_request).then(|| entry.value.clone())
}

// A details match can be valid while lacking a poster. Its longer lifetime
// must not suppress the poster-only recheck after the negative cache expires.
fn reusable_poster(artwork: Option<&Artwork>) -> bool {
    artwork.is_none_or(|artwork| artwork.poster.is_some())
}

fn remember_artwork(key: &str, full: bool, value: Option<Artwork>, ttl: Duration) {
    let mut cache = CACHE.lock().unwrap_or_else(|e| e.into_inner());
    let now = Instant::now();
    if cache.len() >= 256 && !cache.contains_key(key) {
        cache.retain(|_, item| item.expires > now);
    }
    if cache.len() >= 256
        && !cache.contains_key(key)
        && let Some(oldest) = cache
            .iter()
            .min_by_key(|(_, item)| item.expires)
            .map(|(id, _)| id.clone())
    {
        cache.remove(&oldest);
    }
    cache.insert(
        key.to_owned(),
        CachedArtwork {
            expires: now + ttl,
            value,
            full,
        },
    );
}

async fn fetch_configuration(
    api_base: &str,
    custom: Option<(&reqwest::Client, &network::Budget)>,
    token: &str,
) -> Result<ImageConfiguration, CatalogError> {
    let url = format!("{}/configuration", api_base.trim_end_matches('/'));
    let response: ConfigurationResponse = tmdb_with(&url, token, &[], custom).await?;
    if response.images.secure_base_url != CDN {
        return Err(CatalogError::InvalidResponse);
    }
    Ok(response.images)
}

async fn configuration(
    api_base: &str,
    custom: Option<(&reqwest::Client, &network::Budget)>,
    token: &str,
) -> Result<ImageConfiguration, CatalogError> {
    if custom.is_some() {
        return fetch_configuration(api_base, custom, token).await;
    }
    if let Some(cached) = CONFIGURATION.read().await.clone() {
        return Ok(cached);
    }
    let fetched = fetch_configuration(api_base, None, token).await?;
    let mut guard = CONFIGURATION.write().await;
    if guard.is_none() {
        *guard = Some(fetched.clone());
    }
    Ok(guard.clone().unwrap_or(fetched))
}

#[uniffi::export(async_runtime = "tokio")]
pub async fn validate_tmdb_token(read_token: String) -> Result<(), CatalogError> {
    let token = read_token.trim();
    if token.is_empty() {
        return Err(CatalogError::Unauthorized);
    }
    fetch_configuration(API, None, token).await.map(|_| ())
}

async fn reviewed_artwork(
    api_base: &str,
    custom: Option<(&reqwest::Client, &network::Budget)>,
    entry: &Reviewed,
    token: &str,
) -> Result<Option<Artwork>, CatalogError> {
    if entry.tmdb_id.is_none() {
        return Ok(None);
    }
    if entry.evidence.trim().is_empty() || (!entry.episodes.is_empty() && entry.season.is_none()) {
        return Err(CatalogError::InvalidResponse);
    }
    let config = configuration(api_base, custom, token).await?;
    Ok(Some(Artwork {
        poster: image(&config.poster_sizes, "w342", entry.poster.as_deref()),
        backdrop: image(&config.backdrop_sizes, "w780", entry.backdrop.as_deref()),
        logo: image(
            &config.logo_sizes,
            "w500",
            entry.logo.as_deref().filter(|path| path.ends_with(".png")),
        ),
        episodes: entry
            .episodes
            .iter()
            .filter_map(|episode| {
                image(&config.still_sizes, "w300", Some(&episode.still)).map(|url| EpisodeArtwork {
                    number: episode.number,
                    url,
                })
            })
            .collect(),
    }))
}

#[derive(Clone, Deserialize, Serialize)]
enum VerifiedLocator {
    Movie {
        id: u32,
        poster: Option<String>,
        backdrop: Option<String>,
    },
    Season {
        id: u32,
        number: u32,
        premiere: Option<String>,
        episode_count: u32,
        poster: Option<String>,
        backdrop: Option<String>,
    },
}

async fn verified_locator(
    api_base: &str,
    custom: Option<(&reqwest::Client, &network::Budget)>,
    anime: &Details,
    token: &str,
    scope: &str,
) -> Result<Option<(String, VerifiedLocator)>, CatalogError> {
    let base = api_base.trim_end_matches('/');
    let key = format!(
        "tmdb:identity:3:{base}:{scope}:{}:{:016x}",
        anime.id,
        cache::fingerprint((
            &anime.title.native,
            &anime.title.english,
            &anime.title.romaji,
            &anime.synonyms,
            &anime.format,
            anime.start_date.year,
            anime.start_date.month,
            anime.start_date.day,
            anime.episodes,
            anime.has_prequel,
        )),
    );
    let _request = cache::request(&key).await;
    let locator = if custom.is_none()
        && let Some((locator, _)) = cache::get::<VerifiedLocator>(&key).await
    {
        locator
    } else {
        let Some(locator) = resolve_locator(base, custom, anime, token).await? else {
            return Ok(None);
        };
        if custom.is_none() {
            cache::put(&key, locator.clone(), Duration::from_secs(30 * 24 * 3600)).await;
        }
        locator
    };
    Ok(Some((key, locator)))
}

#[derive(Clone, Debug, PartialEq, Deserialize, Serialize, uniffi::Enum)]
pub enum TitleLogoResult {
    Available { url: String },
    Unmatched,
    Missing,
    UnsupportedFormat,
}

const ANIZIP_API: &str = "https://api.ani.zip/mappings";

#[derive(Deserialize)]
struct AniZipResponse {
    #[serde(default)]
    images: Vec<AniZipImage>,
}

#[derive(Deserialize)]
struct AniZipImage {
    #[serde(rename = "coverType", default)]
    cover_type: String,
    #[serde(default)]
    url: String,
}

fn valid_anizip_logo_url(raw: &str) -> Option<(u8, String)> {
    let url = raw.trim();
    if !url.starts_with("https://") {
        return None;
    }
    let path = url.split('?').next().unwrap_or(url).to_ascii_lowercase();
    let priority = if path.ends_with(".svg") {
        0
    } else if path.ends_with(".png") {
        1
    } else if path.ends_with(".webp") {
        2
    } else {
        return None;
    };
    Some((priority, url.to_string()))
}

async fn fetch_anizip_title_logo(anilist_id: u32) -> Result<TitleLogoResult, CatalogError> {
    let client = reqwest::Client::builder()
        .timeout(Duration::from_secs(6))
        .user_agent("Still/1.0 (+https://github.com/frmewtwo/Native-Anime-Android)")
        .build()
        .map_err(|_| CatalogError::Unavailable)?;
    let url = format!("{ANIZIP_API}?anilist_id={anilist_id}");
    let response = client.get(&url).send().await.map_err(|err| {
        if err.is_connect() || err.is_timeout() {
            CatalogError::Offline
        } else {
            CatalogError::Unavailable
        }
    })?;
    let status = response.status();
    if status == reqwest::StatusCode::TOO_MANY_REQUESTS {
        return Err(CatalogError::RateLimited);
    }
    if status == reqwest::StatusCode::NOT_FOUND {
        return Ok(TitleLogoResult::Unmatched);
    }
    if !status.is_success() {
        return Err(CatalogError::Unavailable);
    }
    let payload: AniZipResponse = response
        .json()
        .await
        .map_err(|_| CatalogError::InvalidResponse)?;
    let best = payload
        .images
        .iter()
        .filter(|img| img.cover_type.eq_ignore_ascii_case("clearlogo"))
        .filter_map(|img| valid_anizip_logo_url(&img.url))
        .min_by_key(|(priority, _)| *priority)
        .map(|(_, url)| url);
    match best {
        Some(url) => Ok(TitleLogoResult::Available { url }),
        None => Ok(TitleLogoResult::Missing),
    }
}

#[uniffi::export(async_runtime = "tokio")]
pub async fn load_title_logo(
    anilist_id: u32,
    read_token: String,
    credential_scope: String,
) -> Result<TitleLogoResult, CatalogError> {
    let anizip_key = format!("anizip:title-logo:v1:{anilist_id}");
    let _anizip_req = cache::request(&anizip_key).await;
    let anizip_result = if let Some((hit, _)) = cache::get::<TitleLogoResult>(&anizip_key).await {
        Ok(hit)
    } else {
        match fetch_anizip_title_logo(anilist_id).await {
            Ok(result) => {
                let ttl = match &result {
                    TitleLogoResult::Available { .. } => Duration::from_secs(7 * 24 * 3600),
                    _ => Duration::from_secs(1800),
                };
                cache::put(&anizip_key, result.clone(), ttl).await;
                Ok(result)
            }
            Err(err) => Err(err),
        }
    };

    if let Ok(TitleLogoResult::Available { url }) = anizip_result {
        return Ok(TitleLogoResult::Available { url });
    }

    let token = read_token.trim();
    let scope = credential_scope;
    let valid_scope = !scope.is_empty()
        && scope.len() <= 64
        && scope
            .bytes()
            .all(|c| c.is_ascii_alphanumeric() || c == b'-');

    if token.is_empty() || !valid_scope {
        return anizip_result;
    }

    let key = format!("{}:title-logo:v1", artwork_key(API, &scope, anilist_id));
    let _request = cache::request(&key).await;
    if let Some((hit, _)) = cache::get::<TitleLogoResult>(&key).await {
        return Ok(hit);
    }
    let details = crate::anilist::load_anime(anilist_id).await?;
    let result = find_title_logo(API, None, &details, token, &scope).await?;
    let ttl = match &result {
        TitleLogoResult::Available { .. } => Duration::from_secs(7 * 24 * 3600),
        _ => Duration::from_secs(1800),
    };
    cache::put(&key, result.clone(), ttl).await;
    Ok(result)
}

async fn find_title_logo(
    base: &str,
    custom: Option<(&reqwest::Client, &network::Budget)>,
    details: &Details,
    token: &str,
    scope: &str,
) -> Result<TitleLogoResult, CatalogError> {
    let reviewed = REVIEWED_ENTRIES
        .as_ref()
        .map_err(|()| CatalogError::InvalidResponse)?;
    let (kind, id) =
        if let Some(entry) = reviewed.iter().find(|entry| entry.anilist_id == details.id) {
            let Some(id) = entry.tmdb_id else {
                return Ok(TitleLogoResult::Unmatched);
            };
            if let Some(url) = entry.logo.as_deref().and_then(logo_url) {
                return Ok(TitleLogoResult::Available { url });
            }
            (
                if entry.season.is_some() {
                    "tv"
                } else {
                    "movie"
                },
                id,
            )
        } else {
            match verified_locator(base, custom, details, token, scope).await? {
                Some((_, VerifiedLocator::Movie { id, .. })) => ("movie", id),
                Some((_, VerifiedLocator::Season { id, .. })) => ("tv", id),
                None => return Ok(TitleLogoResult::Unmatched),
            }
        };
    let assets = media_images(base, custom, kind, id, token, scope).await?;
    Ok(preferred_title_logo(&assets.logos))
}

async fn media_images(
    base: &str,
    custom: Option<(&reqwest::Client, &network::Budget)>,
    kind: &str,
    id: u32,
    token: &str,
    scope: &str,
) -> Result<ImagesResponse, CatalogError> {
    let key = format!("tmdb:images:1:{base}:{scope}:{kind}:{id}");
    let _request = cache::request(&key).await;
    if custom.is_none()
        && let Some((hit, _)) = cache::get(&key).await
    {
        return Ok(hit);
    }
    let result: ImagesResponse = tmdb_with(
        &format!("{base}/{kind}/{id}/images"),
        token,
        &[("include_image_language", "null,en,ja")],
        custom,
    )
    .await?;
    if custom.is_none() {
        cache::put(&key, result.clone(), Duration::from_secs(1800)).await;
    }
    Ok(result)
}

fn logo_url(path: &str) -> Option<String> {
    let name = path.strip_prefix('/')?;
    if !name
        .bytes()
        .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'-' | b'_'))
    {
        return None;
    }
    let size = if name.ends_with(".svg") {
        "original"
    } else if name.ends_with(".png") {
        "w500"
    } else {
        return None;
    };
    Some(format!("{CDN}{size}/{name}"))
}

fn preferred_title_logo(assets: &[ImageAsset]) -> TitleLogoResult {
    let preferred = assets
        .iter()
        .filter_map(|asset| {
            let language = match asset.iso_639_1.as_deref() {
                Some("en") => 0,
                Some("ja") => 1,
                None | Some("") => 2,
                _ => return None,
            };
            Some((language, asset, logo_url(&asset.file_path)?))
        })
        .min_by(|(a_lang, a, _), (b_lang, b, _)| {
            a_lang
                .cmp(b_lang)
                .then_with(|| b.vote_average.total_cmp(&a.vote_average))
                .then_with(|| b.width.cmp(&a.width))
        });
    match preferred {
        Some((_, _, url)) => TitleLogoResult::Available { url },
        None if assets
            .iter()
            .any(|asset| logo_url(&asset.file_path).is_some())
            || assets.is_empty() =>
        {
            TitleLogoResult::Missing
        }
        None => TitleLogoResult::UnsupportedFormat,
    }
}

#[allow(clippy::too_many_arguments)]
async fn find_artwork(
    api_base: &str,
    custom: Option<(&reqwest::Client, &network::Budget)>,
    anime: &Details,
    token: &str,
    full: bool,
    include_stills: bool,
    scope: &str,
    poster_key: &str,
) -> Result<Option<Artwork>, CatalogError> {
    let base = api_base.trim_end_matches('/');
    let Some((key, selected)) = verified_locator(base, custom, anime, token, scope).await? else {
        return Ok(None);
    };
    let (kind, media_id, poster, fallback_backdrop, stills) = match selected {
        VerifiedLocator::Movie {
            id,
            poster,
            backdrop,
        } => ("movie", id, poster, backdrop, Vec::new()),
        VerifiedLocator::Season {
            id,
            number,
            premiere,
            episode_count,
            poster,
            backdrop,
        } => {
            let stills = if full
                && include_stills
                && full_episode_map(
                    anime.episodes,
                    episode_count,
                    premiere
                        .as_ref()
                        .is_some_and(|date| date_string(&anime.start_date).as_ref() == Some(date)),
                ) {
                let season: TvSeason = tmdb_with(
                    &format!("{base}/tv/{id}/season/{number}"),
                    token,
                    &[],
                    custom,
                )
                .await?;
                if season.season_number != number || season.air_date != premiere {
                    if custom.is_none() {
                        cache::remove(&key).await;
                        cache::remove(poster_key).await;
                    }
                    return Ok(None);
                }
                if Some(season.episodes.len() as u32) == anime.episodes
                    && season
                        .episodes
                        .iter()
                        .enumerate()
                        .all(|(index, ep)| ep.episode_number == index as u32 + 1)
                {
                    season.episodes
                } else {
                    // Still images require an exact episode crosswalk, even for a matched season.
                    Vec::new()
                }
            } else {
                Vec::new()
            };
            ("tv", id, poster, backdrop, stills)
        }
    };

    let (backdrop_path, logo_path) = if full {
        let images = media_images(base, custom, kind, media_id, token, scope).await;
        match images {
            Ok(assets) => {
                let backdrop = select_backdrop(&assets.backdrops).or(fallback_backdrop);
                let logo = select_logo(&assets.logos);
                (backdrop, logo)
            }
            Err(CatalogError::Unauthorized) => return Err(CatalogError::Unauthorized),
            Err(_) => (fallback_backdrop, None),
        }
    } else {
        (fallback_backdrop, None)
    };

    let config = configuration(base, custom, token).await?;
    Ok(Some(Artwork {
        poster: image(&config.poster_sizes, "w342", poster.as_deref()),
        backdrop: image(&config.backdrop_sizes, "w780", backdrop_path.as_deref()),
        logo: image(
            &config.logo_sizes,
            "w500",
            logo_path
                .as_deref()
                .filter(|path| path.to_ascii_lowercase().ends_with(".png")),
        ),
        episodes: stills
            .into_iter()
            .filter_map(|episode| {
                image(&config.still_sizes, "w300", episode.still_path.as_deref()).map(|url| {
                    EpisodeArtwork {
                        number: episode.episode_number,
                        url,
                    }
                })
            })
            .collect(),
    }))
}

fn select_backdrop(backdrops: &[ImageAsset]) -> Option<String> {
    backdrops
        .iter()
        .filter(|asset| !asset.file_path.trim().is_empty())
        .min_by(|a, b| {
            let tier_a = match a.iso_639_1.as_deref().map(str::trim) {
                None | Some("") => 0u8,
                Some("en") => 1u8,
                Some("ja") => 2u8,
                _ => 3u8,
            };
            let tier_b = match b.iso_639_1.as_deref().map(str::trim) {
                None | Some("") => 0u8,
                Some("en") => 1u8,
                Some("ja") => 2u8,
                _ => 3u8,
            };
            tier_a
                .cmp(&tier_b)
                .then_with(|| b.vote_average.total_cmp(&a.vote_average))
                .then_with(|| b.width.cmp(&a.width))
        })
        .map(|asset| asset.file_path.clone())
}

fn select_logo(logos: &[ImageAsset]) -> Option<String> {
    logos
        .iter()
        .filter(|asset| {
            asset
                .file_path
                .trim()
                .to_ascii_lowercase()
                .ends_with(".png")
        })
        .filter_map(|asset| {
            let tier = match asset.iso_639_1.as_deref().map(str::trim) {
                Some("en") => 0u8,
                Some("ja") => 1u8,
                _ => return None,
            };
            Some((tier, asset))
        })
        .min_by(|(tier_a, a), (tier_b, b)| {
            tier_a
                .cmp(tier_b)
                .then_with(|| b.vote_average.total_cmp(&a.vote_average))
                .then_with(|| b.width.cmp(&a.width))
        })
        .map(|(_, asset)| asset.file_path.clone())
}

async fn resolve_locator(
    base: &str,
    custom: Option<(&reqwest::Client, &network::Budget)>,
    anime: &Details,
    token: &str,
) -> Result<Option<VerifiedLocator>, CatalogError> {
    let format_str = anime.format.as_deref();
    let (try_tv, try_movie) = match format_str {
        Some("MOVIE") => (false, true),
        Some("TV" | "TV_SHORT") => (true, false),
        Some("OVA" | "ONA" | "SPECIAL") => (true, anime.episodes == Some(1)),
        _ => return Ok(None),
    };
    let Some(year) = anime.start_date.year else {
        return Ok(None);
    };
    let date = date_string(&anime.start_date);
    let names: Vec<&str> = [
        anime.title.native.as_deref(),
        anime.title.english.as_deref(),
        anime.title.romaji.as_deref(),
    ]
    .into_iter()
    .flatten()
    .chain(anime.synonyms.iter().map(String::as_str))
    .filter(|name| !name.trim().is_empty())
    .collect();
    let mut identities: HashSet<String> = names.iter().map(|name| normalize(name)).collect();
    let roots: Vec<&str> = names.iter().filter_map(|name| season_root(name)).collect();
    if try_tv {
        identities.extend(roots.iter().map(|name| normalize(name)));
    }
    let allow_special_season = matches!(format_str, Some("OVA" | "SPECIAL")) && date.is_some();

    if try_tv
        && let Some(locator) = resolve_tv_locator(
            base,
            custom,
            anime,
            token,
            year,
            date.as_deref(),
            &names,
            &identities,
            &roots,
            allow_special_season,
        )
        .await?
    {
        return Ok(Some(locator));
    }

    if try_movie {
        return resolve_movie_locator(
            base,
            custom,
            token,
            year,
            date.as_deref(),
            &names,
            &identities,
        )
        .await;
    }

    Ok(None)
}

#[allow(clippy::too_many_arguments)]
async fn resolve_tv_locator(
    base: &str,
    custom: Option<(&reqwest::Client, &network::Budget)>,
    anime: &Details,
    token: &str,
    year: u16,
    date: Option<&str>,
    names: &[&str],
    identities: &HashSet<String>,
    roots: &[&str],
    allow_special_season: bool,
) -> Result<Option<VerifiedLocator>, CatalogError> {
    let sequel = anime.has_prequel || !roots.is_empty();
    let mut searched = HashSet::new();
    let mut matches = HashMap::new();
    let queries: Vec<&str> = if sequel && !roots.is_empty() {
        roots.iter().copied().chain(names.iter().copied()).collect()
    } else {
        names.to_vec()
    };
    for name in queries
        .into_iter()
        .filter(|name| searched.insert(normalize(name)))
        .take(2)
    {
        let response: SearchResponse = tmdb_with(
            &format!("{base}/search/tv"),
            token,
            &[("query", name), ("include_adult", "false")],
            custom,
        )
        .await?;
        for candidate in response.results {
            if !candidate.matches_identity(identities, false) {
                continue;
            }
            let premiere = candidate.premiere(false);
            let matches_date = date.map_or_else(
                || premiere.is_some_and(|value| value.get(..4) == Some(year.to_string().as_str())),
                |d| premiere == Some(d),
            );
            if matches_date || (sequel && date.is_some()) {
                matches.insert(candidate.id, candidate);
            }
        }
        if matches.len() == 1 && !sequel {
            break;
        }
    }
    if matches.len() != 1 {
        return Ok(None);
    }
    let (id, candidate) = matches.into_iter().next().unwrap();
    let show: TvShow = tmdb_with(&format!("{base}/tv/{id}"), token, &[], custom).await?;
    let seasons: Vec<_> = show
        .seasons
        .into_iter()
        .filter(|season| {
            let valid_season_num =
                season.season_number > 0 || (allow_special_season && season.season_number == 0);
            valid_season_num
                && date.map_or_else(
                    || {
                        !sequel
                            && season.season_number == 1
                            && season.air_date.as_deref().is_some_and(|value| {
                                value.get(..4) == Some(year.to_string().as_str())
                            })
                    },
                    |d| season.air_date.as_deref() == Some(d),
                )
                && (season.episode_count == 0
                    || anime
                        .episodes
                        .is_none_or(|count| count == season.episode_count))
        })
        .collect();
    if seasons.len() != 1 {
        return Ok(None);
    }
    let season = &seasons[0];
    let poster = season.poster_path.clone().or_else(|| {
        (season.season_number == 1)
            .then_some(show.poster_path)
            .flatten()
    });
    let backdrop = show.backdrop_path.or(candidate.backdrop_path);
    Ok(Some(VerifiedLocator::Season {
        id,
        number: season.season_number,
        premiere: season.air_date.clone(),
        episode_count: season.episode_count,
        poster,
        backdrop,
    }))
}

async fn resolve_movie_locator(
    base: &str,
    custom: Option<(&reqwest::Client, &network::Budget)>,
    token: &str,
    year: u16,
    date: Option<&str>,
    names: &[&str],
    identities: &HashSet<String>,
) -> Result<Option<VerifiedLocator>, CatalogError> {
    let mut searched = HashSet::new();
    let mut matches = HashMap::new();
    for name in names
        .iter()
        .copied()
        .filter(|name| searched.insert(normalize(name)))
        .take(2)
    {
        let response: SearchResponse = tmdb_with(
            &format!("{base}/search/movie"),
            token,
            &[("query", name), ("include_adult", "false")],
            custom,
        )
        .await?;
        for candidate in response.results {
            if !candidate.matches_identity(identities, true) {
                continue;
            }
            let premiere = candidate.premiere(true);
            let matches_date = date.map_or_else(
                || premiere.is_some_and(|value| value.get(..4) == Some(year.to_string().as_str())),
                |d| premiere == Some(d),
            );
            if matches_date {
                matches.insert(candidate.id, candidate);
            }
        }
        if matches.len() == 1 {
            break;
        }
    }
    if matches.len() != 1 {
        return Ok(None);
    }
    let (id, candidate) = matches.into_iter().next().unwrap();
    Ok(Some(VerifiedLocator::Movie {
        id,
        poster: candidate.poster_path,
        backdrop: candidate.backdrop_path,
    }))
}

impl Candidate {
    fn premiere(&self, movie: bool) -> Option<&str> {
        if movie {
            self.release_date.as_deref()
        } else {
            self.first_air_date.as_deref()
        }
    }

    fn matches_identity(&self, names: &HashSet<String>, movie: bool) -> bool {
        let titles = if movie {
            [&self.title, &self.original_title]
        } else {
            [&self.name, &self.original_name]
        };
        !self.adult
            && self.original_language == "ja"
            && self.genre_ids.contains(&16)
            && titles
                .into_iter()
                .flatten()
                .any(|title| names.contains(&normalize(title)))
    }
}

fn season_root(title: &str) -> Option<&str> {
    [" Season ", " season ", " Part ", " Cour ", " 第"]
        .into_iter()
        .filter_map(|marker| title.rsplit_once(marker))
        .find(|(_, suffix)| suffix.chars().next().is_some_and(|c| c.is_ascii_digit()))
        .map(|(root, _)| root.trim_end_matches([' ', ':', '-']))
        .filter(|root| !root.is_empty())
}

fn full_episode_map(episodes: Option<u32>, season_count: u32, exact_date: bool) -> bool {
    exact_date && season_count > 0 && episodes == Some(season_count)
}

fn normalize(text: &str) -> String {
    text.nfkc()
        .flat_map(char::to_lowercase)
        .filter(|c| c.is_alphanumeric())
        .collect()
}

fn date_string(date: &ReleaseDate) -> Option<String> {
    Some(format!(
        "{:04}-{:02}-{:02}",
        date.year?, date.month?, date.day?
    ))
}

fn image(sizes: &[String], preferred: &str, path: Option<&str>) -> Option<String> {
    let name = path?.strip_prefix('/')?;
    if name.is_empty()
        || !name
            .bytes()
            .all(|byte| byte.is_ascii_alphanumeric() || matches!(byte, b'.' | b'-' | b'_'))
        || ![".jpg", ".jpeg", ".png", ".webp"]
            .iter()
            .any(|ext| name.ends_with(ext))
    {
        return None;
    }
    let target = preferred.strip_prefix('w')?.parse::<u32>().ok()?;
    let size = sizes
        .iter()
        .filter_map(|size| Some((size, size.strip_prefix('w')?.parse::<u32>().ok()?)))
        .min_by_key(|(_, width)| width.abs_diff(target))?
        .0;
    Some(format!("{CDN}{size}/{name}"))
}

fn is_tmdb_v3_api_key(token: &str) -> bool {
    let trimmed = token.trim();
    trimmed.len() == 32 && trimmed.bytes().all(|b| b.is_ascii_hexdigit())
}

fn attach_tmdb_auth(request: reqwest::RequestBuilder, token: &str) -> reqwest::RequestBuilder {
    let trimmed = token.trim();
    if is_tmdb_v3_api_key(trimmed) {
        request.query(&[("api_key", trimmed)])
    } else {
        request.bearer_auth(trimmed)
    }
}

async fn tmdb_with<T: serde::de::DeserializeOwned>(
    url: &str,
    token: &str,
    params: &[(&str, &str)],
    custom: Option<(&reqwest::Client, &network::Budget)>,
) -> Result<T, CatalogError> {
    match custom {
        Some((client, budget)) => {
            let request = attach_tmdb_auth(client.get(url), token).query(params);
            network::json_with_budget(budget, request).await
        }
        None => {
            let request = attach_tmdb_auth(network::client()?.get(url), token).query(params);
            network::json(Origin::Tmdb, request).await
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::{Read, Write};
    use std::net::TcpListener;

    #[test]
    fn title_logo_prefers_language_supports_svg_and_distinguishes_missing() {
        let assets: ImagesResponse = serde_json::from_str(
            r#"{"logos":[
            {"file_path":"/ja_logo.png","iso_639_1":"ja","width":1000},
            {"file_path":"/en_logo.svg","iso_639_1":"en","width":500}
        ]}"#,
        )
        .unwrap();
        assert_eq!(
            preferred_title_logo(&assets.logos),
            TitleLogoResult::Available {
                url: "https://image.tmdb.org/t/p/original/en_logo.svg".into(),
            }
        );
        assert_eq!(preferred_title_logo(&[]), TitleLogoResult::Missing);
        let invalid: ImagesResponse =
            serde_json::from_str(r#"{"logos":[{"file_path":"/x.jpg","iso_639_1":"en"}]}"#).unwrap();
        assert_eq!(
            preferred_title_logo(&invalid.logos),
            TitleLogoResult::UnsupportedFormat
        );
        assert!(logo_url("/../x.png").is_none());
    }

    #[test]
    fn details_without_poster_do_not_suppress_poster_recheck() {
        let mut artwork = Artwork {
            poster: None,
            backdrop: Some("reviewed-backdrop".to_owned()),
            logo: None,
            episodes: Vec::new(),
        };
        assert!(!reusable_poster(Some(&artwork)));
        assert!(reusable_poster(None));
        artwork.poster = Some("poster".to_owned());
        assert!(reusable_poster(Some(&artwork)));
    }

    #[test]
    fn detects_tmdb_v3_api_key_vs_v4_bearer_token() {
        assert!(is_tmdb_v3_api_key("0123456789abcdef0123456789abcdef"));
        assert!(is_tmdb_v3_api_key("  0123456789ABCDEF0123456789abcdef  "));
        assert!(!is_tmdb_v3_api_key(
            "eyJhbGciOiJIUzI1NiJ9.payload.signature"
        ));
        assert!(!is_tmdb_v3_api_key("too-short"));
        assert!(!is_tmdb_v3_api_key("zzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzz"));
    }

    #[test]
    fn title_matching_requires_an_exact_date_and_keeps_part_numbers() {
        let candidate: Candidate = serde_json::from_str(
            r#"{"id":2,"original_language":"ja","name":"タイトル ２","first_air_date":"2026-01-02","genre_ids":[16]}"#,
        )
        .unwrap();
        assert!(candidate.matches_identity(&HashSet::from([normalize("タイトル2")]), false));
        assert!(!candidate.matches_identity(&HashSet::from([normalize("タイトル 1")]), false));
        assert_eq!(candidate.premiere(false), Some("2026-01-02"));
        assert_eq!(season_root("Title Season 2"), Some("Title"));
        assert!(!full_episode_map(Some(12), 24, true));
    }

    #[test]
    fn artwork_urls_stay_on_the_configured_cdn() {
        let sizes = vec!["original".into(), "w185".into(), "w342".into()];
        assert_eq!(
            image(&sizes, "w300", Some("/poster.png")),
            Some(format!("{CDN}w342/poster.png"))
        );
        assert_eq!(
            image(&sizes, "w300", Some("//evil.example/image.png")),
            None
        );
        assert_eq!(image(&sizes, "w300", Some("/x.png?token=secret")), None);
    }

    #[test]
    fn empty_token_skips_tmdb_immediately_and_memory_cache_stays_bounded() {
        let rt = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap();
        let summary = AnimeSummary {
            id: 42,
            title: crate::anilist::Titles {
                english: Some("Test".into()),
                romaji: None,
                native: None,
            },
            season_year: Some(2026),
            format: Some("TV".into()),
            status: None,
            duration: None,
            genres: Vec::new(),
            start_date: None,
            average_score: None,
            episodes: Some(12),
            cover_image: None,
            banner_image: None,
        };
        assert!(
            rt.block_on(load_poster(summary, "   ".into()))
                .unwrap()
                .is_none()
        );

        clear_memory_cache();
        for idx in 0..300 {
            remember_artwork(
                &format!("art-{idx}"),
                false,
                None,
                Duration::from_secs(60 + idx as u64),
            );
        }
        assert_eq!(CACHE.lock().unwrap().len(), 256);
        assert!(cached_artwork("art-0", false).is_none());
        assert!(cached_artwork("art-299", false).is_some());
        clear_memory_cache();
    }

    fn spawn_tmdb_mock(
        routes: Vec<(&'static str, String)>,
    ) -> (String, std::thread::JoinHandle<()>) {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        let handle = std::thread::spawn(move || {
            for _ in 0..routes.len() {
                let (mut stream, _) = listener.accept().unwrap();
                let mut buf = [0u8; 4096];
                let n = stream.read(&mut buf).unwrap_or(0);
                let req = String::from_utf8_lossy(&buf[..n]);
                let path = req
                    .lines()
                    .next()
                    .and_then(|line| line.split_whitespace().nth(1))
                    .unwrap_or("");
                let body = routes
                    .iter()
                    .find(|(prefix, _)| path.starts_with(prefix))
                    .map(|(_, b)| b.as_str())
                    .unwrap_or("{}");
                let reply = format!(
                    "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
                    body.len()
                );
                stream.write_all(reply.as_bytes()).unwrap();
            }
        });
        (format!("http://{addr}"), handle)
    }

    fn sample_details(id: u32, title: &str, format: &str, episodes: Option<u32>) -> Details {
        Details {
            id,
            title: crate::anilist::Titles {
                english: Some(title.into()),
                romaji: Some(title.into()),
                native: None,
            },
            synonyms: Vec::new(),
            description: None,
            format: Some(format.into()),
            status: Some("FINISHED".into()),
            duration: Some(24),
            season: None,
            season_year: Some(2026),
            genres: Vec::new(),
            studios: Vec::new(),
            episodes,
            average_score: Some(85),
            start_date: ReleaseDate {
                year: Some(2026),
                month: Some(4),
                day: Some(1),
            },
            cover_image: None,
            banner_image: None,
            trailer: None,
            next_airing_episode: None,
            related: Vec::new(),
            has_prequel: false,
        }
    }

    fn mock_config_json() -> String {
        serde_json::json!({
            "images": {
                "secure_base_url": CDN,
                "poster_sizes": ["w185", "w342"],
                "backdrop_sizes": ["w300", "w780"],
                "logo_sizes": ["w300", "w500"],
                "still_sizes": ["w185", "w300"]
            }
        })
        .to_string()
    }

    #[test]
    fn find_artwork_populates_textless_backdrop_png_logo_and_aligned_stills() {
        let routes = vec![
            (
                "/search/tv",
                serde_json::json!({
                    "results": [{
                        "id": 500,
                        "adult": false,
                        "original_language": "ja",
                        "name": "Still Test",
                        "first_air_date": "2026-04-01",
                        "genre_ids": [16],
                        "poster_path": "/show_poster.jpg"
                    }]
                })
                .to_string(),
            ),
            (
                "/tv/500/season/1",
                serde_json::json!({
                    "season_number": 1,
                    "air_date": "2026-04-01",
                    "episodes": [
                        { "episode_number": 1, "still_path": "/ep1.jpg" },
                        { "episode_number": 2, "still_path": "/ep2.jpg" }
                    ]
                })
                .to_string(),
            ),
            (
                "/tv/500/images",
                serde_json::json!({
                    "backdrops": [
                        { "file_path": "/en_backdrop.jpg", "iso_639_1": "en", "width": 1920, "vote_average": 9.0 },
                        { "file_path": "/textless_backdrop.jpg", "iso_639_1": null, "width": 1920, "vote_average": 6.0 }
                    ],
                    "logos": [
                        { "file_path": "/vector.svg", "iso_639_1": "en", "width": 1000, "vote_average": 10.0 },
                        { "file_path": "/ja_logo.png", "iso_639_1": "ja", "width": 800, "vote_average": 8.0 },
                        { "file_path": "/en_logo.png", "iso_639_1": "en", "width": 600, "vote_average": 5.0 }
                    ]
                })
                .to_string(),
            ),
            (
                "/tv/500",
                serde_json::json!({
                    "poster_path": "/tv_poster.jpg",
                    "seasons": [{
                        "season_number": 1,
                        "air_date": "2026-04-01",
                        "episode_count": 2,
                        "poster_path": "/s1_poster.jpg"
                    }]
                })
                .to_string(),
            ),
            ("/configuration", mock_config_json()),
        ];

        let (base_url, server) = spawn_tmdb_mock(routes);
        let rt = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap();
        let client = reqwest::Client::builder().build().unwrap();
        let budget = network::Budget::new(30);

        let artwork = rt
            .block_on(lookup_artwork_at(
                &base_url,
                Some((&client, &budget)),
                sample_details(101, "Still Test", "ONA", Some(2)),
                "valid-token".into(),
                true,
            ))
            .unwrap()
            .expect("expected resolved ONA artwork");

        assert_eq!(
            artwork.poster.as_deref(),
            Some("https://image.tmdb.org/t/p/w342/s1_poster.jpg")
        );
        assert_eq!(
            artwork.backdrop.as_deref(),
            Some("https://image.tmdb.org/t/p/w780/textless_backdrop.jpg")
        );
        assert_eq!(
            artwork.logo.as_deref(),
            Some("https://image.tmdb.org/t/p/w500/en_logo.png")
        );
        assert_eq!(artwork.episodes.len(), 2);
        assert_eq!(
            artwork.episodes[0].url,
            "https://image.tmdb.org/t/p/w300/ep1.jpg"
        );
        server.join().unwrap();
    }

    #[test]
    fn supports_movie_and_ova_special_with_ja_logo_fallback() {
        let routes = vec![
            (
                "/search/tv",
                serde_json::json!({ "results": [] }).to_string(),
            ),
            (
                "/search/movie",
                serde_json::json!({
                    "results": [{
                        "id": 900,
                        "adult": false,
                        "original_language": "ja",
                        "title": "Still OVA",
                        "release_date": "2026-04-01",
                        "genre_ids": [16],
                        "poster_path": "/ova_poster.jpg"
                    }]
                })
                .to_string(),
            ),
            (
                "/movie/900/images",
                serde_json::json!({
                    "backdrops": [
                        { "file_path": "/ova_bg.jpg", "iso_639_1": "ja", "width": 1280, "vote_average": 5.0 }
                    ],
                    "logos": [
                        { "file_path": "/ova_ja_logo.png", "iso_639_1": "ja", "width": 500, "vote_average": 5.0 }
                    ]
                })
                .to_string(),
            ),
            ("/configuration", mock_config_json()),
        ];

        let (base_url, server) = spawn_tmdb_mock(routes);
        let rt = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap();
        let client = reqwest::Client::builder().build().unwrap();
        let budget = network::Budget::new(30);

        let artwork = rt
            .block_on(lookup_artwork_at(
                &base_url,
                Some((&client, &budget)),
                sample_details(202, "Still OVA", "OVA", Some(1)),
                "valid-token".into(),
                true,
            ))
            .unwrap()
            .expect("expected single-episode OVA movie match");

        assert_eq!(
            artwork.poster.as_deref(),
            Some("https://image.tmdb.org/t/p/w342/ova_poster.jpg")
        );
        assert_eq!(
            artwork.backdrop.as_deref(),
            Some("https://image.tmdb.org/t/p/w780/ova_bg.jpg")
        );
        assert_eq!(
            artwork.logo.as_deref(),
            Some("https://image.tmdb.org/t/p/w500/ova_ja_logo.png")
        );
        assert!(artwork.episodes.is_empty());
        server.join().unwrap();
    }
}
