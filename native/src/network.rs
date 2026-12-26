use reqwest::{Client, RequestBuilder, StatusCode};
use serde::de::DeserializeOwned;
use std::{
    collections::VecDeque,
    sync::{Mutex, OnceLock},
    time::{Duration, Instant},
};
use tokio::sync::Semaphore;

const BODY_LIMIT: usize = 2 * 1024 * 1024;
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
        self.state.lock().unwrap().1 =
            Some(Instant::now() + Duration::from_secs(seconds.clamp(1, 600)));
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
                .timeout(Duration::from_secs(10))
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
    let _permit = budget
        .slots
        .acquire()
        .await
        .map_err(|_| CatalogError::Unavailable)?;
    budget.admit()?;
    let mut response = request.send().await.map_err(|_| CatalogError::Offline)?;
    match response.status() {
        StatusCode::TOO_MANY_REQUESTS => {
            let seconds = response
                .headers()
                .get("retry-after")
                .and_then(|value| value.to_str().ok()?.parse().ok())
                .unwrap_or(60);
            budget.cool_down(seconds);
            return Err(CatalogError::RateLimited);
        }
        StatusCode::UNAUTHORIZED | StatusCode::FORBIDDEN => return Err(CatalogError::Unauthorized),
        status if !status.is_success() => return Err(CatalogError::Unavailable),
        _ => {}
    }

    if response
        .content_length()
        .is_some_and(|length| length > BODY_LIMIT as u64)
    {
        return Err(CatalogError::InvalidResponse);
    }
    let mut body = Vec::new();
    while let Some(chunk) = response.chunk().await.map_err(|_| CatalogError::Offline)? {
        if chunk.len() > BODY_LIMIT - body.len() {
            return Err(CatalogError::InvalidResponse);
        }
        body.extend_from_slice(&chunk);
    }
    serde_json::from_slice(&body).map_err(|_| CatalogError::InvalidResponse)
}
