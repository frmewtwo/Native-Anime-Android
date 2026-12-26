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
static SEARCH_CACHE: Mutex<VecDeque<(String, Instant, Value)>> = Mutex::new(VecDeque::new());

pub(crate) fn clear_search_cache() {
    SEARCH_CACHE.lock().unwrap().clear();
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
  genres
  startDate { year month day }
  averageScore
  episodes
  coverImage { medium large extraLarge }
  bannerImage
}
"#;

#[derive(Clone, Copy, Serialize, uniffi::Enum)]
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
      format genres startDate { year month day }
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
    format genres episodes averageScore
    startDate { year month day }
    coverImage { medium large extraLarge }
    bannerImage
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

#[derive(Deserialize, uniffi::Record)]
pub struct RelatedAnime {
    pub id: u32,
    pub title: Titles,
    pub format: Option<String>,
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
    pub genres: Vec<String>,
    pub episodes: Option<u32>,
    pub average_score: Option<u8>,
    pub start_date: ReleaseDate,
    #[serde(default)]
    pub cover_image: Option<CoverImage>,
    #[serde(default)]
    pub banner_image: Option<String>,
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
    genres: Vec<String>,
    episodes: Option<u32>,
    average_score: Option<u8>,
    start_date: ReleaseDate,
    #[serde(default)]
    cover_image: Option<CoverImage>,
    #[serde(default)]
    banner_image: Option<String>,
    next_airing_episode: Option<Airing>,
    relations: Relations,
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
            if !matches!(relation.relation_type.as_str(), "PREQUEL" | "SEQUEL")
                || node.is_adult != Some(false)
                || !seen.insert(node.id)
            {
                continue;
            }
            related.push(RelatedAnime {
                id: node.id,
                title: node.title,
                format: node.format,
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
        Self {
            id: value.id,
            title: value.title,
            synonyms: value.synonyms,
            description: value.description,
            format: value.format,
            genres: value.genres,
            episodes: value.episodes,
            average_score: value.average_score,
            start_date: value.start_date,
            cover_image: value.cover_image,
            banner_image: value.banner_image,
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
    let key = format!("anilist:{body}");
    let _request = cache::request(&key).await;
    if persisted {
        if let Some((data, _)) = cache::get::<T>(&key).await {
            return Ok(data);
        }
    } else {
        let mut search = SEARCH_CACHE.lock().unwrap();
        let now = Instant::now();
        search.retain(|(_, inserted, _)| now.duration_since(*inserted) < SEARCH_CACHE_TTL);
        if let Some((_, _, data)) = search.iter().find(|(entry, _, _)| entry == &key) {
            return T::deserialize(data).map_err(|_| CatalogError::InvalidResponse);
        }
    }
    let request = network::client()?.post(ENDPOINT).json(&body);
    let response: Response<Value> = match network::json(Origin::AniList, request).await {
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
        cache::put(&key, data, Duration::from_secs(15 * 60)).await;
    } else {
        let mut search = SEARCH_CACHE.lock().unwrap();
        if search.len() >= SEARCH_CACHE_LIMIT {
            search.pop_front();
        }
        search.push_back((key, Instant::now(), data));
    }
    Ok(parsed)
}

#[uniffi::export(async_runtime = "tokio")]
pub async fn load_discovery(season: Season, year: u16) -> Result<Discovery, CatalogError> {
    graphql(discovery_request(season, year), true).await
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
}
