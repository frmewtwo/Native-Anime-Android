use crate::{
    anilist::{Details, ReleaseDate},
    network::{self, CatalogError, Origin},
};
use serde::Deserialize;
use std::{
    collections::{HashMap, HashSet},
    sync::{LazyLock, Mutex},
    time::{Duration, Instant},
};
use tokio::sync::OnceCell;
use unicode_normalization::UnicodeNormalization;

const API: &str = "https://api.themoviedb.org/3";
const CONFIG: &str = "https://api.themoviedb.org/3/configuration";
const CDN: &str = "https://image.tmdb.org/t/p/";
static CONFIGURATION: OnceCell<ImageConfiguration> = OnceCell::const_new();
static CACHE: LazyLock<Mutex<HashMap<u32, CachedArtwork>>> =
    LazyLock::new(|| Mutex::new(HashMap::new()));

#[derive(Clone, uniffi::Record)]
pub struct Artwork {
    pub poster: Option<String>,
    pub backdrop: Option<String>,
    pub logo: Option<String>,
    pub episodes: Vec<EpisodeArtwork>,
}

#[derive(Clone, uniffi::Record)]
pub struct EpisodeArtwork {
    pub number: u32,
    pub url: String,
}

struct CachedArtwork {
    expires: Instant,
    value: Option<Artwork>,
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
}

#[derive(Deserialize)]
struct TvSeason {
    season_number: u32,
    air_date: Option<String>,
    episodes: Vec<TvEpisode>,
    poster_path: Option<String>,
}

#[derive(Deserialize)]
struct TvEpisode {
    episode_number: u32,
    still_path: Option<String>,
}

#[derive(Deserialize)]
struct Movie {
    poster_path: Option<String>,
}

#[uniffi::export(async_runtime = "tokio")]
pub async fn load_artwork(
    anime: Details,
    read_token: String,
) -> Result<Option<Artwork>, CatalogError> {
    let token = read_token.trim();
    if token.is_empty() {
        return Ok(None);
    }
    if let Some(cached) = CACHE.lock().unwrap().get(&anime.id)
        && cached.expires > Instant::now()
    {
        return Ok(cached.value.clone());
    }

    let reviewed: Vec<Reviewed> = serde_json::from_str(include_str!("reviewed_artwork.json"))
        .map_err(|_| CatalogError::InvalidResponse)?;
    let result = if let Some(entry) = reviewed.iter().find(|entry| entry.anilist_id == anime.id) {
        reviewed_artwork(entry, token).await?
    } else {
        find_artwork(&anime, token).await?
    };
    let mut cache = CACHE.lock().unwrap();
    if cache.len() >= 256
        && let Some(oldest) = cache
            .iter()
            .min_by_key(|(_, item)| item.expires)
            .map(|(id, _)| *id)
    {
        cache.remove(&oldest);
    }
    let ttl = if result.is_some() {
        30 * 24 * 3600
    } else {
        24 * 3600
    };
    cache.insert(
        anime.id,
        CachedArtwork {
            expires: Instant::now() + Duration::from_secs(ttl),
            value: result.clone(),
        },
    );
    Ok(result)
}

async fn configuration(token: &str) -> Result<&'static ImageConfiguration, CatalogError> {
    CONFIGURATION
        .get_or_try_init(|| async {
            let response: ConfigurationResponse = tmdb(CONFIG, token, &[]).await?;
            if response.images.secure_base_url != CDN {
                return Err(CatalogError::InvalidResponse);
            }
            Ok(response.images)
        })
        .await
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

async fn find_artwork(anime: &Details, token: &str) -> Result<Option<Artwork>, CatalogError> {
    let movie = match anime.format.as_deref() {
        Some("MOVIE") if !anime.has_prequel => true,
        Some("TV") if !anime.has_prequel && anime.episodes.is_some_and(|count| count > 0) => false,
        _ => return Ok(None),
    };
    let Some(date) = date_string(&anime.start_date) else {
        return Ok(None);
    };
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
    let all_names: HashSet<String> = names.iter().map(|name| normalize(name)).collect();
    let mut searched = HashSet::new();
    let mut matches = HashSet::new();
    let kind = if movie { "movie" } else { "tv" };
    for name in names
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
            if candidate.matches(&all_names, &date, movie) {
                matches.insert(candidate.id);
            }
        }
    }
    if matches.len() != 1 {
        return Ok(None);
    }
    let id = matches.into_iter().next().unwrap();
    let (poster, stills) = if movie {
        let media: Movie = tmdb(&format!("{API}/movie/{id}"), token, &[]).await?;
        (media.poster_path, Vec::new())
    } else {
        let season: TvSeason = tmdb(&format!("{API}/tv/{id}/season/1"), token, &[]).await?;
        if season.season_number != 1
            || season.air_date.as_deref() != Some(date.as_str())
            || Some(season.episodes.len() as u32) != anime.episodes
            || !season
                .episodes
                .iter()
                .enumerate()
                .all(|(index, episode)| episode.episode_number == index as u32 + 1)
        {
            return Ok(None);
        }
        (season.poster_path, season.episodes)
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

impl Candidate {
    fn matches(&self, names: &HashSet<String>, date: &str, movie: bool) -> bool {
        let (titles, premiere) = if movie {
            ([&self.title, &self.original_title], &self.release_date)
        } else {
            ([&self.name, &self.original_name], &self.first_air_date)
        };
        !self.adult
            && self.original_language == "ja"
            && self.genre_ids.contains(&16)
            && premiere.as_deref() == Some(date)
            && titles
                .into_iter()
                .flatten()
                .any(|title| names.contains(&normalize(title)))
    }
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
    fn title_matching_requires_an_exact_date_and_keeps_part_numbers() {
        let candidate: Candidate = serde_json::from_str(
            r#"{"id":2,"original_language":"ja","name":"タイトル ２","first_air_date":"2026-01-02","genre_ids":[16]}"#,
        )
        .unwrap();
        assert!(candidate.matches(
            &HashSet::from([normalize("タイトル2")]),
            "2026-01-02",
            false
        ));
        assert!(!candidate.matches(
            &HashSet::from([normalize("タイトル 1")]),
            "2026-01-02",
            false
        ));
        assert!(!candidate.matches(
            &HashSet::from([normalize("タイトル2")]),
            "2026-01-03",
            false
        ));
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
}
