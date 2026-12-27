# STILL Extension System Architecture

**Date:** 2026-12-27  
**Branch:** `agy/extension-system`  
**Base:** `main` @ `59c8e23`  
**SDK Version:** `1.0.0`

---

## 1. Inspected Upstream Repositories & Revisions

All reference repositories were cloned read-only outside this repository. No GPL code was copied; all STILL code is implemented independently.

| Repository | Branch / Revision | License | Inspected Files | Key Takeaways Adopted |
| --- | --- | --- | --- | --- |
| **Zangetsu** (`Spyou/Zangetsu`) | `main` @ `90a942c1589f87cf01ae8f05a3bf19ead6183f81` | MIT | `lib/core/provider/js_engine.dart`, `lib/core/provider/js_call_scheduler.dart`, `lib/core/provider/provider_manager.dart`, `lib/core/repository/source_repository.dart`, `lib/core/zmode/playback_resolver.dart` | Device-adaptive worker pool (`1` low-RAM / `2` mid-range / `3` high-RAM); single-threaded ownership per JS engine; two-lane priority scheduler with fairness guard and caller-abandonment checks; progressive playback resolution; separate winner/mapping/episode/short-lived-stream caches; honest failure outcomes instead of "episode missing"; per-host cooldown. |
| **Nuvio Mobile CMP** (`NuvioMedia/NuvioMobile`) | `cmp-rewrite` @ `c6079736356ff3294dc3fb44216215f82eada23d` | GPL-3.0 | `PluginRuntime.kt`, `PluginRuntime.android.kt`, `JsRuntime.kt`, `PluginManifestParser.kt`, `PluginRepository.kt` | Background-priority worker threads; lightweight JS host bridge (`fetch`, `crypto`, `url`, scoped storage); cached trusted bootstrap compilation; strict manifest field validation. *(Rejected: 10-plugin concurrency cap — too aggressive for low/mid-range Android devices.)* |
| **Aniyomi** (`aniyomiorg/aniyomi`) | `main` @ `97414446b8a95994c72dd33c41c971a89d4d25b8` | Apache-2.0 | `AnimeExtensionLoader.kt`, `AnimeExtensionManager.kt`, `AndroidAnimeSourceManager.kt`, `NetworkHelper.kt` | Explicit trust model; publisher identity & signature verification; downgrade protection & signature pinning on updates; app-private read-only extension storage; SDK/lib compatibility version gating; isolated lifecycle state flows. *(Out of scope for v1: APK/DEX extension loading.)* |
| **CloudStream** (`recloudstream/cloudstream`) | `master` @ `dce18a3020423a996d538016a019fe54de27a2f2` | GPL-3.0 | `PluginManager.kt`, `RepositoryManager.kt`, `MainAPI.kt` | Flexible provider contract separating search/load/loadLinks; progressive stream & subtitle delivery; repository index refresh & offline resilience; short TTL link caching. *(Out of scope for v1: DEX plugin loading.)* |
| **mewtwo-repo** (`frmewtwo/mewtwo-repo`) | `main` @ `5b77183a0da63a913e5869e908a6c78fc4fe1c8c` | MIT | `index.json`, `docs/ARCHITECTURE.md`, `providers/anikoto.js` | Self-contained manifest + `providers/*.js` layout; setting descriptor schema (`text`, `bool`, `enum`, `multiEnum`); exact `getInfo()` vs manifest cross-check. |

---

## 2. Runtime Selection: QuickJS-NG via `rquickjs`

- **Selected:** `rquickjs = "=0.15.0"` (pure-Rust ergonomic bindings over QuickJS-NG via `rquickjs-sys`, requiring only `cc` with pregenerated bindings for host and Android NDK ABIs, `rust_version = 1.87` compatible with our toolchain).
- **Features:** `std`, `loader`, `array-buffer` (minimal footprint; NO `dyn-load`, NO `dump-*`, NO `parallel` locks).
- **Execution Model:** Each worker slot owns a dedicated OS thread running one single-threaded QuickJS `Runtime`. Calls never share a `Runtime` across threads concurrently. Async `fetch()` calls are handed off to STILL's Rust `network_bridge` on Tokio without blocking the QuickJS event loop, and resumed via pending promise jobs.
- **No Untrusted Bytecode Persistence:** Only the trusted internal bootstrap script is evaluated in-memory per runtime. Downloaded extension JavaScript is always parsed and validated from UTF-8 source after SHA-256 and optional Ed25519 signature checks.
- **No Node.js, Python, V8, or WebView.**

---

## 3. Security & Trust Boundary

1. **Explicit Repository Trust:** Adding a repository records its explicit trust state (`Trusted`, `Unverified`, `Revoked`). Extensions from untrusted repositories cannot execute until explicitly trusted by the user.
2. **Integrity & Publisher Signatures:** Every extension manifest specifies a `sha256` checksum of the entry script (mandatory). Optional Ed25519 `signature` + `publisherKey` pins publisher identity across updates; signature mismatch or downgrade is rejected.
3. **Network Permission Enforcement:** Manifests declare allowed `networkPermissions.domains` (exact host or `*.example.com` wildcard). **Every HTTP request AND every redirect hop** (up to 5 hops, manual redirect policy) is validated against HTTPS-only policy, declared domain allowlist, and private/loopback/link-local IP blocking (SSRF guard).
4. **Sanitized Sandbox:** No `fs`, `os`, `std`, `process`, `require`, JNI, shell, native library loading, credentials, or app database access. Only `globalThis.__still` (`fetch`, `crypto`, `storage` scoped to extension ID, `settings`, redacted `console`, bounded timers).
5. **Resource Limits:**
   - Memory limit per runtime: default `16 MiB` (configurable, lowered under memory pressure).
   - Stack limit: `512 KiB`.
   - Interrupt handler: checks cancellation flag + wall-clock execution deadline (`20s` default) to terminate infinite loops cleanly.
   - Response body cap: default `2 MiB` per HTTP fetch.
   - Scoped extension storage cap: `256 KiB` per extension.
6. **Threat-Model Note on QuickJS Isolation:** A QuickJS `Context` is **not** a complete OS-level security boundary against malicious native-level exploits (e.g., potential C engine bugs or side channels). For v1, STILL gates execution behind explicit repository trust + SHA-256/Ed25519 verification + strict capability allowlists. Before enabling arbitrary untrusted third-party extensions by default in a future release, evaluate Android `android:isolatedProcess="true"` service execution over Binder/AIDL for the JS host process.

---

## 4. Adaptive Worker Pool & Priority Scheduler

- **Low-RAM (< 3.2 GB RAM or < 4 cores):** `1` active JS worker.
- **Mid-range (< 5.5 GB RAM or < 6 cores):** `2` active JS workers.
- **High-RAM (>= 5.5 GB RAM and >= 6 cores):** up to `3` active JS workers initially.
- **Active Playback Throttling:** While video is actively playing, nonessential concurrency drops to `1` and `Low` priority tasks (next-episode prefetch, cache/repo refresh) pause.
- **Memory & Thermal Pressure:** `onTrimMemory` / thermal hooks evict idle warm runtimes and tighten per-runtime memory caps.
- **4 Priority Lanes:**
  1. `Critical`: user-selected episode resolution, manual playback retry, expired active-stream recovery.
  2. `High`: visible Details episode availability, explicit provider selection.
  3. `Normal`: user-requested source discovery, repository management.
  4. `Low`: next-episode prefetch, cache refresh, background repo refresh.
- **Fairness & Cancellation:** Every 4th dispatch promotes a waiting lower-priority item when not in playback throttle mode. Bounded queue enforces backpressure (`QueueFull`) rather than unbounded memory growth. Every queued task carries a cancellation token so obsolete sweeps drop before occupying a worker.

---

## 5. Networking & Cache Isolation

- **Reuses `native/src/network.rs`:** Persistent Reqwest client, TLS (`rustls-tls-webpki-roots`), connection reuse, existing AniList/TMDB/AniKoto budgets remain completely separate.
- **Extension Semaphore Isolation:** Extensions share a bounded extension-specific HTTP semaphore (`4` global, `2` per host) so extension traffic cannot starve AniList, TMDB, or active media playback.
- **Features:** Per-provider sliding-window request budget + Retry-After cooldown, in-flight GET request deduplication/coalescing, conditional HTTP caching (`ETag` / `If-None-Match` / `Last-Modified`), bounded exponential backoff on transient 5xx/connect errors, manual redirect validation, provider health tracker (`Healthy`, `Degraded`, `Cooldown`, `Broken`).
- **Separate Caches:**
  - `manifests` (disk + memory)
  - `scripts` (app-private storage, atomic install + rollback backup)
  - `mappings` (anime → provider match, invalidated on extension update/settings change)
  - `episodes` (TTL-bounded, invalidated on update/settings change)
  - `winner` (last successful provider per anime + audio preference)
  - `streams` (short-lived memory-only cache; **never** persists signed/expiring media URLs to disk)
- **Transient failures are never cached as permanent unavailability.**

---

## 6. AniKoto Boundary & Pure Native Playback

- AniList remains the sole metadata/discovery source; TMDB remains optional artwork enhancement.
- Extensions return validated native media sources only (`HLS`, `DASH`, `MP4`) with permitted scoped headers and external subtitle tracks. HTML embeds, iframes, WebView playback, and `javascript:`/`data:` URLs are strictly rejected.
- Both **Media3 ExoPlayer** and **native `libmpv`** consume validated extension sources directly (preserving hardware decoding, tracks, subtitles, quality, wavy seekbar, seeking, speed, aspect ratios, auto-next, resume, and engine switching).
- **AniKoto Status:** As documented in [`UPSTREAM_RESEARCH.md`](UPSTREAM_RESEARCH.md), `https://anikotoapi.site/` provides catalog & episode metadata (`id`, `ani_id`, `number`, `title`, `is_sub`, `is_dub`) but returns only HTML `embed_url` links (`megaplay.buzz`/AES-CBC decryption in `mewtwo-repo/providers/anikoto.js`), which violates STILL's native-only playback policy. STILL preserves `native/src/anikoto.rs` as a compatibility adapter for catalog availability and honestly reports `EmbedOnlyBlocked` unless a permitted direct native stream contract is supplied. The extension ecosystem itself is verified end-to-end with a deterministic test extension and authorized test media.

---

## 7. Baseline Measurements (`main` @ `59c8e23`)

Measured in AGY Cloud (x86_64 Linux, 4 vCPU, 15 GiB RAM, Rust 1.100.0):
- `cargo test --locked`: **25 passed, 0 failed** in `0.42s` test execution (`33.86s` clean compile).
- Note: Host VM measurements validate algorithmic overhead, concurrency, and regressions only; they do **not** represent physical Android 120 Hz device FrameTimeline performance.
