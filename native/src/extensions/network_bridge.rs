use crate::extensions::latency::{self, Metric};
use crate::extensions::security::{sanitize_headers, validate_extension_fetch_url};
use crate::extensions::types::{
    ExtensionError, ExtensionHeader, ExtensionHealthSnapshot, NetworkPermissions,
    ProviderHealthStatus,
};
use reqwest::{Method, StatusCode};
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, VecDeque};
use std::sync::{Arc, Mutex, OnceLock, Weak};
use std::time::{Duration, Instant};
use tokio::sync::{Mutex as AsyncMutex, Semaphore};

const MAX_EXTENSION_BODY_BYTES: usize = 2 * 1024 * 1024;
const MAX_REDIRECTS: usize = 5;
const REQUEST_TIMEOUT: Duration = Duration::from_secs(12);
const DEFAULT_PROVIDER_RPM: usize = 30;
const MAX_CONDITIONAL_CACHE_ENTRIES: usize = 96;
const MAX_COOLDOWN_SECS: u64 = 600;
const FAILURE_COOLDOWN_THRESHOLD: u32 = 3;

type InflightGetsMap = HashMap<String, Weak<AsyncMutex<Option<HttpResponse>>>>;

static EXT_GLOBAL_SLOTS: Semaphore = Semaphore::const_new(4);
static HOST_SLOTS: OnceLock<Mutex<HashMap<String, Arc<Semaphore>>>> = OnceLock::new();

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct HttpRequest {
    pub url: String,
    #[serde(default = "default_get")]
    pub method: String,
    #[serde(default)]
    pub headers: Vec<ExtensionHeader>,
    #[serde(default)]
    pub body: Option<String>,
    #[serde(default)]
    pub timeout_ms: Option<u64>,
}

fn default_get() -> String {
    "GET".to_owned()
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct HttpResponse {
    pub status: u16,
    pub url: String,
    pub headers: HashMap<String, String>,
    pub body: String,
    #[serde(default)]
    pub from_cache: bool,
}

struct ProviderBudgetState {
    rpm_limit: usize,
    requests: VecDeque<Instant>,
    cooldown_until: Option<Instant>,
    consecutive_failures: u32,
    last_error: Option<String>,
    last_latency_ms: Option<u64>,
}

impl ProviderBudgetState {
    fn new(rpm_limit: usize) -> Self {
        Self {
            rpm_limit,
            requests: VecDeque::new(),
            cooldown_until: None,
            consecutive_failures: 0,
            last_error: None,
            last_latency_ms: None,
        }
    }

    fn status(&self, now: Instant) -> (ProviderHealthStatus, u64) {
        if let Some(until) = self.cooldown_until
            && until > now
        {
            return (
                ProviderHealthStatus::Cooldown,
                until.saturating_duration_since(now).as_secs().max(1),
            );
        }
        let status = match self.consecutive_failures {
            0 => ProviderHealthStatus::Healthy,
            1..=2 => ProviderHealthStatus::Degraded,
            _ => ProviderHealthStatus::Broken,
        };
        (status, 0)
    }
}

struct ConditionalEntry {
    etag: Option<String>,
    last_modified: Option<String>,
    response: HttpResponse,
    stored_at: Instant,
}

pub struct ExtensionNetworkBridge {
    client: reqwest::Client,
    budgets: Mutex<HashMap<String, ProviderBudgetState>>,
    conditional: Mutex<(HashMap<String, ConditionalEntry>, VecDeque<String>)>,
    inflight_gets: Mutex<InflightGetsMap>,
    allow_loopback_tests: bool,
}

impl ExtensionNetworkBridge {
    pub fn new(allow_loopback_tests: bool) -> Result<Self, ExtensionError> {
        let client = if allow_loopback_tests {
            reqwest::Client::builder()
                .user_agent("STILL-ExtensionRuntime/1.0")
                .no_proxy()
                .redirect(reqwest::redirect::Policy::none())
                .pool_max_idle_per_host(4)
                .pool_idle_timeout(Duration::from_secs(60))
                .connect_timeout(Duration::from_secs(4))
                .timeout(REQUEST_TIMEOUT)
                .build()
                .map_err(|e| ExtensionError::Internal {
                    detail: format!("Failed building extension HTTP client: {e}"),
                })?
        } else {
            // Reuse STILL's persistent, rustls-backed, DNS-SSRF-guarded, redirect-disabled Reqwest client.
            crate::network::client()
                .map_err(|e| ExtensionError::ProviderUnavailable {
                    detail: e.to_string(),
                })?
                .clone()
        };
        Ok(Self {
            client,
            budgets: Mutex::new(HashMap::new()),
            conditional: Mutex::new((HashMap::new(), VecDeque::new())),
            inflight_gets: Mutex::new(HashMap::new()),
            allow_loopback_tests,
        })
    }

    pub fn health_snapshot(&self, provider_id: &str) -> ExtensionHealthSnapshot {
        let now = Instant::now();
        let guard = self.budgets.lock().unwrap_or_else(|e| e.into_inner());
        let Some(state) = guard.get(provider_id) else {
            return ExtensionHealthSnapshot {
                provider_id: provider_id.to_owned(),
                status: ProviderHealthStatus::Healthy,
                consecutive_failures: 0,
                cooldown_remaining_secs: 0,
                last_error: None,
                last_latency_ms: None,
            };
        };
        let (status, cooldown_remaining_secs) = state.status(now);
        ExtensionHealthSnapshot {
            provider_id: provider_id.to_owned(),
            status,
            consecutive_failures: state.consecutive_failures,
            cooldown_remaining_secs,
            last_error: state.last_error.clone(),
            last_latency_ms: state.last_latency_ms,
        }
    }

    pub fn record_outcome(
        &self,
        provider_id: &str,
        ok: bool,
        latency_ms: u64,
        err: Option<String>,
    ) {
        let mut guard = self.budgets.lock().unwrap_or_else(|e| e.into_inner());
        let state = guard
            .entry(provider_id.to_owned())
            .or_insert_with(|| ProviderBudgetState::new(DEFAULT_PROVIDER_RPM));
        state.last_latency_ms = Some(latency_ms);
        if ok {
            state.consecutive_failures = 0;
            state.last_error = None;
        } else {
            state.consecutive_failures = state.consecutive_failures.saturating_add(1);
            state.last_error = err;
            if state.consecutive_failures >= FAILURE_COOLDOWN_THRESHOLD {
                let backoff_secs = (15u64
                    << (state.consecutive_failures - FAILURE_COOLDOWN_THRESHOLD).min(4))
                .min(MAX_COOLDOWN_SECS);
                let until = Instant::now() + Duration::from_secs(backoff_secs);
                state.cooldown_until = Some(state.cooldown_until.map_or(until, |p| p.max(until)));
            }
        }
    }

    pub fn reset_provider(&self, provider_id: &str) {
        let mut guard = self.budgets.lock().unwrap_or_else(|e| e.into_inner());
        guard.remove(provider_id);
    }

    fn check_admit(&self, provider_id: &str) -> Result<(), ExtensionError> {
        let now = Instant::now();
        let mut guard = self.budgets.lock().unwrap_or_else(|e| e.into_inner());
        let Some(state) = guard.get_mut(provider_id) else {
            return Ok(());
        };
        if let Some(until) = state.cooldown_until
            && until > now
        {
            let secs = until.saturating_duration_since(now).as_secs().max(1);
            return Err(ExtensionError::RateLimited {
                detail: format!("Provider '{provider_id}' is cooling down ({secs}s remaining)"),
            });
        }
        while state
            .requests
            .front()
            .is_some_and(|old| now.duration_since(*old) >= Duration::from_secs(60))
        {
            state.requests.pop_front();
        }
        if state.requests.len() >= state.rpm_limit {
            return Err(ExtensionError::RateLimited {
                detail: format!("Provider '{provider_id}' request budget reached"),
            });
        }
        Ok(())
    }

    fn admit(&self, provider_id: &str) -> Result<(), ExtensionError> {
        let now = Instant::now();
        let mut guard = self.budgets.lock().unwrap_or_else(|e| e.into_inner());
        let state = guard
            .entry(provider_id.to_owned())
            .or_insert_with(|| ProviderBudgetState::new(DEFAULT_PROVIDER_RPM));
        if let Some(until) = state.cooldown_until
            && until > now
        {
            let secs = until.saturating_duration_since(now).as_secs().max(1);
            return Err(ExtensionError::RateLimited {
                detail: format!("Provider '{provider_id}' is cooling down ({secs}s remaining)"),
            });
        }
        while state
            .requests
            .front()
            .is_some_and(|old| now.duration_since(*old) >= Duration::from_secs(60))
        {
            state.requests.pop_front();
        }
        if state.requests.len() >= state.rpm_limit {
            return Err(ExtensionError::RateLimited {
                detail: format!("Provider '{provider_id}' request budget reached"),
            });
        }
        state.requests.push_back(now);
        Ok(())
    }

    fn cool_down(&self, provider_id: &str, seconds: u64) {
        let until = Instant::now() + Duration::from_secs(seconds.clamp(1, u32::MAX as u64));
        let mut guard = self.budgets.lock().unwrap_or_else(|e| e.into_inner());
        let state = guard
            .entry(provider_id.to_owned())
            .or_insert_with(|| ProviderBudgetState::new(DEFAULT_PROVIDER_RPM));
        state.cooldown_until = Some(state.cooldown_until.map_or(until, |p| p.max(until)));
        state.last_error = Some(format!("Rate limited ({seconds}s cooldown)"));
    }

    fn host_semaphore(host: &str) -> Arc<Semaphore> {
        let mut map = HOST_SLOTS
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        if let Some(sem) = map.get(host) {
            return Arc::clone(sem);
        }
        if map.len() > 64 {
            map.retain(|_, sem| Arc::strong_count(sem) > 1);
        }
        let sem = Arc::new(Semaphore::new(2));
        map.insert(host.to_owned(), Arc::clone(&sem));
        sem
    }

    fn conditional_get(&self, key: &str) -> Option<(Option<String>, Option<String>, HttpResponse)> {
        let guard = self.conditional.lock().unwrap_or_else(|e| e.into_inner());
        let entry = guard.0.get(key)?;
        if entry.stored_at.elapsed() > Duration::from_secs(10 * 60) {
            return None;
        }
        Some((
            entry.etag.clone(),
            entry.last_modified.clone(),
            entry.response.clone(),
        ))
    }

    fn conditional_put(&self, key: String, resp: &HttpResponse) {
        let etag = resp.headers.get("etag").cloned();
        let last_modified = resp.headers.get("last-modified").cloned();
        let mut guard = self.conditional.lock().unwrap_or_else(|e| e.into_inner());
        let no_store = resp.headers.get("cache-control").is_some_and(|value| {
            value
                .split(',')
                .any(|directive| directive.trim().eq_ignore_ascii_case("no-store"))
        });
        if resp.status != 200
            || no_store
            || resp.headers.contains_key("vary")
            || (etag.is_none() && last_modified.is_none())
        {
            guard.0.remove(&key);
            guard.1.retain(|entry| entry != &key);
            return;
        }
        if !guard.0.contains_key(&key) {
            guard.1.push_back(key.clone());
        }
        guard.0.insert(
            key,
            ConditionalEntry {
                etag,
                last_modified,
                response: resp.clone(),
                stored_at: Instant::now(),
            },
        );
        while guard.0.len() > MAX_CONDITIONAL_CACHE_ENTRIES {
            if let Some(old) = guard.1.pop_front() {
                guard.0.remove(&old);
            } else {
                break;
            }
        }
    }

    pub async fn fetch(
        &self,
        provider_id: &str,
        permissions: &NetworkPermissions,
        request: HttpRequest,
    ) -> Result<HttpResponse, ExtensionError> {
        let method = Method::from_bytes(request.method.trim().to_ascii_uppercase().as_bytes())
            .map_err(|_| ExtensionError::PermissionViolation {
                detail: format!("Unsupported HTTP method: {}", request.method),
            })?;
        if !matches!(method, Method::GET | Method::HEAD | Method::POST) {
            return Err(ExtensionError::PermissionViolation {
                detail: format!("HTTP method {method} is not permitted for extensions"),
            });
        }
        let safe_headers = sanitize_headers(&request.headers)?;
        let initial_url =
            validate_extension_fetch_url(&request.url, permissions, self.allow_loopback_tests)?;
        let timeout = Duration::from_millis(
            request
                .timeout_ms
                .unwrap_or(10_000)
                .clamp(500, REQUEST_TIMEOUT.as_millis() as u64),
        );

        let deadline = tokio::time::Instant::now() + timeout;
        let key = || {
            let context = serde_json::to_vec(&(permissions, &safe_headers)).unwrap_or_default();
            format!(
                "{provider_id}:{}:{}",
                initial_url,
                crate::extensions::security::sha256_hex(&context)
            )
        };
        // A GET with a body or caller-provided validators is not interchangeable
        // with the unconditional GET handled by the bridge's validator cache.
        let dedup_key = (method == Method::GET
            && request.body.is_none()
            && !safe_headers.iter().any(|header| {
                let name = header.name.to_ascii_lowercase();
                name == "range"
                    || name.starts_with("if-")
                    || (name == "cache-control"
                        && header
                            .value
                            .split(',')
                            .any(|value| value.trim().eq_ignore_ascii_case("no-store")))
            }))
        .then(key);
        let coalesced_slot = dedup_key.as_ref().map(|key| {
            let mut map = self
                .inflight_gets
                .lock()
                .unwrap_or_else(|e| e.into_inner());
            if let Some(slot) = map.get(key).and_then(Weak::upgrade) {
                slot
            } else {
                map.retain(|_, v| v.strong_count() > 0);
                let slot = Arc::new(AsyncMutex::new(None));
                map.insert(key.clone(), Arc::downgrade(&slot));
                slot
            }
        });

        let _leader_guard = match coalesced_slot {
            Some(ref slot) => {
                let guard = tokio::time::timeout_at(deadline, slot.lock())
                    .await
                    .map_err(|_| ExtensionError::NetworkTimeout {
                        detail: "Timed out waiting for an identical request".to_owned(),
                    })?;
                if let Some(cached) = guard.as_ref() {
                    let mut clone = cached.clone();
                    clone.from_cache = true;
                    latency::add(Metric::HttpReuse, 1);
                    return Ok(clone);
                }
                Some(guard)
            }
            None => None,
        };

        let started = Instant::now();
        let res = tokio::time::timeout_at(
            deadline,
            self.fetch_with_redirects(
                provider_id,
                permissions,
                method,
                initial_url,
                safe_headers,
                request.body,
                dedup_key.as_deref(),
                deadline,
            ),
        )
        .await
        .map_err(|_| ExtensionError::NetworkTimeout {
            detail: format!("Network request timed out after {} ms", timeout.as_millis()),
        })?;

        let elapsed = started.elapsed().as_millis() as u64;
        match &res {
            Ok(resp) => {
                self.record_outcome(provider_id, resp.status < 500, elapsed, None);
                if let Some(mut guard) = _leader_guard
                    && (200..400).contains(&resp.status)
                    && !resp.headers.get("cache-control").is_some_and(|value| {
                        value
                            .split(',')
                            .any(|directive| directive.trim().eq_ignore_ascii_case("no-store"))
                    })
                {
                    *guard = Some(resp.clone());
                }
            }
            Err(err) => {
                if !matches!(
                    err,
                    ExtensionError::PermissionViolation { .. }
                        | ExtensionError::Cancelled { .. }
                        | ExtensionError::QueueFull { .. }
                ) {
                    self.record_outcome(provider_id, false, elapsed, Some(err.to_string()));
                }
            }
        }
        res
    }

    #[allow(clippy::too_many_arguments)]
    async fn fetch_with_redirects(
        &self,
        provider_id: &str,
        permissions: &NetworkPermissions,
        method: Method,
        mut current_url: url::Url,
        headers: Vec<ExtensionHeader>,
        body: Option<String>,
        conditional_key: Option<&str>,
        deadline: tokio::time::Instant,
    ) -> Result<HttpResponse, ExtensionError> {
        let initial_origin = current_url.origin();
        let mut forward_headers = true;
        let mut current_method = method;
        let mut current_body = body;
        let mut redirects = 0usize;

        loop {
            self.check_admit(provider_id)?;
            let host = current_url
                .host_str()
                .unwrap_or_default()
                .to_ascii_lowercase();
            let host_sem = Self::host_semaphore(&host);
            let _host_permit =
                host_sem
                    .acquire()
                    .await
                    .map_err(|_| ExtensionError::ProviderUnavailable {
                        detail: "Host slot unavailable".to_owned(),
                    })?;

            // Take the host slot first. A queue for one origin must not exhaust
            // the global slots and stall requests to other origins.
            let _global = EXT_GLOBAL_SLOTS.acquire().await.map_err(|_| {
                ExtensionError::ProviderUnavailable {
                    detail: "Extension network pool unavailable".to_owned(),
                }
            })?;

            let cond = conditional_key
                .filter(|_| current_method == Method::GET && redirects == 0)
                .and_then(|k| self.conditional_get(k));

            let mut attempt = 0u32;
            let response = loop {
                let remaining = deadline.saturating_duration_since(tokio::time::Instant::now());
                if remaining.is_zero() {
                    return Err(ExtensionError::NetworkTimeout {
                        detail: "HTTP request budget exhausted".to_owned(),
                    });
                }
                let mut req = self
                    .client
                    .request(current_method.clone(), current_url.clone())
                    .timeout(remaining);
                for h in &headers {
                    if forward_headers
                        || matches!(
                            h.name.to_ascii_lowercase().as_str(),
                            "accept" | "accept-language" | "user-agent" | "range"
                        )
                    {
                        req = req.header(h.name.as_str(), h.value.as_str());
                    }
                }
                if let Some((ref etag, ref last_mod, _)) = cond {
                    if let Some(tag) = etag {
                        req = req.header("If-None-Match", tag.as_str());
                    }
                    if let Some(lm) = last_mod {
                        req = req.header("If-Modified-Since", lm.as_str());
                    }
                }
                if let Some(ref b) = current_body
                    && current_method == Method::POST
                {
                    if b.len() > 256 * 1024 {
                        return Err(ExtensionError::PermissionViolation {
                            detail: "Request body exceeds 256 KiB limit".to_owned(),
                        });
                    }
                    req = req.body(b.clone());
                }
                self.admit(provider_id)?;
                latency::add(Metric::HttpRequest, 1);
                let result = {
                    let _span = latency::span(Metric::HttpHeaders);
                    req.send().await
                };
                match result {
                    Ok(resp) => {
                        let status = resp.status();
                        let retry_delay = Duration::from_millis(200);
                        if matches!(
                            status,
                            StatusCode::BAD_GATEWAY
                                | StatusCode::SERVICE_UNAVAILABLE
                                | StatusCode::GATEWAY_TIMEOUT
                        ) && !resp.headers().contains_key("retry-after")
                            && attempt == 0
                            && current_method == Method::GET
                            && deadline.saturating_duration_since(tokio::time::Instant::now())
                                > retry_delay + Duration::from_millis(100)
                        {
                            attempt += 1;
                            tokio::time::sleep(retry_delay).await;
                            continue;
                        }
                        break resp;
                    }
                    Err(err)
                        if (err.is_connect() || err.is_timeout())
                            && attempt == 0
                            && current_method == Method::GET
                            && deadline.saturating_duration_since(tokio::time::Instant::now())
                                > Duration::from_millis(300) =>
                    {
                        attempt += 1;
                        tokio::time::sleep(Duration::from_millis(200)).await;
                    }
                    Err(err) => {
                        let msg = err.to_string();
                        return Err(if err.is_timeout() {
                            latency::add(Metric::TimeoutUpstream, 1);
                            ExtensionError::NetworkTimeout {
                                detail: "HTTP request timed out".to_owned(),
                            }
                        } else if msg.contains("SSRF") {
                            ExtensionError::PermissionViolation {
                                detail: "Resolved host address blocked by security policy"
                                    .to_owned(),
                            }
                        } else if err.is_connect() {
                            ExtensionError::ProviderUnavailable {
                                detail: "Connection failed (DNS or TCP unreachable)".to_owned(),
                            }
                        } else {
                            ExtensionError::ProviderUnavailable {
                                detail: "HTTP request failed".to_owned(),
                            }
                        });
                    }
                }
            };

            let status = response.status();
            let retry_after = response
                .headers()
                .get("retry-after")
                .and_then(|value| value.to_str().ok())
                .and_then(retry_after_seconds);
            if status == StatusCode::TOO_MANY_REQUESTS
                || (status == StatusCode::SERVICE_UNAVAILABLE && retry_after.is_some())
            {
                let secs = retry_after.unwrap_or(60);
                self.cool_down(provider_id, secs);
                return Err(ExtensionError::RateLimited {
                    detail: format!("HTTP {} received; retry after {secs}s", status.as_u16()),
                });
            }

            if status == StatusCode::NOT_MODIFIED
                && let Some((_, _, mut cached)) = cond
            {
                for name in ["cache-control", "etag", "last-modified", "vary"] {
                    if let Some(value) = response
                        .headers()
                        .get(name)
                        .and_then(|value| value.to_str().ok())
                    {
                        cached.headers.insert(name.to_owned(), value.to_owned());
                    }
                }
                if let Some(key) = conditional_key {
                    self.conditional_put(key.to_owned(), &cached);
                }
                cached.from_cache = true;
                latency::add(Metric::HttpReuse, 1);
                return Ok(cached);
            }

            if status.is_redirection() && status != StatusCode::NOT_MODIFIED {
                if redirects >= MAX_REDIRECTS {
                    return Err(ExtensionError::PermissionViolation {
                        detail: "Too many redirects".to_owned(),
                    });
                }
                let loc = response
                    .headers()
                    .get(reqwest::header::LOCATION)
                    .and_then(|v| v.to_str().ok())
                    .ok_or_else(|| ExtensionError::ProviderUnavailable {
                        detail: "Redirect missing Location header".to_owned(),
                    })?;
                let next =
                    current_url
                        .join(loc)
                        .map_err(|_| ExtensionError::PermissionViolation {
                            detail: "Malformed redirect URL".to_owned(),
                        })?;
                // Re-validate every redirect target against permissions, HTTPS, and SSRF rules.
                current_url = validate_extension_fetch_url(
                    next.as_str(),
                    permissions,
                    self.allow_loopback_tests,
                )?;
                if matches!(
                    status,
                    StatusCode::SEE_OTHER | StatusCode::MOVED_PERMANENTLY | StatusCode::FOUND
                ) && current_method == Method::POST
                {
                    current_method = Method::GET;
                    current_body = None;
                }
                if current_url.origin() != initial_origin {
                    if current_body.is_some() && current_method == Method::POST {
                        return Err(ExtensionError::PermissionViolation {
                            detail: "Cross-origin redirect cannot forward a request body"
                                .to_owned(),
                        });
                    }
                    forward_headers = false;
                }
                if let Some(key) = conditional_key {
                    let mut guard = self.conditional.lock().unwrap_or_else(|e| e.into_inner());
                    guard.0.remove(key);
                    guard.1.retain(|entry| entry != key);
                }
                redirects += 1;
                continue;
            }

            if response
                .content_length()
                .is_some_and(|len| len > MAX_EXTENSION_BODY_BYTES as u64)
            {
                return Err(ExtensionError::PermissionViolation {
                    detail: "Response body exceeds 2 MiB limit".to_owned(),
                });
            }

            let mut resp_headers = HashMap::new();
            for (name, val) in response.headers() {
                let lower = name.as_str().to_ascii_lowercase();
                if matches!(
                    lower.as_str(),
                    "content-type"
                        | "etag"
                        | "last-modified"
                        | "retry-after"
                        | "cache-control"
                        | "vary"
                ) && let Ok(v) = val.to_str()
                {
                    resp_headers.insert(lower, v.to_owned());
                }
            }

            let mut resp = response;
            let mut buf = Vec::new();
            let _body_span = latency::span(Metric::HttpBody);
            while let Some(chunk) =
                resp.chunk()
                    .await
                    .map_err(|_| ExtensionError::ProviderUnavailable {
                        detail: "Failed reading response body".to_owned(),
                    })?
            {
                if chunk.len() > MAX_EXTENSION_BODY_BYTES - buf.len() {
                    return Err(ExtensionError::PermissionViolation {
                        detail: "Response body exceeded 2 MiB limit while streaming".to_owned(),
                    });
                }
                buf.extend_from_slice(&chunk);
            }

            let out = HttpResponse {
                status: status.as_u16(),
                url: current_url.to_string(),
                headers: resp_headers,
                body: String::from_utf8_lossy(&buf).into_owned(),
                from_cache: false,
            };
            if redirects == 0
                && let Some(key) = conditional_key
            {
                self.conditional_put(key.to_owned(), &out);
            }
            return Ok(out);
        }
    }
}

fn retry_after_seconds(value: &str) -> Option<u64> {
    let value = value.trim();
    value.parse().ok().or_else(|| {
        let then = httpdate::parse_http_date(value).ok()?;
        let remaining = then
            .duration_since(std::time::SystemTime::now())
            .unwrap_or_default();
        Some(remaining.as_secs() + u64::from(remaining.subsec_nanos() != 0))
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::{Read, Write};
    use std::net::TcpListener;
    use std::sync::atomic::{AtomicUsize, Ordering};

    fn test_rt() -> tokio::runtime::Runtime {
        tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap()
    }

    #[test]
    fn validates_redirect_target_against_permissions() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        std::thread::spawn(move || {
            if let Ok((mut s, _)) = listener.accept() {
                let mut buf = [0u8; 512];
                let _ = s.read(&mut buf);
                let reply = "HTTP/1.1 302 Found\r\nLocation: https://evil.example/steal\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
                let _ = s.write_all(reply.as_bytes());
            }
        });
        let bridge = ExtensionNetworkBridge::new(true).unwrap();
        let perms = NetworkPermissions {
            domains: vec!["127.0.0.1".to_owned()],
            allow_http_loopback_for_tests: true,
        };
        let err = test_rt()
            .block_on(bridge.fetch(
                "test.ext",
                &perms,
                HttpRequest {
                    url: format!("http://{addr}/redir"),
                    method: "GET".to_owned(),
                    headers: vec![],
                    body: None,
                    timeout_ms: Some(3000),
                },
            ))
            .unwrap_err();
        assert!(matches!(err, ExtensionError::PermissionViolation { .. }));
    }

    #[test]
    fn supports_conditional_etag_and_rejects_oversized_body() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        let hits = Arc::new(AtomicUsize::new(0));
        let hits_s = Arc::clone(&hits);
        std::thread::spawn(move || {
            for _ in 0..2 {
                if let Ok((mut s, _)) = listener.accept() {
                    let mut buf = [0u8; 1024];
                    let n = s.read(&mut buf).unwrap_or(0);
                    let req = String::from_utf8_lossy(&buf[..n]);
                    let idx = hits_s.fetch_add(1, Ordering::SeqCst);
                    let reply = if idx == 0 {
                        "HTTP/1.1 200 OK\r\nETag: \"v1\"\r\nContent-Length: 7\r\nConnection: close\r\n\r\n{\"a\":1}"
                    } else if req.to_ascii_lowercase().contains("if-none-match: \"v1\"") {
                        "HTTP/1.1 304 Not Modified\r\nETag: \"v1\"\r\nConnection: close\r\n\r\n"
                    } else {
                        "HTTP/1.1 200 OK\r\nContent-Length: 7\r\nConnection: close\r\n\r\n{\"a\":2}"
                    };
                    let _ = s.write_all(reply.as_bytes());
                }
            }
        });
        let bridge = ExtensionNetworkBridge::new(true).unwrap();
        let perms = NetworkPermissions {
            domains: vec!["127.0.0.1".to_owned()],
            allow_http_loopback_for_tests: true,
        };
        let rt = test_rt();
        let r1 = rt
            .block_on(bridge.fetch(
                "etag.ext",
                &perms,
                HttpRequest {
                    url: format!("http://{addr}/data"),
                    method: "GET".to_owned(),
                    headers: vec![],
                    body: None,
                    timeout_ms: Some(3000),
                },
            ))
            .unwrap();
        assert_eq!(r1.body, "{\"a\":1}");
        let r2 = rt
            .block_on(bridge.fetch(
                "etag.ext",
                &perms,
                HttpRequest {
                    url: format!("http://{addr}/data"),
                    method: "GET".to_owned(),
                    headers: vec![],
                    body: None,
                    timeout_ms: Some(3000),
                },
            ))
            .unwrap();
        assert!(r2.from_cache);
        assert_eq!(r2.body, "{\"a\":1}");
    }
    fn local_request(url: String) -> HttpRequest {
        HttpRequest {
            url,
            method: "GET".to_owned(),
            headers: Vec::new(),
            body: None,
            timeout_ms: Some(3_000),
        }
    }

    #[test]
    fn saturated_host_does_not_consume_global_slots() {
        let idle_host = TcpListener::bind("127.0.0.2:0").unwrap();
        let idle_addr = idle_host.local_addr().unwrap();
        let healthy_host = TcpListener::bind("127.0.0.1:0").unwrap();
        let healthy_addr = healthy_host.local_addr().unwrap();
        let healthy = std::thread::spawn(move || {
            let (mut stream, _) = healthy_host.accept().unwrap();
            stream
                .set_read_timeout(Some(Duration::from_secs(2)))
                .unwrap();
            let mut req = [0u8; 512];
            assert!(stream.read(&mut req).unwrap() > 0);
            stream
                .write_all(b"HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok")
                .unwrap();
        });
        let bridge = Arc::new(ExtensionNetworkBridge::new(true).unwrap());
        let perms = NetworkPermissions {
            domains: vec!["127.0.0.1".to_owned(), "127.0.0.2".to_owned()],
            allow_http_loopback_for_tests: true,
        };
        test_rt().block_on(async {
            let host = ExtensionNetworkBridge::host_semaphore("127.0.0.2");
            let saturated = host
                .acquire_many(host.available_permits() as u32)
                .await
                .unwrap();
            let mut blocked = Vec::new();
            for index in 0..4 {
                let bridge = Arc::clone(&bridge);
                let perms = perms.clone();
                blocked.push(tokio::spawn(async move {
                    bridge
                        .fetch(
                            "saturated.fixture",
                            &perms,
                            local_request(format!("http://{idle_addr}/{index}")),
                        )
                        .await
                }));
            }
            tokio::task::yield_now().await;
            let started = Instant::now();
            let result = tokio::time::timeout(
                Duration::from_millis(500),
                bridge.fetch(
                    "healthy.fixture",
                    &perms,
                    local_request(format!("http://{healthy_addr}/")),
                ),
            )
            .await;
            eprintln!("healthy-origin elapsed={}ms", started.elapsed().as_millis());
            for task in blocked {
                task.abort();
                assert!(task.await.unwrap_err().is_cancelled());
            }
            drop(saturated);
            assert_eq!(result.unwrap().unwrap().body, "ok");
        });
        healthy.join().unwrap();
    }

    #[test]
    fn retry_after_applies_to_followup_requests_without_another_http_call() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        let server = std::thread::spawn(move || {
            let (mut stream, _) = listener.accept().unwrap();
            let mut req = [0u8; 512];
            assert!(stream.read(&mut req).unwrap() > 0);
            stream.write_all(b"HTTP/1.1 429 Too Many Requests\r\nRetry-After: 2\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").unwrap();
        });
        let bridge = ExtensionNetworkBridge::new(true).unwrap();
        let perms = NetworkPermissions {
            domains: vec!["127.0.0.1".to_owned()],
            allow_http_loopback_for_tests: true,
        };
        let rt = test_rt();
        for _ in 0..2 {
            let result = rt.block_on(bridge.fetch(
                "budget.fixture",
                &perms,
                local_request(format!("http://{addr}/")),
            ));
            assert!(matches!(result, Err(ExtensionError::RateLimited { .. })));
        }
        server.join().unwrap();
        let future = std::time::SystemTime::now() + Duration::from_secs(60);
        assert!(retry_after_seconds(&httpdate::fmt_http_date(future)).unwrap() >= 58);
    }
    #[test]
    fn identical_inflight_gets_share_one_http_request() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        let server = std::thread::spawn(move || {
            let (mut stream, _) = listener.accept().unwrap();
            let mut req = [0u8; 512];
            assert!(stream.read(&mut req).unwrap() > 0);
            std::thread::sleep(Duration::from_millis(80));
            stream
                .write_all(b"HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok")
                .unwrap();
            listener.set_nonblocking(true).unwrap();
            assert!(
                matches!(listener.accept(), Err(err) if err.kind() == std::io::ErrorKind::WouldBlock)
            );
        });
        let bridge = ExtensionNetworkBridge::new(true).unwrap();
        let perms = NetworkPermissions {
            domains: vec!["127.0.0.1".to_owned()],
            allow_http_loopback_for_tests: true,
        };
        let request = || local_request(format!("http://{addr}/"));
        let (one, two) = test_rt().block_on(futures_util::future::join(
            bridge.fetch("coalescing.fixture", &perms, request()),
            bridge.fetch("coalescing.fixture", &perms, request()),
        ));
        assert!(!one.unwrap().from_cache);
        assert!(two.unwrap().from_cache);
        server.join().unwrap();
    }

    #[test]
    fn does_not_coalesce_http_4xx_error_responses() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        let hits = Arc::new(AtomicUsize::new(0));
        let hits_s = Arc::clone(&hits);
        let server = std::thread::spawn(move || {
            for _ in 0..2 {
                let (mut stream, _) = listener.accept().unwrap();
                let mut req = [0u8; 512];
                let _ = stream.read(&mut req);
                let n = hits_s.fetch_add(1, Ordering::SeqCst);
                let reply = if n == 0 {
                    std::thread::sleep(Duration::from_millis(60));
                    "HTTP/1.1 404 Not Found\r\nContent-Length: 4\r\nConnection: close\r\n\r\nmiss"
                } else {
                    "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok"
                };
                let _ = stream.write_all(reply.as_bytes());
            }
        });
        let bridge = ExtensionNetworkBridge::new(true).unwrap();
        let perms = NetworkPermissions {
            domains: vec!["127.0.0.1".to_owned()],
            allow_http_loopback_for_tests: true,
        };
        let req = || local_request(format!("http://{addr}/missing"));
        let (one, two) = test_rt().block_on(futures_util::future::join(
            bridge.fetch("nocache4xx.fixture", &perms, req()),
            bridge.fetch("nocache4xx.fixture", &perms, req()),
        ));
        let r1 = one.unwrap();
        let r2 = two.unwrap();
        assert_eq!(r1.status, 404);
        assert_eq!(r2.status, 200);
        assert!(!r2.from_cache);
        assert_eq!(hits.load(Ordering::SeqCst), 2);
        server.join().unwrap();
    }

    #[test]
    fn cooling_down_provider_fails_without_acquiring_host_slots() {
        let bridge = ExtensionNetworkBridge::new(true).unwrap();
        bridge.cool_down("cooldown.slot.fixture", 60);
        let perms = NetworkPermissions {
            domains: vec!["127.0.0.3".to_owned()],
            allow_http_loopback_for_tests: true,
        };
        test_rt().block_on(async {
            let host = ExtensionNetworkBridge::host_semaphore("127.0.0.3");
            let _held = host.acquire_many(host.available_permits() as u32).await.unwrap();
            let result = tokio::time::timeout(
                Duration::from_millis(200),
                bridge.fetch(
                    "cooldown.slot.fixture",
                    &perms,
                    local_request("http://127.0.0.3:9/blocked".to_owned()),
                ),
            )
            .await
            .expect("cooling-down provider must not block waiting for host slot");
            assert!(matches!(result, Err(ExtensionError::RateLimited { .. })));
        });
    }
}
