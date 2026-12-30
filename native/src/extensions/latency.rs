use std::collections::VecDeque;
use std::future::Future;
use std::sync::{
    Arc, Mutex, OnceLock,
    atomic::{AtomicU64, Ordering},
};
use std::time::Instant;

#[derive(Clone, Copy)]
pub enum Metric {
    Queue,
    ColdInit,
    WarmInit,
    ResolveAnime,
    GetEpisodes,
    GetStreams,
    MappingHit,
    EpisodesHit,
    StreamsHit,
    HttpRequest,
    HttpReuse,
    WorkerAcquired,
    WorkerLookup,
    ContextCreation,
    ModuleEvaluation,
    ProviderInitialize,
    ProviderSnapshotBuild,
    PersistentCacheRead,
    HttpHeaders,
    HttpBody,
    ModuleCacheHit,
    ModuleCacheMiss,
    Match,
    Parse,
    UniffiCallback,
    TimeoutScheduler,
    TimeoutRuntime,
    TimeoutUpstream,
    SpeculativePromoted,
    CancelledCount,
    ProviderFailure,
    DnsLookupUs,
    RegistryInitUs,
    SubscriberJoined,
    SubscriberDetached,
    DeadlineExtended,
}

const LABELS: [&str; 36] = [
    "queueUs",
    "quickJsColdUs",
    "quickJsWarmUs",
    "resolveAnimeUs",
    "getEpisodesUs",
    "getStreamsUs",
    "mappingHit",
    "episodesHit",
    "streamsHit",
    "httpRequests",
    "httpReuse",
    "workerAcquired",
    "workerLookupUs",
    "quickJsContextUs",
    "moduleEvaluationUs",
    "providerInitializeUs",
    "providerSnapshotBuildUs",
    "persistentCacheReadUs",
    "httpToHeadersUs",
    "httpBodyUs",
    "moduleCacheHit",
    "moduleCacheMiss",
    "matchUs",
    "parseUs",
    "uniffiCallbackUs",
    "timeoutScheduler",
    "timeoutRuntime",
    "timeoutUpstream",
    "speculativePromoted",
    "cancelled",
    "providerFailure",
    "dnsLookupUs",
    "registryInitUs",
    "subscriberJoined",
    "subscriberDetached",
    "deadlineExtended",
];

pub struct ProviderTrace {
    id: u64,
    operation: &'static str,
    provider_id: Mutex<Option<String>>,
    outcome: Mutex<Option<&'static str>>,
    metrics: [AtomicU64; LABELS.len()],
}

tokio::task_local! { static ACTIVE: Option<Arc<ProviderTrace>>; }

static RECENT: OnceLock<Mutex<VecDeque<Arc<ProviderTrace>>>> = OnceLock::new();

pub async fn measure<T>(id: u64, operation: &'static str, future: impl Future<Output = T>) -> T {
    if id == 0 {
        return future.await;
    }
    let trace = Arc::new(ProviderTrace {
        id,
        operation,
        provider_id: Mutex::new(None),
        outcome: Mutex::new(None),
        metrics: std::array::from_fn(|_| AtomicU64::new(0)),
    });
    {
        let mut recent = RECENT
            .get_or_init(Mutex::default)
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        if recent.len() == 96 {
            recent.pop_front();
        }
        recent.push_back(Arc::clone(&trace));
    }
    ACTIVE.scope(Some(trace), future).await
}

pub fn current() -> Option<Arc<ProviderTrace>> {
    ACTIVE.try_with(Clone::clone).ok().flatten()
}

pub fn set_provider(provider_id: &str) {
    let _ = ACTIVE.try_with(|trace| {
        if let Some(trace) = trace {
            let safe = provider_id
                .chars()
                .filter(|c| c.is_ascii_alphanumeric() || matches!(c, '.' | '-' | '_'))
                .take(64)
                .collect::<String>();
            if !safe.is_empty() {
                *trace.provider_id.lock().unwrap_or_else(|e| e.into_inner()) = Some(safe);
            }
        }
    });
}

pub fn set_outcome(outcome: &'static str) {
    let _ = ACTIVE.try_with(|trace| {
        if let Some(trace) = trace {
            *trace.outcome.lock().unwrap_or_else(|e| e.into_inner()) = Some(outcome);
        }
    });
}

pub fn with_worker<T>(trace: Option<Arc<ProviderTrace>>, work: impl FnOnce() -> T) -> T {
    ACTIVE.sync_scope(trace, work)
}

pub async fn with_network<T>(
    trace: Option<Arc<ProviderTrace>>,
    work: impl Future<Output = T>,
) -> T {
    ACTIVE.scope(trace, work).await
}

pub fn add(metric: Metric, value: u64) {
    let _ = ACTIVE.try_with(|trace| {
        if let Some(trace) = trace {
            trace.metrics[metric as usize].fetch_add(value, Ordering::Relaxed);
        }
    });
}

pub struct Span {
    metric: Option<Metric>,
    started: Instant,
}

pub fn span(metric: impl Into<Option<Metric>>) -> Span {
    Span {
        metric: metric.into(),
        started: Instant::now(),
    }
}

impl Drop for Span {
    fn drop(&mut self) {
        if let Some(metric) = self.metric {
            add(metric, self.started.elapsed().as_micros().max(1) as u64);
        }
    }
}

pub fn report() -> String {
    let Some(recent) = RECENT.get() else {
        return String::new();
    };
    let recent = recent.lock().unwrap_or_else(|e| e.into_inner());
    recent
        .iter()
        .rev()
        .take(24)
        .map(|trace| {
            let mut parts = Vec::with_capacity(LABELS.len() + 2);
            if let Some(provider) = trace
                .provider_id
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .as_deref()
            {
                parts.push(format!("provider={provider}"));
            }
            if let Some(outcome) = *trace.outcome.lock().unwrap_or_else(|e| e.into_inner()) {
                parts.push(format!("outcome={outcome}"));
            }
            for (label, value) in LABELS.iter().zip(&trace.metrics) {
                let value = value.load(Ordering::Relaxed);
                if value > 0 {
                    parts.push(format!("{label}={value}"));
                }
            }
            format!(
                "request_id={} nativeTrace={} operation={} {}",
                trace.id,
                trace.id,
                trace.operation,
                parts.join(" ")
            )
        })
        .collect::<Vec<_>>()
        .join("\n")
}
