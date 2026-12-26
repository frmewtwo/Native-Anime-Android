use reqwest::{Client, RequestBuilder, StatusCode};
use serde::de::DeserializeOwned;
use std::{
    collections::VecDeque,
    sync::{Mutex, OnceLock},
    time::{Duration, Instant},
};
use tokio::sync::Semaphore;

const BODY_LIMIT: usize = 2 * 1024 * 1024;
const ATTEMPT_BUDGET: Duration = Duration::from_secs(10);
static CLIENT: OnceLock<Result<Client, reqwest::Error>> = OnceLock::new();
static ANILIST: Budget = Budget::new(24);
static TMDB: Budget = Budget::new(30);

#[derive(Debug, uniffi::Error)]
pub enum CatalogError {
    Offline,
    RateLimited,
    Unauthorized,
    Unavailable,
    InvalidResponse,
}

impl std::fmt::Display for CatalogError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str(match self {
            Self::Offline => "Connection failed",
            Self::RateLimited => "Request limit reached",
            Self::Unauthorized => "Artwork access was rejected",
            Self::Unavailable => "Catalog data is unavailable",
            Self::InvalidResponse => "Invalid service response",
        })
    }
}

impl std::error::Error for CatalogError {}

pub(crate) enum Origin {
    AniList,
    Tmdb,
}

struct Budget {
    limit: usize,
    state: Mutex<(VecDeque<Instant>, Option<Instant>)>,
    slots: Semaphore,
}

impl Budget {
    const fn new(limit: usize) -> Self {
        Self {
            limit,
            state: Mutex::new((VecDeque::new(), None)),
            slots: Semaphore::const_new(2),
        }
    }

    fn admit(&self) -> Result<(), CatalogError> {
        let mut state = self.state.lock().unwrap();
        let now = Instant::now();
        if state.1.is_some_and(|until| until > now) {
            return Err(CatalogError::RateLimited);
        }
        while state
            .0
            .front()
            .is_some_and(|old| now.duration_since(*old) >= Duration::from_secs(60))
        {
            state.0.pop_front();
        }
        if state.0.len() >= self.limit {
            return Err(CatalogError::RateLimited);
        }
        state.0.push_back(now);
        Ok(())
    }

    fn cool_down(&self, seconds: u64) {
        let until = Instant::now() + Duration::from_secs(seconds.clamp(1, 600));
        let mut state = self.state.lock().unwrap();
        state.1 = Some(state.1.map_or(until, |previous| previous.max(until)));
    }
}

pub(crate) fn client() -> Result<&'static Client, CatalogError> {
    CLIENT
        .get_or_init(|| {
            Client::builder()
                .user_agent("NativeAnimeAndroid/0.0.1")
                .https_only(true)
                .redirect(reqwest::redirect::Policy::none())
                .connect_timeout(Duration::from_secs(3))
                .timeout(ATTEMPT_BUDGET)
                .build()
        })
        .as_ref()
        .map_err(|_| CatalogError::Offline)
}

pub(crate) async fn json<T: DeserializeOwned>(
    origin: Origin,
    request: RequestBuilder,
) -> Result<T, CatalogError> {
    let budget = match origin {
        Origin::AniList => &ANILIST,
        Origin::Tmdb => &TMDB,
    };
    // Callers submit read-only GETs and AniList query POSTs. A retry is safe for these operations.
    let retry = request.try_clone();
    tokio::time::timeout(ATTEMPT_BUDGET, async {
        match fetch(budget, request).await {
            Err(FetchError::Transient(error)) => {
                let Some(retry) = retry else {
                    return Err(error);
                };
                tokio::time::sleep(Duration::from_millis(220)).await;
                fetch(budget, retry).await.map_err(FetchError::into_catalog)
            }
            result => result.map_err(FetchError::into_catalog),
        }
    })
    .await
    .map_err(|_| CatalogError::Offline)?
}

enum FetchError {
    Permanent(CatalogError),
    Transient(CatalogError),
}

impl FetchError {
    fn into_catalog(self) -> CatalogError {
        match self {
            Self::Permanent(error) | Self::Transient(error) => error,
        }
    }
}

impl From<CatalogError> for FetchError {
    fn from(error: CatalogError) -> Self {
        Self::Permanent(error)
    }
}

async fn fetch<T: DeserializeOwned>(
    budget: &Budget,
    request: RequestBuilder,
) -> Result<T, FetchError> {
    let _permit = budget
        .slots
        .acquire()
        .await
        .map_err(|_| CatalogError::Unavailable)?;
    budget.admit()?;
    let mut response = request.send().await.map_err(|error| {
        if error.is_connect() || error.is_timeout() {
            FetchError::Transient(CatalogError::Offline)
        } else {
            FetchError::Permanent(CatalogError::Offline)
        }
    })?;
    match response.status() {
        StatusCode::TOO_MANY_REQUESTS => {
            let seconds = response
                .headers()
                .get("retry-after")
                .and_then(|value| value.to_str().ok()?.parse().ok())
                .unwrap_or(60);
            budget.cool_down(seconds);
            return Err(CatalogError::RateLimited.into());
        }
        StatusCode::UNAUTHORIZED | StatusCode::FORBIDDEN => {
            return Err(CatalogError::Unauthorized.into());
        }
        StatusCode::BAD_GATEWAY | StatusCode::SERVICE_UNAVAILABLE | StatusCode::GATEWAY_TIMEOUT => {
            return Err(FetchError::Transient(CatalogError::Unavailable));
        }
        status if !status.is_success() => return Err(CatalogError::Unavailable.into()),
        _ => {}
    }

    if response
        .content_length()
        .is_some_and(|length| length > BODY_LIMIT as u64)
    {
        return Err(CatalogError::InvalidResponse.into());
    }
    let mut body = Vec::new();
    while let Some(chunk) = response.chunk().await.map_err(|_| CatalogError::Offline)? {
        if chunk.len() > BODY_LIMIT - body.len() {
            return Err(CatalogError::InvalidResponse.into());
        }
        body.extend_from_slice(&chunk);
    }
    serde_json::from_slice(&body).map_err(|_| CatalogError::InvalidResponse.into())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn later_response_cannot_shorten_server_cooldown() {
        let budget = Budget::new(2);
        budget.cool_down(120);
        let original = budget.state.lock().unwrap().1;
        budget.cool_down(1);
        assert_eq!(budget.state.lock().unwrap().1, original);
        assert!(matches!(budget.admit(), Err(CatalogError::RateLimited)));
    }

    #[test]
    fn admission_stops_at_request_budget() {
        let budget = Budget::new(2);
        assert!(budget.admit().is_ok());
        assert!(budget.admit().is_ok());
        assert!(matches!(budget.admit(), Err(CatalogError::RateLimited)));
    }
}
