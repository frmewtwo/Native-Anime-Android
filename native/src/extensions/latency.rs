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
}

const LABELS: [&str; 25] = [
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
];

pub struct ProviderTrace {
    id: u64,
    operation: &'static str,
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
        metrics: Default::default(),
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
            let values: Vec<_> = LABELS
                .iter()
                .zip(&trace.metrics)
                .filter_map(|(label, value)| {
                    let value = value.load(Ordering::Relaxed);
                    (value > 0).then(|| format!("{label}={value}"))
                })
                .collect();
            format!(
                "request_id={} nativeTrace={} operation={} {}",
                trace.id,
                trace.id,
                trace.operation,
                values.join(" ")
            )
        })
        .collect::<Vec<_>>()
        .join("\n")
}
