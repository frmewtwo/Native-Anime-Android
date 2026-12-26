use serde::{Deserialize, Serialize};
use serde_json::{Value, json};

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
  averageScore
  episodes
}
"#;

#[derive(Clone, Copy, Serialize)]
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

#[derive(Debug, Deserialize, PartialEq, Eq)]
pub struct Discovery {
    pub trending: Shelf,
    pub seasonal: Shelf,
}

#[derive(Debug, Deserialize, PartialEq, Eq)]
pub struct Shelf {
    pub media: Vec<AnimeSummary>,
}

#[derive(Debug, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct AnimeSummary {
    pub id: u32,
    pub title: Titles,
    pub season_year: Option<u16>,
    pub average_score: Option<u8>,
    pub episodes: Option<u32>,
}

#[derive(Debug, Deserialize, PartialEq, Eq)]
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
struct Response {
    data: Option<Discovery>,
    #[serde(default)]
    errors: Vec<serde_json::Value>,
}

pub fn parse_discovery(body: &[u8]) -> Result<Discovery, DiscoveryError> {
    let response: Response =
        serde_json::from_slice(body).map_err(DiscoveryError::InvalidResponse)?;
    if !response.errors.is_empty() {
        return Err(DiscoveryError::GraphQl);
    }
    response.data.ok_or(DiscoveryError::MissingData)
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
}
