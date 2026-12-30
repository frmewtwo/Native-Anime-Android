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
static GLOBAL_SLOTS: Semaphore = Semaphore::const_new(4);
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

pub(crate) struct Budget {
    limit: usize,
    state: Mutex<(VecDeque<Instant>, Option<Instant>)>,
    slots: Semaphore,
}

impl Budget {
    pub(crate) const fn new(limit: usize) -> Self {
        Self {
            limit,
            state: Mutex::new((VecDeque::new(), None)),
            slots: Semaphore::const_new(2),
        }
    }

    fn check_admit(&self) -> Result<(), CatalogError> {
        let mut state = self.state.lock().unwrap_or_else(|e| e.into_inner());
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
        Ok(())
    }

    fn admit(&self) -> Result<(), CatalogError> {
        let mut state = self.state.lock().unwrap_or_else(|e| e.into_inner());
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
        let until = Instant::now() + Duration::from_secs(seconds.clamp(1, 300));
        let mut state = self.state.lock().unwrap_or_else(|e| e.into_inner());
        state.1 = Some(state.1.map_or(until, |previous| previous.max(until)));
    }
}

struct SafeDnsResolver;

impl reqwest::dns::Resolve for SafeDnsResolver {
    fn resolve(&self, name: reqwest::dns::Name) -> reqwest::dns::Resolving {
        let host = name.as_str().to_owned();
        let trace = crate::extensions::latency::current();
        Box::pin(async move {
            let started = Instant::now();
            let addrs = tokio::task::spawn_blocking(move || {
                std::net::ToSocketAddrs::to_socket_addrs(&(host.as_str(), 0))
                    .map(|iter| iter.collect::<Vec<_>>())
            })
            .await
            .map_err(|err| Box::new(err) as Box<dyn std::error::Error + Send + Sync>)?
            .map_err(|err| Box::new(err) as Box<dyn std::error::Error + Send + Sync>)?;
            let elapsed_us = started.elapsed().as_micros().max(1) as u64;
            if trace.is_some() {
                crate::extensions::latency::with_worker(trace, || {
                    crate::extensions::latency::add(
                        crate::extensions::latency::Metric::DnsLookupUs,
                        elapsed_us,
                    );
                });
            }
            let safe: Vec<std::net::SocketAddr> = addrs
                .into_iter()
                .filter(|addr| !crate::extensions::security::is_private_or_special_ip(addr.ip()))
                .collect();
            if safe.is_empty() {
                return Err(Box::new(std::io::Error::new(
                    std::io::ErrorKind::PermissionDenied,
                    "Resolved host address is blocked by SSRF policy",
                )) as Box<dyn std::error::Error + Send + Sync>);
            }
            Ok(Box::new(safe.into_iter()) as reqwest::dns::Addrs)
        })
    }
}

pub(crate) fn client() -> Result<&'static Client, CatalogError> {
    CLIENT
        .get_or_init(|| {
            Client::builder()
                .user_agent("NativeAnimeAndroid/0.0.1")
                .https_only(true)
                .redirect(reqwest::redirect::Policy::none())
                .dns_resolver(std::sync::Arc::new(SafeDnsResolver))
                .pool_max_idle_per_host(4)
                .pool_idle_timeout(Duration::from_secs(90))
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
    json_with_budget(budget, request).await
}

pub(crate) async fn json_with_budget<T: DeserializeOwned>(
    budget: &Budget,
    request: RequestBuilder,
) -> Result<T, CatalogError> {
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
    // Check cooldown and RPM budget before taking global/per-origin network slots.
    budget.check_admit()?;
    let _global_permit = GLOBAL_SLOTS
        .acquire()
        .await
        .map_err(|_| CatalogError::Unavailable)?;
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
        StatusCode::REQUEST_TIMEOUT
        | StatusCode::INTERNAL_SERVER_ERROR
        | StatusCode::BAD_GATEWAY
        | StatusCode::SERVICE_UNAVAILABLE
        | StatusCode::GATEWAY_TIMEOUT => {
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

    fn test_client() -> Client {
        Client::builder()
            .pool_max_idle_per_host(4)
            .connect_timeout(Duration::from_secs(2))
            .timeout(Duration::from_secs(2))
            .build()
            .unwrap()
    }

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

    #[test]
    fn retries_transient_5xx_once_and_respects_429_cooldown() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        let hits = Arc::new(AtomicUsize::new(0));
        let hits_server = Arc::clone(&hits);

        let server = std::thread::spawn(move || {
            for _ in 0..3 {
                let (mut stream, _) = listener.accept().unwrap();
                let mut buf = [0u8; 1024];
                let _ = stream.read(&mut buf);
                let idx = hits_server.fetch_add(1, Ordering::SeqCst);
                let reply = match idx {
                    0 => {
                        "HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                    }
                    1 => {
                        "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 8\r\nConnection: close\r\n\r\n{\"ok\":1}"
                    }
                    _ => {
                        "HTTP/1.1 429 Too Many Requests\r\nRetry-After: 30\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                    }
                };
                stream.write_all(reply.as_bytes()).unwrap();
            }
        });

        let rt = test_runtime();
        let client = test_client();
        let budget = Budget::new(10);
        let url = format!("http://{addr}/test");

        let value: serde_json::Value = rt
            .block_on(json_with_budget(&budget, client.get(&url)))
            .unwrap();
        assert_eq!(value["ok"], 1);
        assert_eq!(hits.load(Ordering::SeqCst), 2);

        let err = rt
            .block_on(json_with_budget::<serde_json::Value>(
                &budget,
                client.get(&url),
            ))
            .unwrap_err();
        assert!(matches!(err, CatalogError::RateLimited));
        assert!(matches!(budget.admit(), Err(CatalogError::RateLimited)));

        server.join().unwrap();
    }

    #[test]
    fn cancelling_slow_request_drops_inflight_work_and_releases_slots() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();

        let server = std::thread::spawn(move || {
            if let Ok((mut stream, _)) = listener.accept() {
                let mut buf = [0u8; 512];
                let _ = stream.read(&mut buf);
                std::thread::sleep(Duration::from_millis(400));
            }
        });

        let rt = test_runtime();
        let client = test_client();
        let budget = Arc::new(Budget::new(5));
        let url = format!("http://{addr}/slow");

        rt.block_on(async {
            let b = Arc::clone(&budget);
            let req = client.get(&url);
            let handle =
                tokio::spawn(async move { json_with_budget::<serde_json::Value>(&b, req).await });
            tokio::time::sleep(Duration::from_millis(40)).await;
            handle.abort();
            let _ = handle.await;
            // All permits (2 per-origin, 4 global) must be available immediately after abort.
            assert_eq!(budget.slots.available_permits(), 2);
        });

        server.join().unwrap();
    }

    #[test]
    fn reuses_keep_alive_connection_across_sequential_requests() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        let accepted = Arc::new(AtomicUsize::new(0));
        let accepted_server = Arc::clone(&accepted);

        let server = std::thread::spawn(move || {
            let (mut stream, _) = listener.accept().unwrap();
            accepted_server.fetch_add(1, Ordering::SeqCst);
            let mut buf = [0u8; 1024];
            for n in 1..=2 {
                let _ = stream.read(&mut buf);
                let body = format!("{{\"n\":{n}}}");
                let reply = format!(
                    "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: keep-alive\r\n\r\n{body}",
                    body.len()
                );
                stream.write_all(reply.as_bytes()).unwrap();
            }
        });

        let rt = test_runtime();
        let client = test_client();
        let budget = Budget::new(10);
        let url = format!("http://{addr}/pool");

        let r1: serde_json::Value = rt
            .block_on(json_with_budget(&budget, client.get(&url)))
            .unwrap();
        let r2: serde_json::Value = rt
            .block_on(json_with_budget(&budget, client.get(&url)))
            .unwrap();
        assert_eq!(r1["n"], 1);
        assert_eq!(r2["n"], 2);
        assert_eq!(accepted.load(Ordering::SeqCst), 1);

        drop(client);
        server.join().unwrap();
    }

    #[test]
    fn rate_limited_request_does_not_occupy_network_slots() {
        let rt = test_runtime();
        let client = test_client();
        let budget = Budget::new(1);
        budget.cool_down(60);

        rt.block_on(async {
            // Saturate per-origin semaphore completely.
            let _held = budget.slots.acquire_many(2).await.unwrap();
            let result = tokio::time::timeout(
                Duration::from_millis(200),
                json_with_budget::<serde_json::Value>(&budget, client.get("http://127.0.0.1:9/unused")),
            )
            .await
            .expect("rate-limited request must not wait on occupied network slots");
            assert!(matches!(result, Err(CatalogError::RateLimited)));
        });
    }
}
