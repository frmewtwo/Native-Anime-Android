use crate::extensions::latency::{self, Metric, ProviderTrace};
use crate::extensions::network_bridge::{ExtensionNetworkBridge, HttpRequest, HttpResponse};
use crate::extensions::scheduler::{CancelHandle, MAX_WORKERS, WorkerPermit};
use crate::extensions::security::{sanitize_log_message, sha256_hex};
pub use crate::extensions::storage::{ExtensionStorage, MAX_STORAGE_BYTES};
use crate::extensions::types::{ExtensionError, ExtensionManifest, STILL_SDK_VERSION};
use base64::Engine as _;
use base64::engine::general_purpose::STANDARD as BASE64;
use rquickjs::{Context, Function, Module, Object, Runtime};
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};
use std::sync::{
    Arc, Mutex, OnceLock,
    atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering},
    mpsc,
};
use std::time::{Duration, Instant};

pub const DEFAULT_MEMORY_LIMIT_BYTES: usize = 16 * 1024 * 1024;
pub const LOW_MEMORY_LIMIT_BYTES: usize = 8 * 1024 * 1024;
pub const DEFAULT_STACK_LIMIT_BYTES: usize = 512 * 1024;
pub const DEFAULT_EXEC_TIMEOUT: Duration = Duration::from_secs(15);
const MAX_HOST_EVENTS: usize = 48;
const DEFAULT_IDLE_SECS: usize = 300;
static INTERRUPT_EPOCH: OnceLock<Instant> = OnceLock::new();

fn monotonic_nanos(instant: Instant) -> u64 {
    let base = *INTERRUPT_EPOCH.get_or_init(Instant::now);
    instant.saturating_duration_since(base).as_nanos().min(u64::MAX as u128) as u64
}

/// Trusted internal JS bootstrap evaluated in-memory per runtime.
/// Exposes a compact, sanitized SDK surface (`globalThis.__still`, `fetch`, `console`, `setTimeout`, `clearTimeout`, `URL`, `crypto`).
/// Never exposes filesystem, OS, process, JNI, native modules, or arbitrary bytecode loading.
const TRUSTED_BOOTSTRAP_JS: &str = r#"
(function() {
  "use strict";
  const host = globalThis.__host;
  delete globalThis.__host;

  const pendingFetches = new Map();
  let nextFetchId = 1;

  globalThis.__resolveFetch = function(id, ok, payloadJson) {
    const entry = pendingFetches.get(id);
    if (!entry) return;
    pendingFetches.delete(id);
    let data;
    try { data = JSON.parse(payloadJson); } catch (e) {
      entry.reject(new Error("Invalid fetch payload"));
      return;
    }
    if (!ok) {
      const err = new Error(data && data.message ? data.message : "Network error");
      err.code = data && data.code ? data.code : "NetworkError";
      entry.reject(err);
      return;
    }
    const headersMap = data.headers || {};
    entry.resolve({
      ok: data.status >= 200 && data.status < 300,
      status: data.status,
      url: data.url,
      fromCache: Boolean(data.from_cache),
      headers: {
        get(name) {
          const k = String(name || "").toLowerCase();
          return Object.prototype.hasOwnProperty.call(headersMap, k) ? headersMap[k] : null;
        },
        raw() { return Object.assign({}, headersMap); }
      },
      text() { return Promise.resolve(data.body || ""); },
      json() {
        try { return Promise.resolve(JSON.parse(data.body || "")); }
        catch (e) { return Promise.reject(new Error("Invalid JSON response")); }
      }
    });
  };

  globalThis.__activeFetchFn = host.startFetch;
  globalThis.__activeTimerFn = host.scheduleTimer;

  function safeFetch(url, options) {
    const opts = options || {};
    const headers = [];
    if (opts.headers && typeof opts.headers === "object") {
      for (const [name, value] of Object.entries(opts.headers)) {
        headers.push({ name: String(name), value: String(value) });
      }
    }
    const id = nextFetchId++;
    const req = {
      url: String(url || ""),
      method: opts.method ? String(opts.method) : "GET",
      headers,
      body: opts.body != null ? String(opts.body) : null,
      timeout_ms: opts.timeoutMs != null ? Number(opts.timeoutMs) : null
    };
    return new Promise((resolve, reject) => {
      pendingFetches.set(id, { resolve, reject });
      if (!globalThis.__activeFetchFn(id, JSON.stringify(req))) {
        pendingFetches.delete(id);
        const err = new Error("Too many pending extension requests");
        err.code = "QueueFull";
        reject(err);
      }
    });
  }

  const pendingTimers = new Map();
  let nextTimerId = 1;
  globalThis.__fireTimer = function(id) {
    const fn = pendingTimers.get(id);
    if (!fn) return;
    pendingTimers.delete(id);
    fn();
  };
  globalThis.__clearHostEvents = function() {
    pendingFetches.clear();
    pendingTimers.clear();
  };
  globalThis.setTimeout = function(fn, delayMs) {
    if (typeof fn !== "function") return 0;
    const id = nextTimerId++;
    pendingTimers.set(id, fn);
    const ms = Math.max(0, Math.min(Number(delayMs) || 0, 10000));
    if (!globalThis.__activeTimerFn(id, ms)) {
      pendingTimers.delete(id);
      throw new Error("Too many pending extension timers");
    }
    return id;
  };
  globalThis.clearTimeout = function(id) {
    pendingTimers.delete(Number(id));
  };
  if (typeof globalThis.URL !== "function") {
    const parseQuery = (search) => {
      const entries = [];
      const raw = String(search || "").replace(/^\?/, "");
      if (!raw) return entries;
      for (const pair of raw.split("&")) {
        if (!pair) continue;
        const eq = pair.indexOf("=");
        const k = eq === -1 ? pair : pair.slice(0, eq);
        const v = eq === -1 ? "" : pair.slice(eq + 1);
        const dec = (s) => {
          try { return decodeURIComponent(String(s).replace(/\+/g, " ")); }
          catch (_) { return String(s); }
        };
        entries.push([dec(k), dec(v)]);
      }
      return entries;
    };
    globalThis.URL = function URL(input, base) {
      let raw = String(input == null ? "" : input).trim();
      if (base != null && !/^[a-zA-Z][a-zA-Z0-9+.-]*:/.test(raw)) {
        const b = new URL(String(base));
        if (raw.startsWith("//")) raw = b.protocol + raw;
        else if (raw.startsWith("/")) raw = b.origin + raw;
        else raw = b.origin + b.pathname.replace(/[^/]*$/, "") + raw;
      }
      const m = raw.match(/^([a-zA-Z][a-zA-Z0-9+.-]*):\/\/([^/?#]*)([^?#]*)(\?[^#]*)?(#.*)?$/);
      if (!m) throw new TypeError("Invalid URL: " + raw);
      const protocol = m[1].toLowerCase() + ":";
      const authority = m[2];
      const atIdx = authority.lastIndexOf("@");
      const hostPart = atIdx >= 0 ? authority.slice(atIdx + 1) : authority;
      let hostname = hostPart;
      let port = "";
      if (hostPart.startsWith("[")) {
        const endBr = hostPart.indexOf("]");
        if (endBr >= 0) {
          hostname = hostPart.slice(0, endBr + 1).toLowerCase();
          if (hostPart[endBr + 1] === ":") port = hostPart.slice(endBr + 2);
        }
      } else {
        const colon = hostPart.lastIndexOf(":");
        if (colon >= 0) {
          hostname = hostPart.slice(0, colon).toLowerCase();
          port = hostPart.slice(colon + 1);
        } else {
          hostname = hostPart.toLowerCase();
        }
      }
      const defaultPort = protocol === "https:" ? "443" : (protocol === "http:" ? "80" : "");
      const normPort = port === defaultPort ? "" : port;
      const host = normPort ? `${hostname}:${normPort}` : hostname;
      const origin = `${protocol}//${host}`;
      const pathname = m[3] || "/";
      const search = m[4] || "";
      const hash = m[5] || "";
      const href = `${origin}${pathname}${search}${hash}`;
      const params = parseQuery(search);
      this.protocol = protocol;
      this.hostname = hostname;
      this.port = normPort;
      this.host = host;
      this.origin = origin;
      this.pathname = pathname;
      this.search = search;
      this.hash = hash;
      this.href = href;
      this.searchParams = {
        get(name) {
          const target = String(name);
          for (const [k, v] of params) { if (k === target) return v; }
          return null;
        },
        has(name) {
          const target = String(name);
          return params.some(([k]) => k === target);
        }
      };
      this.toString = () => this.href;
    };
  }

  globalThis.fetch = safeFetch;
  globalThis.console = {
    log(...args) { host.log("info", args.map(a => typeof a === "string" ? a : JSON.stringify(a)).join(" ")); },
    warn(...args) { host.log("warn", args.map(a => typeof a === "string" ? a : JSON.stringify(a)).join(" ")); },
    error(...args) { host.log("error", args.map(a => typeof a === "string" ? a : JSON.stringify(a)).join(" ")); },
  };
  globalThis.__still = {
    sdkVersion: host.sdkVersion(),
    fetch: safeFetch,
    crypto: {
      sha256: (s) => host.sha256(String(s || "")),
      base64Encode: (s) => host.b64Encode(String(s || "")),
      base64Decode: (s) => host.b64Decode(String(s || "")),
    },
    storage: {
      get: (k) => {
        const v = host.storageGet(String(k || ""));
        return v === "" ? null : v;
      },
      set: (k, v) => host.storageSet(String(k || ""), String(v || "")),
      remove: (k) => host.storageRemove(String(k || "")),
    },
    settings: JSON.parse(host.settingsJson() || "{}"),
    matchAnime: (queryObj, candidates) => {
      const res = host.matchAnime(
        JSON.stringify(queryObj || {}),
        JSON.stringify(Array.isArray(candidates) ? candidates : [])
      );
      return res === "" ? null : JSON.parse(res);
    },
    console: globalThis.console,
  };
  globalThis.__hasMethod = function(method) {
    const ext = globalThis.__extension;
    return Boolean(ext && typeof ext[method] === "function");
  };
  globalThis.__invoke = function(method, argJson, arg2Json) {
    const ext = globalThis.__extension;
    if (!ext || typeof ext[method] !== "function") {
      throw new Error("Extension does not implement " + method);
    }
    const a1 = argJson === "" ? undefined : JSON.parse(argJson);
    const a2 = arg2Json === "" ? undefined : JSON.parse(arg2Json);
    return Promise.resolve(arg2Json === "" ? ext[method](a1) : ext[method](a1, a2))
      .then(res => JSON.stringify(res === undefined ? null : res));
  };
})();
"#;

// Only populated on the owning QuickJS worker during speculative initialization.
thread_local! {
    static OFFLINE_PREPARATION: std::cell::RefCell<Option<Arc<AtomicBool>>> = const { std::cell::RefCell::new(None) };
}

struct WorkerCall {
    manifest: ExtensionManifest,
    script: Arc<str>,
    trace: Option<Arc<ProviderTrace>>,
    settings_json: String,
    method: String,
    arg1_json: String,
    arg2_json: String,
    deadline: Instant,
    cancel: Arc<AtomicBool>,
    _permit: WorkerPermit,
    reply: tokio::sync::oneshot::Sender<Result<(String, bool), ExtensionError>>,
}

struct RuntimeEvent {
    kind: RuntimeEventKind,
}

enum RuntimeEventKind {
    FetchDone {
        id: u32,
        result: Result<HttpResponse, ExtensionError>,
    },
    TimerFired {
        id: u32,
    },
}

struct LoadedSlot {
    runtime: Runtime,
    context: Context,
    version: String,
    content_sha256: String,
    settings_hash: String,
    last_used: Instant,
    interrupt_state: Arc<InterruptState>,
}

struct InterruptState {
    deadline_nanos: AtomicU64,
    cancel: Mutex<Arc<AtomicBool>>,
    out_of_time: AtomicBool,
    cancelled: AtomicBool,
}

impl InterruptState {
    fn new() -> Self {
        Self {
            deadline_nanos: AtomicU64::new(monotonic_nanos(Instant::now() + DEFAULT_EXEC_TIMEOUT)),
            cancel: Mutex::new(Arc::new(AtomicBool::new(false))),
            out_of_time: AtomicBool::new(false),
            cancelled: AtomicBool::new(false),
        }
    }

    fn arm(&self, deadline: Instant, cancel: Arc<AtomicBool>) {
        self.deadline_nanos
            .store(monotonic_nanos(deadline), Ordering::Release);
        *self.cancel.lock().unwrap_or_else(|e| e.into_inner()) = cancel;
        self.out_of_time.store(false, Ordering::Release);
        self.cancelled.store(false, Ordering::Release);
    }

    fn should_interrupt(&self) -> bool {
        if self
            .cancel
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .load(Ordering::Acquire)
        {
            self.cancelled.store(true, Ordering::Release);
            return true;
        }
        if monotonic_nanos(Instant::now()) >= self.deadline_nanos.load(Ordering::Acquire) {
            self.out_of_time.store(true, Ordering::Release);
            return true;
        }
        false
    }
}

struct PendingHostEvents {
    tx: mpsc::Sender<RuntimeEvent>,
    tasks: Arc<Mutex<Vec<tokio::task::AbortHandle>>>,
}

impl PendingHostEvents {
    fn new(tx: mpsc::Sender<RuntimeEvent>) -> Self {
        Self {
            tx,
            tasks: Arc::new(Mutex::new(Vec::new())),
        }
    }
}

impl Drop for PendingHostEvents {
    fn drop(&mut self) {
        for task in self
            .tasks
            .lock()
            .unwrap_or_else(|error| error.into_inner())
            .drain(..)
        {
            task.abort();
        }
    }
}

fn track_host_task(
    tasks: &Mutex<Vec<tokio::task::AbortHandle>>,
    task: tokio::task::JoinHandle<()>,
) {
    let mut tasks = tasks.lock().unwrap_or_else(|error| error.into_inner());
    tasks.retain(|task| !task.is_finished());
    tasks.push(task.abort_handle());
}

/// Lazily starts the dedicated OS threads assigned by the priority scheduler.
/// A permit covers the whole provider operation, including every JS call.
pub struct ExtensionRuntimeHost {
    workers: Mutex<[Option<WorkerThread>; MAX_WORKERS]>,
    network: Arc<ExtensionNetworkBridge>,
    storage: Arc<ExtensionStorage>,
    tokio_handle: tokio::runtime::Handle,
    memory_limit: Arc<AtomicUsize>,
    idle_seconds: Arc<AtomicUsize>,
    bytecode_cache_dir: Arc<Mutex<Option<std::path::PathBuf>>>,
}

struct WorkerThread {
    tx: mpsc::SyncSender<WorkerCommand>,
    shared: Arc<WorkerShared>,
}

#[derive(Default)]
struct WorkerShared {
    maintenance: Mutex<WorkerMaintenance>,
    active: AtomicBool,
    wake_pending: AtomicBool,
    warm: AtomicUsize,
}

#[derive(Default)]
struct WorkerMaintenance {
    clear_all: bool,
    evict: HashSet<String>,
}

enum WorkerCommand {
    Call(Box<WorkerCall>),
    Wake,
}

struct CancelOnDrop(Option<CancelHandle>);

impl Drop for CancelOnDrop {
    fn drop(&mut self) {
        if let Some(cancel) = self.0.take() {
            cancel.cancel();
        }
    }
}

struct ActiveCall<'a>(&'a AtomicBool);

impl Drop for ActiveCall<'_> {
    fn drop(&mut self) {
        self.0.store(false, Ordering::Release);
    }
}

impl ExtensionRuntimeHost {
    pub fn new(
        network: Arc<ExtensionNetworkBridge>,
        storage: Arc<ExtensionStorage>,
        tokio_handle: tokio::runtime::Handle,
    ) -> Self {
        Self {
            workers: Mutex::new(Default::default()),
            network,
            storage,
            tokio_handle,
            memory_limit: Arc::new(AtomicUsize::new(DEFAULT_MEMORY_LIMIT_BYTES)),
            idle_seconds: Arc::new(AtomicUsize::new(DEFAULT_IDLE_SECS)),
            bytecode_cache_dir: Arc::new(Mutex::new(None)),
        }
    }

    pub fn set_bytecode_cache_dir(&self, dir: Option<std::path::PathBuf>) {
        *self.bytecode_cache_dir.lock().unwrap_or_else(|e| e.into_inner()) = dir;
    }

    fn worker(&self, index: usize) -> Result<mpsc::SyncSender<WorkerCommand>, ExtensionError> {
        let mut workers = self.workers.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(worker) = &workers[index] {
            return Ok(worker.tx.clone());
        }
        let (tx, rx) = mpsc::sync_channel(2);
        let shared = Arc::new(WorkerShared::default());
        let state = Arc::clone(&shared);
        let network = Arc::clone(&self.network);
        let storage = Arc::clone(&self.storage);
        let tokio_handle = self.tokio_handle.clone();
        let memory_limit = Arc::clone(&self.memory_limit);
        let idle_seconds = Arc::clone(&self.idle_seconds);
        let bytecode_cache_dir = Arc::clone(&self.bytecode_cache_dir);
        std::thread::Builder::new()
            .name(format!("still-qjs-{index}"))
            .stack_size(2 * 1024 * 1024)
            .spawn(move || {
                run_worker_loop(
                    rx,
                    state,
                    memory_limit,
                    idle_seconds,
                    bytecode_cache_dir,
                    network,
                    storage,
                    tokio_handle,
                )
            })
            .map_err(|err| ExtensionError::InitFailed {
                detail: format!("Could not start QuickJS worker: {err}"),
            })?;
        workers[index] = Some(WorkerThread {
            tx: tx.clone(),
            shared,
        });
        Ok(tx)
    }

    #[allow(clippy::too_many_arguments)]
    pub async fn call_json(
        &self,
        permit: &WorkerPermit,
        manifest: ExtensionManifest,
        script: Arc<str>,
        settings_json: String,
        method: &str,
        arg1_json: String,
        arg2_json: Option<String>,
        timeout: Duration,
        cancel: CancelHandle,
    ) -> Result<(String, bool), ExtensionError> {
        let _method = latency::span(match method {
            "resolveAnime" => Some(Metric::ResolveAnime),
            "getEpisodes" => Some(Metric::GetEpisodes),
            "getStreams" => Some(Metric::GetStreams),
            _ => None,
        });
        if cancel.is_cancelled() {
            return Err(ExtensionError::Cancelled {
                detail: "Extension task cancelled".to_owned(),
            });
        }
        let tx = {
            let _span = latency::span(Metric::WorkerLookup);
            self.worker(permit.worker())?
        };
        let (reply_tx, reply_rx) = tokio::sync::oneshot::channel();
        let mut cancellation = CancelOnDrop(Some(cancel.clone()));
        let call = WorkerCall {
            manifest,
            script,
            trace: latency::current(),
            settings_json,
            method: method.to_owned(),
            arg1_json,
            arg2_json: arg2_json.unwrap_or_default(),
            deadline: Instant::now() + timeout,
            cancel: cancel.raw(),
            _permit: permit.clone(),
            reply: reply_tx,
        };
        tx.try_send(WorkerCommand::Call(Box::new(call)))
            .map_err(|err| match err {
                mpsc::TrySendError::Full(_) => ExtensionError::QueueFull {
                    detail: "QuickJS worker queue is full".to_owned(),
                },
                mpsc::TrySendError::Disconnected(_) => ExtensionError::InitFailed {
                    detail: "QuickJS worker is unavailable".to_owned(),
                },
            })?;
        let result = reply_rx.await;
        cancellation.0 = None;
        result.map_err(|_| ExtensionError::Internal {
            detail: "QuickJS worker dropped response channel".to_owned(),
        })?
    }

    fn notify_workers(&self, update: impl Fn(&mut WorkerMaintenance)) {
        let workers = self.workers.lock().unwrap_or_else(|e| e.into_inner());
        for worker in workers.iter().flatten() {
            update(
                &mut worker
                    .shared
                    .maintenance
                    .lock()
                    .unwrap_or_else(|e| e.into_inner()),
            );
            // A queued call already wakes this thread and applies maintenance.
            if !worker.shared.wake_pending.swap(true, Ordering::AcqRel)
                && worker.tx.try_send(WorkerCommand::Wake).is_err()
            {
                worker.shared.wake_pending.store(false, Ordering::Release);
            }
        }
    }

    pub fn evict_extension(&self, ext_id: &str) {
        self.notify_workers(|state| {
            if state.evict.len() < 32 && !state.clear_all {
                state.evict.insert(ext_id.to_owned());
            } else {
                state.evict.clear();
                state.clear_all = true;
            }
        });
    }

    pub fn trim_idle(&self, all: bool) {
        self.notify_workers(|state| state.clear_all |= all);
    }

    pub fn set_idle_retention(&self, seconds: usize) {
        self.idle_seconds.store(seconds, Ordering::Release);
        self.notify_workers(|_| {});
    }

    pub fn set_memory_limit(&self, bytes: usize) {
        self.memory_limit
            .store(bytes.max(2 * 1024 * 1024), Ordering::Release);
        self.notify_workers(|_| {});
    }

    pub fn usage(&self) -> (u32, u32) {
        let workers = self.workers.lock().unwrap_or_else(|e| e.into_inner());
        workers
            .iter()
            .flatten()
            .fold((0, 0), |(active, warm), worker| {
                (
                    active + u32::from(worker.shared.active.load(Ordering::Acquire)),
                    warm + worker.shared.warm.load(Ordering::Acquire) as u32,
                )
            })
    }
}

#[allow(clippy::too_many_arguments)]
fn run_worker_loop(
    rx: mpsc::Receiver<WorkerCommand>,
    shared: Arc<WorkerShared>,
    memory_limit: Arc<AtomicUsize>,
    idle_seconds: Arc<AtomicUsize>,
    bytecode_cache_dir: Arc<Mutex<Option<std::path::PathBuf>>>,
    network: Arc<ExtensionNetworkBridge>,
    storage: Arc<ExtensionStorage>,
    tokio_handle: tokio::runtime::Handle,
) {
    let mut slots: HashMap<String, LoadedSlot> = HashMap::new();
    let mut applied_limit = 0;
    const MAX_WARM_CONTEXTS: usize = 4;

    loop {
        let idle = Duration::from_secs(idle_seconds.load(Ordering::Acquire) as u64);
        let command = match slots
            .values()
            .map(|slot| idle.saturating_sub(slot.last_used.elapsed()))
            .min()
        {
            Some(remaining) => rx.recv_timeout(remaining),
            None => rx.recv().map_err(|_| mpsc::RecvTimeoutError::Disconnected),
        };
        if matches!(command, Ok(WorkerCommand::Wake)) {
            shared.wake_pending.store(false, Ordering::Release);
        }
        let maintenance =
            std::mem::take(&mut *shared.maintenance.lock().unwrap_or_else(|e| e.into_inner()));
        if maintenance.clear_all {
            slots.clear();
        } else {
            slots.retain(|id, slot| {
                !maintenance.evict.contains(id)
                    && slot.last_used.elapsed()
                        < Duration::from_secs(idle_seconds.load(Ordering::Acquire) as u64)
            });
        }
        let limit = memory_limit.load(Ordering::Acquire);
        if limit != applied_limit {
            for slot in slots.values() {
                slot.runtime.set_memory_limit(limit);
            }
            applied_limit = limit;
        }
        shared.warm.store(slots.len(), Ordering::Release);
        match command {
            Ok(WorkerCommand::Call(call)) => {
                if call.cancel.load(Ordering::Acquire) || call.reply.is_closed() {
                    let _ = call.reply.send(Err(ExtensionError::Cancelled {
                        detail: "Extension task cancelled before execution".to_owned(),
                    }));
                    continue;
                }
                shared.active.store(true, Ordering::Release);
                let active = ActiveCall(&shared.active);
                let settings_hash = sha256_hex(call.settings_json.as_bytes());
                let ext_id = call.manifest.id.clone();
                let needs_init = slots.get(&ext_id).is_none_or(|s| {
                    s.version != call.manifest.version
                        || s.content_sha256 != call.manifest.sha256
                        || s.settings_hash != settings_hash
                });

                let init_started = Instant::now();
                if needs_init {
                    slots.remove(&ext_id);
                    if slots.len() >= MAX_WARM_CONTEXTS
                        && let Some(oldest_key) = slots
                            .iter()
                            .min_by_key(|(_, s)| s.last_used)
                            .map(|(k, _)| k.clone())
                    {
                        slots.remove(&oldest_key);
                    }
                    let bc_dir = bytecode_cache_dir
                        .lock()
                        .unwrap_or_else(|e| e.into_inner())
                        .clone();
                    match latency::with_worker(call.trace.clone(), || {
                        let _init = latency::span(Metric::ColdInit);
                        let blocked_fetch = call
                            .method
                            .is_empty()
                            .then(|| Arc::new(AtomicBool::new(false)));
                        OFFLINE_PREPARATION.set(blocked_fetch.clone());
                        let initialized = create_and_init_slot(
                            &call,
                            &settings_hash,
                            limit,
                            bc_dir.as_deref(),
                            &network,
                            &storage,
                            &tokio_handle,
                        );
                        OFFLINE_PREPARATION.set(None);
                        if blocked_fetch.is_some_and(|flag| flag.load(Ordering::Acquire)) {
                            return Err(ExtensionError::InitFailed {
                                detail: "Provider initialization requires network access"
                                    .to_owned(),
                            });
                        }
                        initialized
                    }) {
                        Ok(slot) => {
                            slots.insert(ext_id.clone(), slot);
                        }
                        Err(err) => {
                            shared.warm.store(slots.len(), Ordering::Release);
                            drop(active);
                            let _ = call.reply.send(Err(err));
                            continue;
                        }
                    }
                }

                let Some(slot) = slots.get_mut(&ext_id) else {
                    let _ = call.reply.send(Err(ExtensionError::InitFailed {
                        detail: "Extension context failed to initialize".to_owned(),
                    }));
                    continue;
                };
                slot.last_used = Instant::now();
                let result = latency::with_worker(call.trace.clone(), || {
                    if !needs_init {
                        latency::add(
                            Metric::WarmInit,
                            init_started.elapsed().as_micros().max(1) as u64,
                        );
                    }
                    if call.method.is_empty() {
                        return Ok(String::new());
                    }
                    execute_call_on_slot(
                        slot,
                        &call.manifest,
                        &call.settings_json,
                        &call.method,
                        &call.arg1_json,
                        &call.arg2_json,
                        call.deadline,
                        Arc::clone(&call.cancel),
                        &network,
                        &storage,
                        &tokio_handle,
                    )
                });
                let remove_slot = matches!(
                    result,
                    Err(ExtensionError::MemoryLimit { .. })
                        | Err(ExtensionError::Timeout { .. })
                        | Err(ExtensionError::InitFailed { .. })
                        | Err(ExtensionError::Cancelled { .. })
                );
                if remove_slot {
                    slots.remove(&ext_id);
                } else if let Some(slot) = slots.get_mut(&ext_id) {
                    slot.last_used = Instant::now();
                }
                shared.warm.store(slots.len(), Ordering::Release);
                drop(active);
                let _ = call.reply.send(result.map(|s| (s, !needs_init)));
            }
            Ok(WorkerCommand::Wake) | Err(mpsc::RecvTimeoutError::Timeout) => {}
            Err(mpsc::RecvTimeoutError::Disconnected) => break,
        }
    }
}

#[derive(Serialize, Deserialize)]
struct FetchErrPayload {
    code: String,
    message: String,
}

const BYTECODE_CACHE_MAGIC: &[u8; 8] = b"STILBC01";
const QUICKJS_NG_CACHE_TAG: &str = "rquickjs-0.15.0";
const MAX_BYTECODE_CACHE_BYTES: usize = 2 * 1024 * 1024;

pub fn bytecode_cache_key(ext_id: &str, version: &str, sha256: &str) -> String {
    sha256_hex(format!("{ext_id}\n{version}\n{sha256}\n{QUICKJS_NG_CACHE_TAG}").as_bytes())
}

pub fn bytecode_cache_path(dir: &std::path::Path, key: &str) -> std::path::PathBuf {
    dir.join(format!("{}.qjsbc", &key[..32.min(key.len())]))
}

fn read_verified_bytecode(path: &std::path::Path, key: &str) -> Option<Vec<u8>> {
    let raw = std::fs::read(path).ok()?;
    // Envelope: 8-byte magic + 64-byte hex key + 64-byte hex payload sha256 + payload
    let header_len = 8 + 64 + 64;
    if raw.len() <= header_len || raw.len() > MAX_BYTECODE_CACHE_BYTES {
        let _ = std::fs::remove_file(path);
        return None;
    }
    if &raw[..8] != BYTECODE_CACHE_MAGIC {
        let _ = std::fs::remove_file(path);
        return None;
    }
    let stored_key = std::str::from_utf8(&raw[8..72]).ok()?;
    let stored_hash = std::str::from_utf8(&raw[72..136]).ok()?;
    let payload = &raw[header_len..];
    if stored_key != key || sha256_hex(payload) != stored_hash {
        let _ = std::fs::remove_file(path);
        return None;
    }
    Some(payload.to_vec())
}

fn write_verified_bytecode(dir: &std::path::Path, key: &str, payload: &[u8]) {
    if payload.is_empty() || payload.len() + 136 > MAX_BYTECODE_CACHE_BYTES || key.len() != 64 {
        return;
    }
    if std::fs::create_dir_all(dir).is_err() {
        return;
    }
    let payload_hash = sha256_hex(payload);
    let mut envelope = Vec::with_capacity(136 + payload.len());
    envelope.extend_from_slice(BYTECODE_CACHE_MAGIC);
    envelope.extend_from_slice(key.as_bytes());
    envelope.extend_from_slice(payload_hash.as_bytes());
    envelope.extend_from_slice(payload);
    let target = bytecode_cache_path(dir, key);
    let tmp = target.with_extension("qjsbc.tmp");
    if std::fs::write(&tmp, &envelope).is_ok() {
        let _ = std::fs::rename(&tmp, &target);
    } else {
        let _ = std::fs::remove_file(&tmp);
    }
}

#[allow(clippy::too_many_arguments)]
fn create_and_init_slot(
    call: &WorkerCall,
    settings_hash: &str,
    memory_limit: usize,
    bytecode_cache_dir: Option<&std::path::Path>,
    network: &Arc<ExtensionNetworkBridge>,
    storage: &Arc<ExtensionStorage>,
    tokio_handle: &tokio::runtime::Handle,
) -> Result<LoadedSlot, ExtensionError> {
    let context_span = latency::span(Metric::ContextCreation);
    let runtime = Runtime::new().map_err(|e| ExtensionError::InitFailed {
        detail: format!("Failed creating QuickJS runtime: {e}"),
    })?;
    runtime.set_memory_limit(memory_limit);
    runtime.set_max_stack_size(DEFAULT_STACK_LIMIT_BYTES);

    let interrupt_state = Arc::new(InterruptState::new());
    interrupt_state.arm(call.deadline, Arc::clone(&call.cancel));
    let int_ref = Arc::clone(&interrupt_state);
    runtime.set_interrupt_handler(Some(Box::new(move || int_ref.should_interrupt())));

    let context = Context::full(&runtime).map_err(|e| ExtensionError::InitFailed {
        detail: format!("Failed creating QuickJS context: {e}"),
    })?;

    drop(context_span);
    let slot = LoadedSlot {
        runtime,
        context,
        version: call.manifest.version.clone(),
        content_sha256: call.manifest.sha256.clone(),
        settings_hash: settings_hash.to_owned(),
        last_used: Instant::now(),
        interrupt_state,
    };

    let (ev_tx, ev_rx) = mpsc::channel::<RuntimeEvent>();
    let pending_events = PendingHostEvents::new(ev_tx);
    let pending_count = Arc::new(std::sync::atomic::AtomicUsize::new(0));

    let module_span = latency::span(Metric::ModuleEvaluation);
    let init_res = slot.context.with(|ctx| -> Result<(), ExtensionError> {
        let globals = ctx.globals();
        install_host_bridge(
            &ctx,
            &globals,
            &call.manifest,
            &call.settings_json,
            network,
            storage,
            tokio_handle,
            &pending_events,
            &pending_count,
            &call.cancel,
        )?;
        ctx.eval::<(), _>(TRUSTED_BOOTSTRAP_JS)
            .map_err(|e| classify_qjs_error(&ctx, e, &slot.interrupt_state, true))?;

        // Load extension as an ES module (preferred) using verified bytecode cache when available.
        let mod_name = format!("{}.mjs", call.manifest.id);
        let bc_key = bytecode_cache_key(&call.manifest.id, &call.manifest.version, &call.manifest.sha256);
        let bc_path = bytecode_cache_dir.map(|dir| bytecode_cache_path(dir, &bc_key));
        let cached_module = bc_path
            .as_deref()
            .and_then(|path| read_verified_bytecode(path, &bc_key))
            .and_then(|bytes| {
                // SAFETY: `bytes` passed magic, key, and SHA-256 verification and matches `QUICKJS_NG_CACHE_TAG`.
                match unsafe { Module::load(ctx.clone(), &bytes) } {
                    Ok(m) => {
                        latency::add(Metric::ModuleCacheHit, 1);
                        Some(m)
                    }
                    Err(_) => {
                        if let Some(path) = bc_path.as_deref() {
                            let _ = std::fs::remove_file(path);
                        }
                        None
                    }
                }
            });
        let module = match cached_module {
            Some(m) => m,
            None => {
                latency::add(Metric::ModuleCacheMiss, 1);
                let compiled = Module::declare(ctx.clone(), mod_name, call.script.as_bytes())
                    .map_err(|e| classify_qjs_error(&ctx, e, &slot.interrupt_state, true))?;
                if let Some(dir) = bytecode_cache_dir
                    && let Ok(bytes) = compiled.write(rquickjs::module::WriteOptions::default())
                {
                    write_verified_bytecode(dir, &bc_key, &bytes);
                }
                compiled
            }
        };
        let (module, eval_promise) = module
            .eval()
            .map_err(|e| classify_qjs_error(&ctx, e, &slot.interrupt_state, true))?;
        let ns: Object = module
            .namespace()
            .map_err(|e| classify_qjs_error(&ctx, e, &slot.interrupt_state, true))?;
        let ext_obj: rquickjs::Value = if let Ok(def) = ns.get::<_, rquickjs::Value>("default")
            && !def.is_undefined()
            && !def.is_null()
        {
            def
        } else {
            ns.into_value()
        };
        globals
            .set("__extension", ext_obj)
            .map_err(|e| classify_qjs_error(&ctx, e, &slot.interrupt_state, true))?;
        let _ = eval_promise;
        Ok(())
    });
    init_res?;

    // Drain any module top-level promises & call initialize(context) if present.
    drive_event_loop(
        &slot,
        &ev_rx,
        &pending_count,
        call.deadline,
        &call.cancel,
        None,
    )?;

    drop(module_span);
    let has_init = slot.context.with(|ctx| {
        let ext: Result<Object, _> = ctx.globals().get("__extension");
        ext.ok()
            .and_then(|o| o.get::<_, Function>("initialize").ok())
            .is_some()
    });
    if has_init {
        let _span = latency::span(Metric::ProviderInitialize);
        let init_ctx = serde_json::json!({
            "sdkVersion": STILL_SDK_VERSION,
            "extensionId": call.manifest.id,
            "extensionVersion": call.manifest.version,
            "settings": serde_json::from_str::<serde_json::Value>(&call.settings_json).unwrap_or(serde_json::json!({})),
        });
        let _ = execute_call_on_slot(
            &slot,
            &call.manifest,
            &call.settings_json,
            "initialize",
            &init_ctx.to_string(),
            "",
            call.deadline,
            Arc::clone(&call.cancel),
            network,
            storage,
            tokio_handle,
        )?;
    }

    Ok(slot)
}

#[allow(clippy::too_many_arguments)]
fn execute_call_on_slot(
    slot: &LoadedSlot,
    manifest: &ExtensionManifest,
    settings_json: &str,
    method: &str,
    arg1_json: &str,
    arg2_json: &str,
    deadline: Instant,
    cancel: Arc<AtomicBool>,
    network: &Arc<ExtensionNetworkBridge>,
    storage: &Arc<ExtensionStorage>,
    tokio_handle: &tokio::runtime::Handle,
) -> Result<String, ExtensionError> {
    slot.interrupt_state.arm(deadline, Arc::clone(&cancel));
    let (ev_tx, ev_rx) = mpsc::channel::<RuntimeEvent>();
    let pending_events = PendingHostEvents::new(ev_tx);
    let pending_count = Arc::new(std::sync::atomic::AtomicUsize::new(0));

    let call_res = slot.context.with(|ctx| -> Result<String, ExtensionError> {
        // Re-bind live host callbacks scoped to this invocation's event channel and cancel token.
        let globals = ctx.globals();
        install_fetch_and_timer_rebind(
            &ctx,
            &globals,
            manifest,
            settings_json,
            network,
            storage,
            tokio_handle,
            &pending_events,
            &pending_count,
            &cancel,
        )?;
        let invoke: Function = globals
            .get("__invoke")
            .map_err(|e| classify_qjs_error(&ctx, e, &slot.interrupt_state, false))?;
        let promise: rquickjs::Promise = invoke
            .call((method, arg1_json, arg2_json))
            .map_err(|e| classify_qjs_error(&ctx, e, &slot.interrupt_state, false))?;
        globals
            .set("__active_promise", promise)
            .map_err(|e| classify_qjs_error(&ctx, e, &slot.interrupt_state, false))?;
        globals
            .set("__active_done", false)
            .map_err(|e| classify_qjs_error(&ctx, e, &slot.interrupt_state, false))?;
        globals
            .set("__active_ok", false)
            .map_err(|e| classify_qjs_error(&ctx, e, &slot.interrupt_state, false))?;
        globals
            .set("__active_val", "")
            .map_err(|e| classify_qjs_error(&ctx, e, &slot.interrupt_state, false))?;
        ctx.eval::<(), _>(
            "globalThis.__active_promise.then(\
              v => { globalThis.__active_val = String(v); globalThis.__active_ok = true; globalThis.__active_done = true; },\
              e => { globalThis.__active_val = (e && e.code ? e.code + '::' : '') + String(e && e.message ? e.message : e); globalThis.__active_ok = false; globalThis.__active_done = true; }\
            );",
        )
        .map_err(|e| classify_qjs_error(&ctx, e, &slot.interrupt_state, false))?;
        Ok(String::new())
    });
    call_res?;

    drive_event_loop(
        slot,
        &ev_rx,
        &pending_count,
        deadline,
        &cancel,
        Some("__active_done"),
    )?;

    slot.context.with(|ctx| {
        let globals = ctx.globals();
        let done: bool = globals.get("__active_done").unwrap_or(false);
        if !done {
            return Err(ExtensionError::Timeout {
                detail: format!("Extension call '{method}' did not settle before deadline"),
            });
        }
        let ok: bool = globals.get("__active_ok").unwrap_or(false);
        let val: String = globals.get("__active_val").unwrap_or_default();
        let _ = globals.remove("__active_promise");
        if ok {
            Ok(val)
        } else if let Some((code, msg)) = val.split_once("::") {
            Err(match code {
                "PermissionViolation" => ExtensionError::PermissionViolation {
                    detail: msg.to_owned(),
                },
                "RateLimited" => ExtensionError::RateLimited {
                    detail: msg.to_owned(),
                },
                "NetworkTimeout" => ExtensionError::NetworkTimeout {
                    detail: msg.to_owned(),
                },
                "ProviderUnavailable" => ExtensionError::ProviderUnavailable {
                    detail: msg.to_owned(),
                },
                _ => ExtensionError::ProviderUnavailable { detail: val },
            })
        } else {
            Err(ExtensionError::ProviderUnavailable { detail: val })
        }
    })
}

fn drive_event_loop(
    slot: &LoadedSlot,
    ev_rx: &mpsc::Receiver<RuntimeEvent>,
    pending_count: &Arc<std::sync::atomic::AtomicUsize>,
    deadline: Instant,
    cancel: &Arc<AtomicBool>,
    done_global: Option<&str>,
) -> Result<(), ExtensionError> {
    loop {
        if cancel.load(Ordering::Acquire) {
            return Err(ExtensionError::Cancelled {
                detail: "Extension execution cancelled".to_owned(),
            });
        }
        if Instant::now() >= deadline {
            return Err(ExtensionError::Timeout {
                detail: "Extension execution timed out".to_owned(),
            });
        }

        while slot.runtime.is_job_pending() {
            let drain_res = slot.context.with(|ctx| {
                ctx.drain_jobs().map_err(|err| {
                    if slot.interrupt_state.cancelled.load(Ordering::Acquire) {
                        ExtensionError::Cancelled {
                            detail: "Extension execution cancelled".to_owned(),
                        }
                    } else if slot.interrupt_state.out_of_time.load(Ordering::Acquire) {
                        ExtensionError::Timeout {
                            detail: "Extension exceeded execution deadline".to_owned(),
                        }
                    } else {
                        let detail = format!("{err:?}");
                        if detail.to_ascii_lowercase().contains("out of memory") {
                            ExtensionError::MemoryLimit {
                                detail: "Extension exceeded runtime memory limit".to_owned(),
                            }
                        } else {
                            ExtensionError::ProviderUnavailable { detail }
                        }
                    }
                })
            });
            drain_res?;
            if cancel.load(Ordering::Acquire) {
                return Err(ExtensionError::Cancelled {
                    detail: "Extension execution cancelled".to_owned(),
                });
            }
            if Instant::now() >= deadline {
                return Err(ExtensionError::Timeout {
                    detail: "Extension execution timed out".to_owned(),
                });
            }
        }

        if let Some(name) = done_global
            && slot
                .context
                .with(|ctx| ctx.globals().get::<_, bool>(name).unwrap_or(false))
        {
            return Ok(());
        }

        let in_flight = pending_count.load(Ordering::Acquire);
        if in_flight == 0 && !slot.runtime.is_job_pending() {
            return Ok(());
        }

        let remaining = deadline.saturating_duration_since(Instant::now());
        let wait = remaining.min(Duration::from_millis(25));
        match ev_rx.recv_timeout(wait) {
            Ok(ev) => {
                pending_count.fetch_sub(1, Ordering::AcqRel);
                slot.context.with(|ctx| -> Result<(), ExtensionError> {
                    match ev.kind {
                        RuntimeEventKind::FetchDone { id, result } => {
                            let resolve_fn: Function =
                                ctx.globals().get("__resolveFetch").map_err(|e| {
                                    classify_qjs_error(&ctx, e, &slot.interrupt_state, false)
                                })?;
                            match result {
                                Ok(resp) => {
                                    let json = serde_json::to_string(&resp).unwrap_or_default();
                                    let _: () = resolve_fn.call((id, true, json)).map_err(|e| {
                                        classify_qjs_error(&ctx, e, &slot.interrupt_state, false)
                                    })?;
                                }
                                Err(err) => {
                                    let code = match err {
                                        ExtensionError::PermissionViolation { .. } => {
                                            "PermissionViolation"
                                        }
                                        ExtensionError::RateLimited { .. } => "RateLimited",
                                        ExtensionError::NetworkTimeout { .. } => "NetworkTimeout",
                                        _ => "ProviderUnavailable",
                                    };
                                    let json = serde_json::to_string(&FetchErrPayload {
                                        code: code.to_owned(),
                                        message: err.to_string(),
                                    })
                                    .unwrap_or_default();
                                    let _: () =
                                        resolve_fn.call((id, false, json)).map_err(|e| {
                                            classify_qjs_error(
                                                &ctx,
                                                e,
                                                &slot.interrupt_state,
                                                false,
                                            )
                                        })?;
                                }
                            }
                        }
                        RuntimeEventKind::TimerFired { id } => {
                            let timer_fn: Function =
                                ctx.globals().get("__fireTimer").map_err(|e| {
                                    classify_qjs_error(&ctx, e, &slot.interrupt_state, false)
                                })?;
                            let _: () = timer_fn.call((id,)).map_err(|e| {
                                classify_qjs_error(&ctx, e, &slot.interrupt_state, false)
                            })?;
                        }
                    }
                    Ok(())
                })?;
            }
            Err(mpsc::RecvTimeoutError::Timeout) => continue,
            Err(mpsc::RecvTimeoutError::Disconnected) => return Ok(()),
        }
    }
}

#[allow(clippy::too_many_arguments)]
fn install_host_bridge<'js>(
    ctx: &rquickjs::Ctx<'js>,
    globals: &Object<'js>,
    manifest: &ExtensionManifest,
    settings_json: &str,
    network: &Arc<ExtensionNetworkBridge>,
    storage: &Arc<ExtensionStorage>,
    tokio_handle: &tokio::runtime::Handle,
    pending_events: &PendingHostEvents,
    pending_count: &Arc<std::sync::atomic::AtomicUsize>,
    cancel: &Arc<AtomicBool>,
) -> Result<(), ExtensionError> {
    let host = Object::new(ctx.clone()).map_err(|e| ExtensionError::InitFailed {
        detail: format!("Host object creation failed: {e}"),
    })?;
    let sdk = STILL_SDK_VERSION.to_owned();
    host.set(
        "sdkVersion",
        Function::new(ctx.clone(), move || sdk.clone()),
    )
    .map_err(|e| ExtensionError::InitFailed {
        detail: e.to_string(),
    })?;
    let cfg = settings_json.to_owned();
    host.set(
        "settingsJson",
        Function::new(ctx.clone(), move || cfg.clone()),
    )
    .map_err(|e| ExtensionError::InitFailed {
        detail: e.to_string(),
    })?;
    host.set(
        "sha256",
        Function::new(ctx.clone(), |s: String| sha256_hex(s.as_bytes())),
    )
    .map_err(|e| ExtensionError::InitFailed {
        detail: e.to_string(),
    })?;
    host.set(
        "b64Encode",
        Function::new(ctx.clone(), |s: String| BASE64.encode(s.as_bytes())),
    )
    .map_err(|e| ExtensionError::InitFailed {
        detail: e.to_string(),
    })?;
    host.set(
        "b64Decode",
        Function::new(ctx.clone(), |s: String| {
            BASE64
                .decode(s.trim())
                .ok()
                .and_then(|b| String::from_utf8(b).ok())
                .unwrap_or_default()
        }),
    )
    .map_err(|e| ExtensionError::InitFailed {
        detail: e.to_string(),
    })?;
    host.set(
        "log",
        Function::new(ctx.clone(), |_level: String, msg: String| {
            let _clean = sanitize_log_message(&msg);
            // Structured redacted logging sink; never logs raw playback tokens.
        }),
    )
    .map_err(|e| ExtensionError::InitFailed {
        detail: e.to_string(),
    })?;

    let ext_id = manifest.id.clone();
    let st_get = Arc::clone(storage);
    host.set(
        "storageGet",
        Function::new(ctx.clone(), move |key: String| st_get.get(&ext_id, &key)),
    )
    .map_err(|e| ExtensionError::InitFailed {
        detail: e.to_string(),
    })?;

    let ext_id = manifest.id.clone();
    let st_set = Arc::clone(storage);
    host.set(
        "storageSet",
        Function::new(ctx.clone(), move |key: String, value: String| {
            st_set.set(&ext_id, &key, &value)
        }),
    )
    .map_err(|e| ExtensionError::InitFailed {
        detail: e.to_string(),
    })?;

    let ext_id = manifest.id.clone();
    let st_rm = Arc::clone(storage);
    host.set(
        "storageRemove",
        Function::new(ctx.clone(), move |key: String| st_rm.remove(&ext_id, &key)),
    )
    .map_err(|e| ExtensionError::InitFailed {
        detail: e.to_string(),
    })?;

    host.set(
        "matchAnime",
        Function::new(ctx.clone(), move |query_json: String, candidates_json: String| {
            let Ok(query) = serde_json::from_str::<crate::extensions::types::AnimeQuery>(&query_json)
            else {
                return String::new();
            };
            let Ok(candidates) =
                serde_json::from_str::<Vec<crate::extensions::types::AnimeMatch>>(&candidates_json)
            else {
                return String::new();
            };
            let mut best: Option<(f64, crate::extensions::types::AnimeMatch)> = None;
            for mut candidate in candidates {
                let scored = crate::extensions::matching::evaluate_candidate(&query, &candidate);
                if matches!(
                    scored.confidence,
                    crate::extensions::types::MatchConfidence::Verified
                        | crate::extensions::types::MatchConfidence::High
                        | crate::extensions::types::MatchConfidence::Medium
                ) && best.as_ref().is_none_or(|(s, _)| scored.score > *s)
                {
                    candidate.confidence = Some(scored.confidence);
                    if candidate.anilist_id.is_none() {
                        candidate.anilist_id = query.anilist_id;
                    }
                    best = Some((scored.score, candidate));
                }
            }
            best.and_then(|(_, m)| serde_json::to_string(&m).ok())
                .unwrap_or_default()
        }),
    )
    .map_err(|e| ExtensionError::InitFailed {
        detail: e.to_string(),
    })?;

    attach_fetch_and_timer_fns(
        ctx,
        &host,
        manifest,
        network,
        tokio_handle,
        pending_events,
        pending_count,
        cancel,
    )?;

    globals
        .set("__host", host)
        .map_err(|e| ExtensionError::InitFailed {
            detail: e.to_string(),
        })?;
    Ok(())
}

#[allow(clippy::too_many_arguments)]
fn install_fetch_and_timer_rebind<'js>(
    ctx: &rquickjs::Ctx<'js>,
    globals: &Object<'js>,
    manifest: &ExtensionManifest,
    _settings_json: &str,
    network: &Arc<ExtensionNetworkBridge>,
    _storage: &Arc<ExtensionStorage>,
    tokio_handle: &tokio::runtime::Handle,
    pending_events: &PendingHostEvents,
    pending_count: &Arc<std::sync::atomic::AtomicUsize>,
    cancel: &Arc<AtomicBool>,
) -> Result<(), ExtensionError> {
    let rebind = Object::new(ctx.clone()).map_err(|e| ExtensionError::InitFailed {
        detail: e.to_string(),
    })?;
    attach_fetch_and_timer_fns(
        ctx,
        &rebind,
        manifest,
        network,
        tokio_handle,
        pending_events,
        pending_count,
        cancel,
    )?;
    // Rewire active fetch & timer dispatch closures cleanly onto this call's event channel.
    globals
        .set("__rebind", rebind)
        .map_err(|e| ExtensionError::InitFailed {
            detail: e.to_string(),
        })?;
    ctx.eval::<(), _>(
        "(function(){\
          const r = globalThis.__rebind; delete globalThis.__rebind;\
          globalThis.__clearHostEvents();\
          globalThis.__activeFetchFn = r.startFetch;\
          globalThis.__activeTimerFn = r.scheduleTimer;\
        })();",
    )
    .map_err(|e| ExtensionError::InitFailed {
        detail: e.to_string(),
    })?;
    Ok(())
}

#[allow(clippy::too_many_arguments)]
fn attach_fetch_and_timer_fns<'js>(
    ctx: &rquickjs::Ctx<'js>,
    target: &Object<'js>,
    manifest: &ExtensionManifest,
    network: &Arc<ExtensionNetworkBridge>,
    tokio_handle: &tokio::runtime::Handle,
    pending_events: &PendingHostEvents,
    pending_count: &Arc<std::sync::atomic::AtomicUsize>,
    cancel: &Arc<AtomicBool>,
) -> Result<(), ExtensionError> {
    let net = Arc::clone(network);
    let handle = tokio_handle.clone();
    let tx = pending_events.tx.clone();
    let pcount = Arc::clone(pending_count);
    let provider_id = manifest.id.clone();
    let perms = manifest.network_permissions.clone();
    let cancel_f = Arc::clone(cancel);
    let fetch_tasks = Arc::clone(&pending_events.tasks);
    let trace = latency::current();
    let offline_preparation = OFFLINE_PREPARATION.with(|flag| flag.borrow().clone());

    target
        .set(
            "startFetch",
            Function::new(ctx.clone(), move |id: u32, req_json: String| {
                if let Some(blocked) = &offline_preparation {
                    blocked.store(true, Ordering::Release);
                    return false;
                }
                let net = Arc::clone(&net);
                let tx = tx.clone();
                if pcount.load(Ordering::Acquire) >= MAX_HOST_EVENTS {
                    return false;
                }
                let provider_id = provider_id.clone();
                let perms = perms.clone();
                let cancel_f = Arc::clone(&cancel_f);
                pcount.fetch_add(1, Ordering::AcqRel);
                let task = handle.spawn(latency::with_network(trace.clone(), async move {
                    let result = if cancel_f.load(Ordering::Acquire) {
                        Err(ExtensionError::Cancelled {
                            detail: "Fetch cancelled".to_owned(),
                        })
                    } else {
                        match serde_json::from_str::<HttpRequest>(&req_json) {
                            Ok(req) => net.fetch(&provider_id, &perms, req).await,
                            Err(_) => Err(ExtensionError::PermissionViolation {
                                detail: "Malformed fetch request object".to_owned(),
                            }),
                        }
                    };
                    let _ = tx.send(RuntimeEvent {
                        kind: RuntimeEventKind::FetchDone { id, result },
                    });
                }));
                track_host_task(&fetch_tasks, task);
                true
            }),
        )
        .map_err(|e| ExtensionError::InitFailed {
            detail: e.to_string(),
        })?;

    let handle_t = tokio_handle.clone();
    let tx_t = pending_events.tx.clone();
    let pcount_t = Arc::clone(pending_count);
    let cancel_t = Arc::clone(cancel);
    let timer_tasks = Arc::clone(&pending_events.tasks);
    target
        .set(
            "scheduleTimer",
            Function::new(ctx.clone(), move |id: u32, ms: f64| {
                let tx = tx_t.clone();
                if pcount_t.load(Ordering::Acquire) >= MAX_HOST_EVENTS {
                    return false;
                }
                let cancel_t = Arc::clone(&cancel_t);
                let delay = Duration::from_millis(ms.clamp(0.0, 10_000.0) as u64);
                pcount_t.fetch_add(1, Ordering::AcqRel);
                let task = handle_t.spawn(async move {
                    tokio::time::sleep(delay).await;
                    if !cancel_t.load(Ordering::Acquire) {
                        let _ = tx.send(RuntimeEvent {
                            kind: RuntimeEventKind::TimerFired { id },
                        });
                    }
                });
                track_host_task(&timer_tasks, task);
                true
            }),
        )
        .map_err(|e| ExtensionError::InitFailed {
            detail: e.to_string(),
        })?;
    Ok(())
}

fn classify_qjs_error(
    ctx: &rquickjs::Ctx<'_>,
    err: rquickjs::Error,
    interrupt: &InterruptState,
    is_init: bool,
) -> ExtensionError {
    if interrupt.cancelled.load(Ordering::Acquire) {
        return ExtensionError::Cancelled {
            detail: "Extension execution cancelled".to_owned(),
        };
    }
    if interrupt.out_of_time.load(Ordering::Acquire) {
        return ExtensionError::Timeout {
            detail: "Extension exceeded execution deadline".to_owned(),
        };
    }
    let detail = if matches!(err, rquickjs::Error::Exception) {
        let caught = ctx.catch();
        caught
            .as_exception()
            .and_then(|e| e.message())
            .unwrap_or_else(|| format!("{caught:?}"))
    } else {
        err.to_string()
    };
    if detail.to_ascii_lowercase().contains("out of memory") {
        return ExtensionError::MemoryLimit {
            detail: "Extension exceeded runtime memory limit".to_owned(),
        };
    }
    if is_init {
        ExtensionError::InitFailed { detail }
    } else {
        ExtensionError::ProviderUnavailable { detail }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn bytecode_cache_validates_envelope_and_removes_corrupt_entries() {
        let dir = std::env::temp_dir().join(format!("still-bc-test-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let key = bytecode_cache_key("still.demo", "1.0.0", &"a".repeat(64));
        let other_key = bytecode_cache_key("still.demo", "1.0.1", &"a".repeat(64));
        assert_ne!(key, other_key);

        let payload = b"fake-bytecode-payload-bytes";
        write_verified_bytecode(&dir, &key, payload);
        let path = bytecode_cache_path(&dir, &key);
        assert!(path.exists());
        assert_eq!(read_verified_bytecode(&path, &key).as_deref(), Some(payload.as_slice()));

        // Wrong key should reject and delete the file.
        assert!(read_verified_bytecode(&path, &other_key).is_none());
        assert!(!path.exists());

        // Corrupt bytes should reject and delete the file.
        write_verified_bytecode(&dir, &key, payload);
        let mut raw = std::fs::read(&path).unwrap();
        let last = raw.len() - 1;
        raw[last] ^= 0xFF;
        std::fs::write(&path, raw).unwrap();
        assert!(read_verified_bytecode(&path, &key).is_none());
        assert!(!path.exists());

        let _ = std::fs::remove_dir_all(&dir);
    }
}
