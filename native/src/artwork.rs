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
use tokio::sync::OnceCell;
use unicode_normalization::UnicodeNormalization;

const API: &str = "https://api.themoviedb.org/3";
const CONFIG: &str = "https://api.themoviedb.org/3/configuration";
const CDN: &str = "https://image.tmdb.org/t/p/";
static CONFIGURATION: OnceCell<ImageConfiguration> = OnceCell::const_new();
static SCOPE: RwLock<String> = RwLock::new(String::new());
static CACHE: LazyLock<Mutex<HashMap<String, CachedArtwork>>> =
    LazyLock::new(|| Mutex::new(HashMap::new()));
static REVIEWED_FINGERPRINT: LazyLock<u64> =
    LazyLock::new(|| cache::fingerprint(include_str!("reviewed_artwork.json")));
static REVIEWED_ENTRIES: LazyLock<Result<Vec<Reviewed>, ()>> =
    LazyLock::new(|| serde_json::from_str(include_str!("reviewed_artwork.json")).map_err(|_| ()));

pub(crate) fn clear_memory_cache() {
    CACHE.lock().unwrap_or_else(|e| e.into_inner()).clear();
}

#[derive(Clone, Deserialize, Serialize, uniffi::Record)]
pub struct Artwork {
    pub poster: Option<String>,
    pub backdrop: Option<String>,
    pub logo: Option<String>,
    pub episodes: Vec<EpisodeArtwork>,
}

#[derive(Clone, Deserialize, Serialize, uniffi::Record)]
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

#[derive(Deserialize)]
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
}

#[derive(Deserialize)]
struct SeasonPreview {
    season_number: u32,
    air_date: Option<String>,
    episode_count: u32,
    poster_path: Option<String>,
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
        genres: Vec::new(),
        episodes: summary.episodes,
        average_score: summary.average_score,
        start_date: summary.start_date.unwrap_or(ReleaseDate {
            year: summary.season_year,
            month: None,
            day: None,
        }),
        cover_image: summary.cover_image,
        banner_image: summary.banner_image,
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
    let token = read_token.trim();
    if token.is_empty() {
        return Ok(None);
    }
    let scope = SCOPE.read().unwrap_or_else(|e| e.into_inner()).clone();
    let key = format!("tmdb:2:{scope}:{:016x}:{}", *REVIEWED_FINGERPRINT, anime.id);
    if let Some(value) = cached_artwork(&key, full) {
        return Ok(value);
    }
    let _request = cache::request(&key).await;
    if let Some(value) = cached_artwork(&key, full) {
        return Ok(value);
    }
    let full_key = format!("{key}:full");
    if let Some((value, ttl)) = cache::get::<Option<Artwork>>(&full_key).await
        && (full || reusable_poster(value.as_ref()))
    {
        remember_artwork(&key, true, value.clone(), ttl);
        return Ok(value);
    }
    let poster_key = format!("{key}:poster");
    if !full && let Some((value, ttl)) = cache::get::<Option<Artwork>>(&poster_key).await {
        remember_artwork(&key, false, value.clone(), ttl);
        return Ok(value);
    }
    let reviewed = REVIEWED_ENTRIES
        .as_ref()
        .map_err(|()| CatalogError::InvalidResponse)?;
    let result = if let Some(entry) = reviewed.iter().find(|entry| entry.anilist_id == anime.id) {
        reviewed_artwork(entry, token).await?
    } else {
        find_artwork(&anime, token, full, &scope, &poster_key).await?
    };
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

async fn fetch_configuration(token: &str) -> Result<ImageConfiguration, CatalogError> {
    let response: ConfigurationResponse = tmdb(CONFIG, token, &[]).await?;
    if response.images.secure_base_url != CDN {
        return Err(CatalogError::InvalidResponse);
    }
    Ok(response.images)
}

async fn configuration(token: &str) -> Result<&'static ImageConfiguration, CatalogError> {
    CONFIGURATION
        .get_or_try_init(|| fetch_configuration(token))
        .await
}

#[uniffi::export(async_runtime = "tokio")]
pub async fn validate_tmdb_token(read_token: String) -> Result<(), CatalogError> {
    let token = read_token.trim();
    if token.is_empty() {
        return Err(CatalogError::Unauthorized);
    }
    fetch_configuration(token).await.map(|_| ())
}

async fn reviewed_artwork(entry: &Reviewed, token: &str) -> Result<Option<Artwork>, CatalogError> {
    if entry.tmdb_id.is_none() {
        return Ok(None);
    }
    if entry.evidence.trim().is_empty() || (!entry.episodes.is_empty() && entry.season.is_none()) {
        return Err(CatalogError::InvalidResponse);
    }
    let config = configuration(token).await?;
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
    },
    Season {
        id: u32,
        number: u32,
        premiere: Option<String>,
        episode_count: u32,
        poster: Option<String>,
    },
}

async fn find_artwork(
    anime: &Details,
    token: &str,
    full: bool,
    scope: &str,
    poster_key: &str,
) -> Result<Option<Artwork>, CatalogError> {
    let key = format!(
        "tmdb:identity:2:{scope}:{}:{:016x}",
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
    let selected = match cache::get::<VerifiedLocator>(&key).await {
        Some((locator, _)) => locator,
        None => {
            let Some(locator) = resolve_locator(anime, token).await? else {
                return Ok(None);
            };
            cache::put(&key, locator.clone(), Duration::from_secs(30 * 24 * 3600)).await;
            locator
        }
    };
    let (poster, stills) = match selected {
        VerifiedLocator::Movie { poster, .. } => (poster, Vec::new()),
        VerifiedLocator::Season {
            id,
            number,
            premiere,
            episode_count,
            poster,
        } => {
            let stills = if full
                && full_episode_map(
                    anime.episodes,
                    episode_count,
                    premiere
                        .as_ref()
                        .is_some_and(|date| date_string(&anime.start_date).as_ref() == Some(date)),
                ) {
                let season: TvSeason =
                    tmdb(&format!("{API}/tv/{id}/season/{number}"), token, &[]).await?;
                if season.season_number != number || season.air_date != premiere {
                    cache::remove(&key).await;
                    cache::remove(poster_key).await;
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
            (poster, stills)
        }
    };
    let config = configuration(token).await?;
    Ok(Some(Artwork {
        poster: image(&config.poster_sizes, "w342", poster.as_deref()),
        backdrop: None,
        logo: None,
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

async fn resolve_locator(
    anime: &Details,
    token: &str,
) -> Result<Option<VerifiedLocator>, CatalogError> {
    let movie = match anime.format.as_deref() {
        Some("MOVIE") => true,
        Some("TV" | "TV_SHORT") => false,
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
    if !movie {
        identities.extend(roots.iter().map(|name| normalize(name)));
    }
    let sequel = !movie && (anime.has_prequel || !roots.is_empty());
    let kind = if movie { "movie" } else { "tv" };
    let mut searched = HashSet::new();
    let mut matches = HashMap::new();
    let queries = if sequel && !roots.is_empty() {
        roots.into_iter().chain(names).collect::<Vec<_>>()
    } else {
        names
    };
    for name in queries
        .into_iter()
        .filter(|name| searched.insert(normalize(name)))
        .take(2)
    {
        let response: SearchResponse = tmdb(
            &format!("{API}/search/{kind}"),
            token,
            &[("query", name), ("include_adult", "false")],
        )
        .await?;
        for candidate in response.results {
            if !candidate.matches_identity(&identities, movie) {
                continue;
            }
            let premiere = candidate.premiere(movie);
            let matches_date = date.as_deref().map_or_else(
                || premiere.is_some_and(|value| value.get(..4) == Some(year.to_string().as_str())),
                |date| premiere == Some(date),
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
    if movie {
        return Ok(Some(VerifiedLocator::Movie {
            id,
            poster: candidate.poster_path,
        }));
    }
    let show: TvShow = tmdb(&format!("{API}/tv/{id}"), token, &[]).await?;
    let seasons: Vec<_> = show
        .seasons
        .into_iter()
        .filter(|season| {
            season.season_number > 0
                && date.as_deref().map_or_else(
                    || {
                        !sequel
                            && season.season_number == 1
                            && season.air_date.as_deref().is_some_and(|value| {
                                value.get(..4) == Some(year.to_string().as_str())
                            })
                    },
                    |date| season.air_date.as_deref() == Some(date),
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
    Ok(Some(VerifiedLocator::Season {
        id,
        number: season.season_number,
        premiere: season.air_date.clone(),
        episode_count: season.episode_count,
        poster,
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

async fn tmdb<T: serde::de::DeserializeOwned>(
    url: &str,
    token: &str,
    params: &[(&str, &str)],
) -> Result<T, CatalogError> {
    let request = network::client()?.get(url).bearer_auth(token).query(params);
    network::json(Origin::Tmdb, request).await
}

#[cfg(test)]
mod tests {
    use super::*;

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
}
