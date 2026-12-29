use crate::{
    cache,
    network::{self, CatalogError, Origin},
};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use std::{
    collections::VecDeque,
    sync::Mutex,
    time::{Duration, Instant},
};

const SEARCH_CACHE_LIMIT: usize = 16;
const SEARCH_CACHE_TTL: Duration = Duration::from_secs(60);
const PERSISTED_MEMORY_LIMIT: usize = 32;
const PERSISTED_TTL: Duration = Duration::from_secs(15 * 60);
static SEARCH_CACHE: Mutex<VecDeque<(String, Instant, Value)>> = Mutex::new(VecDeque::new());
static PERSISTED_MEMORY_CACHE: Mutex<VecDeque<(String, Instant, Value)>> =
    Mutex::new(VecDeque::new());

pub(crate) fn clear_search_cache() {
    SEARCH_CACHE
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .clear();
    PERSISTED_MEMORY_CACHE
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .clear();
}

fn read_memory_cache<T: serde::de::DeserializeOwned>(
    cache: &Mutex<VecDeque<(String, Instant, Value)>>,
    key: &str,
    ttl: Duration,
) -> Option<Result<T, CatalogError>> {
    let mut entries = cache.lock().unwrap_or_else(|e| e.into_inner());
    let now = Instant::now();
    entries.retain(|(_, inserted, _)| now.duration_since(*inserted) < ttl);
    entries
        .iter()
        .find(|(entry, _, _)| entry == key)
        .map(|(_, _, data)| T::deserialize(data).map_err(|_| CatalogError::InvalidResponse))
}

fn write_memory_cache(
    cache: &Mutex<VecDeque<(String, Instant, Value)>>,
    key: String,
    data: Value,
    limit: usize,
    ttl: Duration,
) {
    let mut entries = cache.lock().unwrap_or_else(|e| e.into_inner());
    let now = Instant::now();
    entries.retain(|(entry, inserted, _)| entry != &key && now.duration_since(*inserted) < ttl);
    if entries.len() >= limit {
        entries.pop_front();
    }
    entries.push_back((key, now, data));
}

const DISCOVERY_QUERY: &str = r#"
query Discovery($season: MediaSeason!, $year: Int!) {
  trending: Page(page: 1, perPage: 20) {
    media(type: ANIME, isAdult: false, sort: [TRENDING_DESC]) {
      ...AnimeSummary
    }
  }
  seasonal: Page(page: 1, perPage: 20) {
    media(type: ANIME, isAdult: false, season: $season, seasonYear: $year, sort: [POPULARITY_DESC]) {
      ...AnimeSummary
    }
  }
}
fragment AnimeSummary on Media {
  id
  title { english romaji native }
  seasonYear
  format
  status
  duration
  genres
  startDate { year month day }
  averageScore
  episodes
  coverImage { medium large extraLarge }
  bannerImage
}
"#;

#[derive(Clone, Copy, Debug, Deserialize, PartialEq, Eq, Serialize, uniffi::Enum)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum Season {
    Winter,
    Spring,
    Summer,
    Fall,
}

pub fn discovery_request(season: Season, year: u16) -> Value {
    json!({
        "query": DISCOVERY_QUERY,
        "variables": { "season": season, "year": year },
    })
}

#[derive(Debug, Deserialize, PartialEq, Eq, uniffi::Record)]
pub struct Discovery {
    pub trending: Shelf,
    pub seasonal: Shelf,
}

#[derive(Debug, Deserialize, PartialEq, Eq, uniffi::Record)]
pub struct Shelf {
    pub media: Vec<AnimeSummary>,
}

#[derive(Clone, Debug, Default, Deserialize, PartialEq, Eq, uniffi::Record)]
#[serde(rename_all = "camelCase")]
pub struct CoverImage {
    pub medium: Option<String>,
    pub large: Option<String>,
    pub extra_large: Option<String>,
}

#[derive(Debug, Deserialize, PartialEq, Eq, uniffi::Record)]
#[serde(rename_all = "camelCase")]
pub struct AnimeSummary {
    pub id: u32,
    pub title: Titles,
    pub season_year: Option<u16>,
    pub format: Option<String>,
    #[serde(default)]
    pub status: Option<String>,
    #[serde(default)]
    pub duration: Option<u32>,
    #[serde(default)]
    pub genres: Vec<String>,
    pub start_date: Option<ReleaseDate>,
    pub average_score: Option<u8>,
    pub episodes: Option<u32>,
    #[serde(default)]
    pub cover_image: Option<CoverImage>,
    #[serde(default)]
    pub banner_image: Option<String>,
}

#[derive(Debug, Deserialize, PartialEq, Eq, uniffi::Record)]
pub struct Titles {
    pub english: Option<String>,
    pub romaji: Option<String>,
    pub native: Option<String>,
}

#[derive(Debug)]
pub enum DiscoveryError {
    InvalidResponse(serde_json::Error),
    GraphQl,
    MissingData,
}

#[derive(Deserialize)]
struct Response<T> {
    data: Option<T>,
    #[serde(default)]
    errors: Vec<serde_json::Value>,
}

pub fn parse_discovery(body: &[u8]) -> Result<Discovery, DiscoveryError> {
    let response: Response<Discovery> =
        serde_json::from_slice(body).map_err(DiscoveryError::InvalidResponse)?;
    if !response.errors.is_empty() {
        return Err(DiscoveryError::GraphQl);
    }
    response.data.ok_or(DiscoveryError::MissingData)
}

const ENDPOINT: &str = "https://graphql.anilist.co";

const SEARCH_QUERY: &str = r#"
query Search($search: String!, $page: Int!) {
  Page(page: $page, perPage: 20) {
    pageInfo { hasNextPage }
    media(type: ANIME, isAdult: false, search: $search, sort: [SEARCH_MATCH]) {
      id title { english romaji native } seasonYear averageScore episodes
      format status duration genres startDate { year month day }
      coverImage { medium large extraLarge }
      bannerImage
    }
  }
}
"#;

const DETAILS_QUERY: &str = r#"
query Details($id: Int!) {
  Media(id: $id, type: ANIME, isAdult: false) {
    id title { english romaji native } synonyms description(asHtml: false)
    format status duration season seasonYear genres episodes averageScore
    startDate { year month day }
    coverImage { medium large extraLarge }
    bannerImage
    studios(isMain: true) { nodes { name } }
    trailer { id site thumbnail }
    nextAiringEpisode { airingAt episode }
    relations {
      edges {
        relationType
        node {
          id type isAdult format title { english romaji native } startDate { year month day }
          coverImage { medium large extraLarge }
          bannerImage
        }
      }
    }
  }
}
"#;

#[derive(Deserialize, uniffi::Record)]
#[serde(rename_all = "camelCase")]
pub struct SearchResults {
    pub media: Vec<AnimeSummary>,
    pub page_info: PageInfo,
}

#[derive(Deserialize, uniffi::Record)]
#[serde(rename_all = "camelCase")]
pub struct PageInfo {
    pub has_next_page: bool,
}

#[derive(Clone, Debug, Deserialize, PartialEq, Eq, uniffi::Record)]
pub struct ReleaseDate {
    pub year: Option<u16>,
    pub month: Option<u8>,
    pub day: Option<u8>,
}

#[derive(Deserialize, uniffi::Record)]
#[serde(rename_all = "camelCase")]
pub struct Airing {
    pub airing_at: i64,
    pub episode: u32,
}

#[derive(Clone, Debug, Default, Deserialize, PartialEq, Eq, uniffi::Record)]
pub struct TrailerInfo {
    pub id: String,
    pub site: String,
    pub thumbnail: Option<String>,
}

#[derive(Deserialize, uniffi::Record)]
pub struct RelatedAnime {
    pub id: u32,
    pub title: Titles,
    pub format: Option<String>,
    pub relation_type: Option<String>,
    pub start_date: ReleaseDate,
    #[serde(default)]
    pub cover_image: Option<CoverImage>,
    #[serde(default)]
    pub banner_image: Option<String>,
}

#[derive(Deserialize, uniffi::Record)]
pub struct Details {
    pub id: u32,
    pub title: Titles,
    pub synonyms: Vec<String>,
    pub description: Option<String>,
    pub format: Option<String>,
    pub status: Option<String>,
    pub duration: Option<u32>,
    pub season: Option<Season>,
    pub season_year: Option<u16>,
    pub genres: Vec<String>,
    pub studios: Vec<String>,
    pub episodes: Option<u32>,
    pub average_score: Option<u8>,
    pub start_date: ReleaseDate,
    #[serde(default)]
    pub cover_image: Option<CoverImage>,
    #[serde(default)]
    pub banner_image: Option<String>,
    pub trailer: Option<TrailerInfo>,
    pub next_airing_episode: Option<Airing>,
    pub related: Vec<RelatedAnime>,
    pub has_prequel: bool,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct DetailsResponse {
    id: u32,
    title: Titles,
    #[serde(default)]
    synonyms: Vec<String>,
    description: Option<String>,
    format: Option<String>,
    #[serde(default)]
    status: Option<String>,
    #[serde(default)]
    duration: Option<u32>,
    #[serde(default)]
    season: Option<Season>,
    #[serde(default)]
    season_year: Option<u16>,
    #[serde(default)]
    genres: Vec<String>,
    #[serde(default)]
    studios: Option<StudiosConnection>,
    episodes: Option<u32>,
    average_score: Option<u8>,
    start_date: ReleaseDate,
    #[serde(default)]
    cover_image: Option<CoverImage>,
    #[serde(default)]
    banner_image: Option<String>,
    #[serde(default)]
    trailer: Option<TrailerResponse>,
    next_airing_episode: Option<Airing>,
    relations: Relations,
}

#[derive(Deserialize)]
struct StudiosConnection {
    #[serde(default)]
    nodes: Vec<StudioNode>,
}

#[derive(Deserialize)]
struct StudioNode {
    name: String,
}

#[derive(Deserialize)]
struct TrailerResponse {
    id: Option<String>,
    site: Option<String>,
    thumbnail: Option<String>,
}

#[derive(Deserialize)]
struct Relations {
    edges: Vec<Relation>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Relation {
    relation_type: String,
    node: RelationNode,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct RelationNode {
    id: u32,
    #[serde(rename = "type")]
    kind: String,
    is_adult: Option<bool>,
    format: Option<String>,
    title: Titles,
    start_date: ReleaseDate,
    #[serde(default)]
    cover_image: Option<CoverImage>,
    #[serde(default)]
    banner_image: Option<String>,
}

impl From<DetailsResponse> for Details {
    fn from(value: DetailsResponse) -> Self {
        let mut seen = std::collections::HashSet::new();
        let mut has_prequel = false;
        let mut related = Vec::new();
        for relation in value.relations.edges {
            let node = relation.node;
            if node.kind != "ANIME" || node.id == value.id {
                continue;
            }
            has_prequel |= relation.relation_type == "PREQUEL";
            if !matches!(
                relation.relation_type.as_str(),
                "PREQUEL"
                    | "SEQUEL"
                    | "SIDE_STORY"
                    | "SPIN_OFF"
                    | "ALTERNATIVE"
                    | "SUMMARY"
                    | "PARENT"
            ) || node.is_adult != Some(false)
                || !seen.insert(node.id)
            {
                continue;
            }
            related.push(RelatedAnime {
                id: node.id,
                title: node.title,
                format: node.format,
                relation_type: Some(relation.relation_type),
                start_date: node.start_date,
                cover_image: node.cover_image,
                banner_image: node.banner_image,
            });
        }
        related.sort_by_key(|entry| {
            (
                entry.start_date.year.unwrap_or(u16::MAX),
                entry.start_date.month.unwrap_or(u8::MAX),
                entry.start_date.day.unwrap_or(u8::MAX),
                entry.id,
            )
        });
        let studios = value
            .studios
            .map(|conn| {
                conn.nodes
                    .into_iter()
                    .map(|n| n.name.trim().to_string())
                    .filter(|n| !n.is_empty())
                    .collect()
            })
            .unwrap_or_default();
        let trailer = value.trailer.and_then(|t| {
            let id = t.id?.trim().to_string();
            let site = t.site?.trim().to_string();
            if id.is_empty() || site.is_empty() {
                None
            } else {
                Some(TrailerInfo {
                    id,
                    site,
                    thumbnail: t.thumbnail,
                })
            }
        });
        Self {
            id: value.id,
            title: value.title,
            synonyms: value.synonyms,
            description: value.description,
            format: value.format,
            status: value.status,
            duration: value.duration,
            season: value.season,
            season_year: value.season_year,
            genres: value.genres,
            studios,
            episodes: value.episodes,
            average_score: value.average_score,
            start_date: value.start_date,
            cover_image: value.cover_image,
            banner_image: value.banner_image,
            trailer,
            next_airing_episode: value.next_airing_episode,
            related,
            has_prequel,
        }
    }
}

async fn graphql<T: serde::de::DeserializeOwned + Send + 'static>(
    body: Value,
    persisted: bool,
) -> Result<T, CatalogError> {
    graphql_at(ENDPOINT, body, persisted, None).await
}

async fn graphql_at<T: serde::de::DeserializeOwned + Send + 'static>(
    endpoint: &str,
    body: Value,
    persisted: bool,
    custom_client_and_budget: Option<(&reqwest::Client, &network::Budget)>,
) -> Result<T, CatalogError> {
    let key = format!("anilist:{body}");
    let _request = cache::request(&key).await;
    if persisted {
        if let Some(hit) = read_memory_cache(&PERSISTED_MEMORY_CACHE, &key, PERSISTED_TTL) {
            return hit;
        }
        if let Some((data, remaining)) = cache::get::<Value>(&key).await {
            let parsed = T::deserialize(&data).map_err(|_| CatalogError::InvalidResponse)?;
            let age = PERSISTED_TTL.saturating_sub(remaining);
            if let Some(inserted) = Instant::now().checked_sub(age) {
                let mut entries = PERSISTED_MEMORY_CACHE
                    .lock()
                    .unwrap_or_else(|e| e.into_inner());
                entries.retain(|(entry, _, _)| entry != &key);
                if entries.len() >= PERSISTED_MEMORY_LIMIT {
                    entries.pop_front();
                }
                entries.push_back((key.clone(), inserted, data));
            }
            return Ok(parsed);
        }
    } else if let Some(hit) = read_memory_cache(&SEARCH_CACHE, &key, SEARCH_CACHE_TTL) {
        return hit;
    }

    let response_result: Result<Response<Value>, CatalogError> = match custom_client_and_budget {
        Some((client, budget)) => {
            let request = client.post(endpoint).json(&body);
            network::json_with_budget(budget, request).await
        }
        None => {
            let request = network::client()?.post(endpoint).json(&body);
            network::json(Origin::AniList, request).await
        }
    };
    let response = match response_result {
        Ok(response) => response,
        Err(error) => {
            if persisted
                && matches!(
                    error,
                    CatalogError::Offline | CatalogError::RateLimited | CatalogError::Unavailable
                )
                && let Some((data, _)) =
                    cache::get_with_grace(&key, Duration::from_secs(7 * 24 * 3600)).await
            {
                return Ok(data);
            }
            return Err(error);
        }
    };
    if !response.errors.is_empty() {
        return Err(CatalogError::InvalidResponse);
    }
    let data = response.data.ok_or(CatalogError::Unavailable)?;
    let parsed = T::deserialize(&data).map_err(|_| CatalogError::InvalidResponse)?;
    if persisted {
        write_memory_cache(
            &PERSISTED_MEMORY_CACHE,
            key.clone(),
            data.clone(),
            PERSISTED_MEMORY_LIMIT,
            PERSISTED_TTL,
        );
        cache::put(&key, data, PERSISTED_TTL).await;
    } else {
        write_memory_cache(
            &SEARCH_CACHE,
            key,
            data,
            SEARCH_CACHE_LIMIT,
            SEARCH_CACHE_TTL,
        );
    }
    Ok(parsed)
}

#[uniffi::export(async_runtime = "tokio")]
pub async fn load_discovery(season: Season, year: u16) -> Result<Discovery, CatalogError> {
    graphql(discovery_request(season, year), true).await
}

const DISCOVERY_EXTRA_QUERY: &str = r#"
query DiscoveryExtra {
  recentlyReleased: Page(page: 1, perPage: 20) {
    media(type: ANIME, isAdult: false, status: RELEASING, sort: [UPDATED_AT_DESC]) {
      ...AnimeSummary
    }
  }
  popular: Page(page: 1, perPage: 20) {
    media(type: ANIME, isAdult: false, sort: [POPULARITY_DESC]) {
      ...AnimeSummary
    }
  }
  upcoming: Page(page: 1, perPage: 20) {
    media(type: ANIME, isAdult: false, status: NOT_YET_RELEASED, sort: [POPULARITY_DESC]) {
      ...AnimeSummary
    }
  }
  topRated: Page(page: 1, perPage: 20) {
    media(type: ANIME, isAdult: false, sort: [SCORE_DESC]) {
      ...AnimeSummary
    }
  }
  movies: Page(page: 1, perPage: 20) {
    media(type: ANIME, isAdult: false, format: MOVIE, sort: [POPULARITY_DESC]) {
      ...AnimeSummary
    }
  }
}
fragment AnimeSummary on Media {
  id
  title { english romaji native }
  seasonYear
  format
  status
  duration
  genres
  startDate { year month day }
  averageScore
  episodes
  coverImage { medium large extraLarge }
  bannerImage
}
"#;

#[derive(Debug, Deserialize, PartialEq, Eq, uniffi::Record)]
#[serde(rename_all = "camelCase")]
pub struct DiscoveryExtra {
    pub recently_released: Shelf,
    pub popular: Shelf,
    pub upcoming: Shelf,
    pub top_rated: Shelf,
    pub movies: Shelf,
}

#[uniffi::export(async_runtime = "tokio")]
pub async fn load_discovery_extra() -> Result<DiscoveryExtra, CatalogError> {
    graphql(json!({ "query": DISCOVERY_EXTRA_QUERY }), true).await
}

const FILTERED_SEARCH_QUERY: &str = r#"
query FilteredSearch(
  $search: String,
  $genre: String,
  $format: MediaFormat,
  $status: MediaStatus,
  $season: MediaSeason,
  $seasonYear: Int,
  $sort: [MediaSort],
  $page: Int!
) {
  Page(page: $page, perPage: 20) {
    pageInfo { hasNextPage }
    media(
      type: ANIME,
      isAdult: false,
      search: $search,
      genre: $genre,
      format: $format,
      status: $status,
      season: $season,
      seasonYear: $seasonYear,
      sort: $sort
    ) {
      id title { english romaji native } seasonYear averageScore episodes
      format status duration genres startDate { year month day }
      coverImage { medium large extraLarge }
      bannerImage
    }
  }
}
"#;

#[derive(Clone, Debug, Default, uniffi::Record)]
pub struct SearchFilter {
    pub query: String,
    pub genre: Option<String>,
    pub format: Option<String>,
    pub status: Option<String>,
    pub season: Option<String>,
    pub season_year: Option<u16>,
    pub sort: Option<String>,
}

fn normalized_opt(value: Option<&str>) -> Option<String> {
    value
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string)
}

fn allowed_format(raw: &str) -> Option<&'static str> {
    match raw.to_ascii_uppercase().as_str() {
        "TV" => Some("TV"),
        "MOVIE" => Some("MOVIE"),
        "OVA" => Some("OVA"),
        "ONA" => Some("ONA"),
        "SPECIAL" => Some("SPECIAL"),
        _ => None,
    }
}

fn allowed_status(raw: &str) -> Option<&'static str> {
    match raw.to_ascii_uppercase().as_str() {
        "RELEASING" => Some("RELEASING"),
        "FINISHED" => Some("FINISHED"),
        "NOT_YET_RELEASED" => Some("NOT_YET_RELEASED"),
        "CANCELLED" => Some("CANCELLED"),
        "HIATUS" => Some("HIATUS"),
        _ => None,
    }
}

fn allowed_season(raw: &str) -> Option<&'static str> {
    match raw.to_ascii_uppercase().as_str() {
        "WINTER" => Some("WINTER"),
        "SPRING" => Some("SPRING"),
        "SUMMER" => Some("SUMMER"),
        "FALL" => Some("FALL"),
        _ => None,
    }
}

fn allowed_sort(raw: &str, has_query: bool) -> &'static str {
    match raw.to_ascii_uppercase().as_str() {
        "SEARCH_MATCH" if has_query => "SEARCH_MATCH",
        "POPULARITY_DESC" => "POPULARITY_DESC",
        "SCORE_DESC" => "SCORE_DESC",
        "TRENDING_DESC" => "TRENDING_DESC",
        "START_DATE_DESC" => "START_DATE_DESC",
        _ => if has_query { "SEARCH_MATCH" } else { "POPULARITY_DESC" },
    }
}

#[uniffi::export(async_runtime = "tokio")]
pub async fn search_anime_filtered(
    filter: SearchFilter,
    page: u32,
) -> Result<SearchResults, CatalogError> {
    #[derive(Deserialize)]
    struct SearchData {
        #[serde(rename = "Page")]
        page: SearchResults,
    }
    let trimmed_query = filter.query.trim();
    let has_query = !trimmed_query.is_empty();
    let mut vars = serde_json::Map::new();
    vars.insert("page".to_string(), json!(page.max(1)));
    if has_query {
        vars.insert("search".to_string(), json!(trimmed_query));
    }
    if let Some(genre) = normalized_opt(filter.genre.as_deref()) {
        vars.insert("genre".to_string(), json!(genre));
    }
    if let Some(format) = filter.format.as_deref().and_then(allowed_format) {
        vars.insert("format".to_string(), json!(format));
    }
    if let Some(status) = filter.status.as_deref().and_then(allowed_status) {
        vars.insert("status".to_string(), json!(status));
    }
    if let Some(season) = filter.season.as_deref().and_then(allowed_season) {
        vars.insert("season".to_string(), json!(season));
    }
    if let Some(year) = filter.season_year.filter(|y| (1940..=2035).contains(y)) {
        vars.insert("seasonYear".to_string(), json!(year));
    }
    let sort = allowed_sort(filter.sort.as_deref().unwrap_or(""), has_query);
    vars.insert("sort".to_string(), json!([sort]));

    let persisted = !has_query && page <= 1;
    let data: SearchData = graphql(
        json!({
            "query": FILTERED_SEARCH_QUERY,
            "variables": Value::Object(vars),
        }),
        persisted,
    )
    .await?;
    Ok(data.page)
}

#[uniffi::export(async_runtime = "tokio")]
pub async fn search_anime(query: String, page: u32) -> Result<SearchResults, CatalogError> {
    #[derive(Deserialize)]
    struct SearchData {
        #[serde(rename = "Page")]
        page: SearchResults,
    }
    let data: SearchData = graphql(
        json!({
            "query": SEARCH_QUERY,
            "variables": { "search": query.trim(), "page": page.max(1) },
        }),
        false,
    )
    .await?;
    Ok(data.page)
}

#[uniffi::export(async_runtime = "tokio")]
pub async fn load_anime(id: u32) -> Result<Details, CatalogError> {
    #[derive(Deserialize)]
    struct DetailsData {
        #[serde(rename = "Media")]
        media: Option<DetailsResponse>,
    }
    let data: DetailsData = graphql(
        json!({
            "query": DETAILS_QUERY,
            "variables": { "id": id },
        }),
        true,
    )
    .await?;
    data.media
        .map(Details::from)
        .ok_or(CatalogError::Unavailable)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn builds_a_single_request_for_both_shelves() {
        let request = discovery_request(Season::Fall, 2026);
        assert_eq!(
            request["variables"],
            json!({"season": "FALL", "year": 2026})
        );
        let query = request["query"].as_str().unwrap();
        assert!(query.contains("trending: Page"));
        assert!(query.contains("seasonal: Page"));
    }

    #[test]
    fn preserves_unknown_catalog_fields() {
        let data = parse_discovery(
            br#"{
              "data": {
                "trending": {"media": [{"id": 42, "title": {"romaji": "Fixture"},
                  "averageScore": null, "seasonYear": 2026, "episodes": null}]},
                "seasonal": {"media": []}
              }
            }"#,
        )
        .unwrap();

        let anime = &data.trending.media[0];
        assert_eq!(anime.id, 42);
        assert_eq!(anime.title.romaji.as_deref(), Some("Fixture"));
        assert_eq!(anime.title.english, None);
        assert_eq!(anime.season_year, Some(2026));
        assert_eq!(anime.average_score, None);
        assert_eq!(anime.episodes, None);
        assert!(data.seasonal.media.is_empty());
    }

    #[test]
    fn distinguishes_graphql_errors_from_empty_shelves() {
        let body = br#"{"data":null,"errors":[{"message":"Too Many Requests"}]}"#;
        assert!(matches!(
            parse_discovery(body),
            Err(DiscoveryError::GraphQl)
        ));
    }

    #[test]
    fn deserializes_optional_artwork_fields_across_payloads() {
        for query in [DISCOVERY_QUERY, SEARCH_QUERY, DETAILS_QUERY] {
            assert!(query.contains("coverImage { medium large extraLarge }"));
            assert!(query.contains("bannerImage"));
        }

        let summary: AnimeSummary = serde_json::from_str(
            r#"{
              "id": 7,
              "title": {"romaji": "Test"},
              "coverImage": {
                "medium": "https://img/m.jpg",
                "large": "https://img/l.jpg",
                "extraLarge": "https://img/xl.jpg"
              },
              "bannerImage": "https://img/b.jpg"
            }"#,
        )
        .unwrap();
        assert_eq!(
            summary.cover_image,
            Some(CoverImage {
                medium: Some("https://img/m.jpg".into()),
                large: Some("https://img/l.jpg".into()),
                extra_large: Some("https://img/xl.jpg".into()),
            })
        );
        assert_eq!(summary.banner_image.as_deref(), Some("https://img/b.jpg"));

        let details: Details = serde_json::from_str::<DetailsResponse>(
            r#"{
              "id": 7,
              "title": {"romaji": "Test"},
              "startDate": {"year": 2026, "month": 1, "day": 2},
              "coverImage": {"large": "https://img/d.jpg"},
              "bannerImage": "https://img/db.jpg",
              "relations": {
                "edges": [{
                  "relationType": "SEQUEL",
                  "node": {
                    "id": 8,
                    "type": "ANIME",
                    "isAdult": false,
                    "title": {"romaji": "Test 2"},
                    "startDate": {"year": 2027, "month": 1, "day": 2},
                    "coverImage": {"extraLarge": "https://img/r.jpg"},
                    "bannerImage": "https://img/rb.jpg"
                  }
                }]
              }
            }"#,
        )
        .unwrap()
        .into();
        assert_eq!(
            details
                .cover_image
                .as_ref()
                .and_then(|c| c.large.as_deref()),
            Some("https://img/d.jpg")
        );
        assert_eq!(details.banner_image.as_deref(), Some("https://img/db.jpg"));
        assert_eq!(
            details.related[0]
                .cover_image
                .as_ref()
                .and_then(|c| c.extra_large.as_deref()),
            Some("https://img/r.jpg")
        );
        assert_eq!(
            details.related[0].banner_image.as_deref(),
            Some("https://img/rb.jpg")
        );

        let legacy: Details = serde_json::from_str::<DetailsResponse>(
            r#"{
              "id": 9,
              "title": {"romaji": "Legacy"},
              "startDate": {"year": 2020, "month": null, "day": null},
              "relations": {
                "edges": [{
                  "relationType": "PREQUEL",
                  "node": {
                    "id": 10,
                    "type": "ANIME",
                    "isAdult": false,
                    "title": {"romaji": "Legacy 0"},
                    "startDate": {"year": 2019, "month": null, "day": null}
                  }
                }]
              }
            }"#,
        )
        .unwrap()
        .into();
        assert_eq!(legacy.cover_image, None);
        assert_eq!(legacy.banner_image, None);
        assert_eq!(legacy.related[0].cover_image, None);
        assert_eq!(legacy.related[0].banner_image, None);
    }

    #[test]
    fn discovery_returns_anilist_artwork_immediately_and_warm_cache_beats_cold_mock_http() {
        use std::io::{Read, Write};
        use std::net::TcpListener;
        use std::sync::{
            Arc,
            atomic::{AtomicUsize, Ordering},
        };

        let _guard = cache::TEST_CACHE_LOCK
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        clear_search_cache();
        let payload = serde_json::json!({
            "data": {
                "trending": {
                    "media": [{
                        "id": 999001,
                        "title": {"english": "Still Test", "romaji": "Still Test", "native": "テスト"},
                        "seasonYear": 2026,
                        "format": "TV",
                        "genres": ["Drama"],
                        "startDate": {"year": 2026, "month": 4, "day": 1},
                        "averageScore": 85,
                        "episodes": 12,
                        "coverImage": {
                            "medium": "https://s4.anilist.co/file/anilistcdn/media/anime/cover/small/m.jpg",
                            "large": "https://s4.anilist.co/file/anilistcdn/media/anime/cover/medium/l.jpg",
                            "extraLarge": "https://s4.anilist.co/file/anilistcdn/media/anime/cover/large/xl.jpg"
                        },
                        "bannerImage": "https://s4.anilist.co/file/anilistcdn/media/anime/banner/b.jpg"
                    }]
                },
                "seasonal": {"media": []}
            }
        })
        .to_string();

        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        let hits = Arc::new(AtomicUsize::new(0));
        let hits_server = Arc::clone(&hits);
        let body_server = payload.clone();

        let server = std::thread::spawn(move || {
            let (mut stream, _) = listener.accept().unwrap();
            let mut buf = [0u8; 2048];
            let _ = stream.read(&mut buf);
            hits_server.fetch_add(1, Ordering::SeqCst);
            std::thread::sleep(Duration::from_millis(25));
            let reply = format!(
                "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body_server}",
                body_server.len()
            );
            stream.write_all(reply.as_bytes()).unwrap();
        });

        let rt = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap();
        let client = reqwest::Client::builder()
            .timeout(Duration::from_secs(2))
            .build()
            .unwrap();
        let budget = network::Budget::new(10);
        let endpoint = format!("http://{addr}/graphql");
        let req_body = discovery_request(Season::Spring, 2026);

        let cold_start = Instant::now();
        let cold: Discovery = rt
            .block_on(graphql_at(
                &endpoint,
                req_body.clone(),
                true,
                Some((&client, &budget)),
            ))
            .unwrap();
        let cold_elapsed = cold_start.elapsed();

        assert_eq!(cold.trending.media.len(), 1);
        assert_eq!(
            cold.trending.media[0]
                .cover_image
                .as_ref()
                .and_then(|c| c.extra_large.as_deref()),
            Some("https://s4.anilist.co/file/anilistcdn/media/anime/cover/large/xl.jpg")
        );
        assert_eq!(
            cold.trending.media[0].banner_image.as_deref(),
            Some("https://s4.anilist.co/file/anilistcdn/media/anime/banner/b.jpg")
        );

        let warm_start = Instant::now();
        let warm: Discovery = rt
            .block_on(graphql_at(
                &endpoint,
                req_body,
                true,
                Some((&client, &budget)),
            ))
            .unwrap();
        let warm_elapsed = warm_start.elapsed();

        assert_eq!(warm, cold);
        assert_eq!(hits.load(Ordering::SeqCst), 1);
        assert!(
            warm_elapsed < cold_elapsed,
            "warm cache ({warm_elapsed:?}) should be faster than cold HTTP ({cold_elapsed:?})"
        );
        eprintln!(
            "anilist mock discovery latency: cold={cold_elapsed:?}, warm={warm_elapsed:?}, hits={}",
            hits.load(Ordering::SeqCst)
        );
        server.join().unwrap();
        clear_search_cache();
    }
}
