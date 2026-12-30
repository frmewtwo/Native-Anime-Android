# STILL — Phase 2 Handover (`refactor/phase-2-rust-backend`)

## Project and repository state

- **Project:** STILL (`Native-Anime-Android`)
- **Repository URL:** `https://github.com/frmewtwo/Native-Anime-Android`
- **Active phase:** Phase 2 — Rust Extension Backend, Networking & Storage Consolidation (complete on host; physical-device validation pending; Phase 3 not started)
- **Starting branch & commit:** `perf/phase-1-high-impact` at `f3b9eb5b4e43fdc97b174153d8201a4e96b01b84` (Phase 1.1 implementation `042e0ee4b97e1f0091a793328f86607c56b895a1`, merged player branch `fe169bfdfe64eb62430c8905bcb93b6c42585acd` via `d5855dd`) — untouched
- **Base branch:** `main` at `e35acdebfaddb429b6bc57b68b1b8ccfe0270c17` — untouched
- **Working branch:** `refactor/phase-2-rust-backend`
- **Phase 2 implementation commits:**
  - `6f24254` — `refactor(extensions): move episode discovery, SWR cache, durable KV storage, and DNS SSRF guard to Rust`
  - `96f0e1cb19dda0ef1484e611faa14b081a6ceda4` — `refactor(android): slim ProviderCatalog and ExtensionManager to thin UniFFI adapters`
- **Remote branch URL:** `https://github.com/frmewtwo/Native-Anime-Android/tree/refactor/phase-2-rust-backend`
- **Release profile preserved:** `native/Cargo.toml` retains `d8a8bfe`'s merged release settings (`opt-level = "s"`, `lto = "fat"`, `codegen-units = 1`, `panic = "unwind"`, `debug = "line-tables-only"`, `strip = "none"`) with separate symbol retention (`app/build/outputs/native-debug-symbols/arm64-v8a/libnative_anime_core.so`) and `llvm-strip --strip-all`.
- **Date of last verification:** `2026-12-30`

## Completed Phase 2 changes

### 2A — Rust-owned episode discovery (`types.rs`, `discovery.rs`, `manager.rs`, `mod.rs`)
- Moved episode discovery orchestration, provider ordering/selection, concurrent racing (`FuturesUnordered`), speculative `take(1)` + foreground roster expansion (`tokio::sync::watch`), coordinated `12s` end-to-end deadline, cancellation & stale-result rejection, immediate first-valid-catalog publication (with automatic losing-task cancellation via `CancelHandlesGuard`), retryable vs permanent error classification, and canonical episode mapping (single-format ep `0 → 1`, duplicate number key disambiguation, title fallback, HTTPS thumbnail filtering, duration scaling, `catalog_reference`) into Rust.
- Exported coarse-grained UniFFI contract:
  - `EpisodeDiscoveryRequest`
  - `EpisodeDiscoverySnapshot`
  - `DiscoveredEpisodeItem`
  - `EpisodeAvailabilityStatus` (`Available`, `Unavailable`, `RetryableError`, `NotYetAired`)
  - `EpisodeCacheFreshness` (`None`, `Fresh`, `Stale`)
  - `EpisodeProviderSummary` / `EpisodeProviderRoster`
  - `DiscoveryOperationHandle` (implemented as an **API-28-safe `uniffi::Record`** rather than `uniffi::Object`, because UniFFI `0.33.0` emits API-33 `java.lang.ref.Cleaner` for objects, which breaks `minSdk = 28` lint/runtime) + `create_discovery_operation_handle`, `promote_discovery_operation`, `cancel_discovery_operation`
  - `discover_extension_episodes`, `get_episode_provider_roster`, `get_cached_extension_episodes`, `get_cached_extension_episodes_memory`, `promote_extension_episode_discovery`, `get_extension_availability_generation`, `invalidate_extension_episode_availability`.

### 2B — Unified extension cache ownership (`cache.rs`, `discovery.rs`, `manager.rs`)
- Rust now owns both the bounded in-memory availability cache (`AvailabilityMemCache`, max 48 entries, 90s fresh / 300s display with episodes, 15s empty) and persistent disk cache (`ExtensionCache`) with **stale-while-revalidate** (`stale_until_secs`, `MAPPING_STALE_GRACE` = 7d, `EPISODE_STALE_GRACE` = 7d).
- Added `CACHE_SCHEMA_VERSION = 2` and content SHA-256 (`manifest.sha256[..12]`) to mapping, episode, and stream cache keys so replacing an extension script under the same version never serves stale cache.
- Incompatible disk entries are cleanly rejected on read; user progress, watchlist, and preferences in Kotlin SQLite are untouched.
- Negative absence (`resolveAnime` → `null`) and empty episode lists use `put_memory_only()` and are **never** persisted to disk.
- Equivalent in-flight `discover_episodes` calls coalesce cleanly in Rust via `active_episode_ops`.
- Added zero-I/O `get_cached_extension_episodes_memory()` so Compose initial state reads stay main-thread safe.
- Removed Kotlin's duplicate `LinkedHashMap` availability cache, `episodeWrites` channel/writer, JSON encode/decode, `persistentAvailabilityKey`, and `StillDatabase.readEpisodeCatalog` / `writeEpisodeCatalog` calls.

### 2C — Durable Rust extension storage (`storage.rs`, `runtime.rs`, `manager.rs`)
- Verified `__still.storage` was still memory-only at `f3b9eb5` (`HashMap` in `runtime.rs`).
- Added dedicated `native/src/extensions/storage.rs` backing `globalThis.__still.storage` with:
  - Identical synchronous JS API (`get`, `set`, `remove`) and exact `256 KiB` per-extension quota (`MAX_STORAGE_BYTES = 256 * 1024`).
  - Strict namespace isolation (`ext-kv-v1/<sha256(ext_id)[..24]>.kv`, validated extension IDs, max 64 namespaces).
  - `STILKV01` header + schema version `1` + raw SHA-256 digest + JSON payload.
  - Atomic writes (`<hash>.kv.tmp` → `sync_all()` → `rename()`), automatic in-memory rollback on write failure, corruption recovery (deletes corrupt file, returns empty bucket safely), and per-extension bucket mutexes.
  - Survives process death/restart and compatible extension updates; wiped on extension uninstall (`remove_extension`).
  - Runs on the owning QuickJS worker thread (never blocks Tokio worker threads).
- **SQLite evaluation:** `rusqlite`/`libsqlite3-sys` was intentionally **not** added because neither `rusqlite` nor NDK API 28 `libsqlite3.so` is in the pinned build stack, and bundling SQLite amalgamation would add ~1.2–1.5 MiB to the stripped ARM64 `.so` solely for a 256 KiB per-extension KV map. Playback progress and watchlist tables remain in Kotlin SQLite (deferred to Phase 3).

### 2D — Networking consolidation & SSRF hardening (`network.rs`, `network_bridge.rs`, `security.rs`)
- Added connect-time `SafeDnsResolver` (`reqwest::dns::Resolve` using `spawn_blocking` + `std::net::ToSocketAddrs`, zero new Cargo features) to the shared production `reqwest::Client` in `network.rs`, blocking private/loopback/link-local/CGNAT/ULA/IPv4-mapped IPv6 targets to close DNS-rebinding / TOCTOU SSRF gaps.
- Unified `validate_subtitle_url` to reuse `is_private_or_special_ip` (previously omitted CGNAT, ULA, link-local, multicast, and IPv4-mapped IPv6).
- Propagated exact remaining operation deadline (`req.timeout(remaining)`) through redirects and retries in `fetch_with_redirects` and guarded retry backoff sleeps against remaining budget.
- Moved `inflight_gets` onto the `ExtensionNetworkBridge` struct instance for clean isolation while remaining shared across the app singleton.
- Preserved pre-slot rate limiting, `Retry-After` handling, HTTP 4xx/5xx non-coalescing, and header/credential isolation.

### 2E — QuickJS runtime lifecycle (`runtime.rs`)
- Verified existing reuse mechanisms: `MAX_WARM_CONTEXTS = 4` per worker thread and `STILBC01` verified bytecode cache (`rquickjs-0.15.0`).
- Added `content_sha256` check to `LoadedSlot` warm-context reuse so same-version script replacements never reuse stale initialized contexts.
- Replaced `InterruptState.deadline: Mutex<Instant>` with wait-free `AtomicU64` monotonic nanos to reduce mutex overhead during JS interrupt polling.

### 2F — Thin Kotlin adapters (`ProviderCatalog.kt`, `ExtensionManager.kt`)
- `ProviderCatalog.kt`: **995 → 430 lines (-565 lines / -56.8%)**. Removed `UniFfiExtensionGateway`, `LinkedHashMap` availability cache, `Channel` episode write queue, JSON encode/decode, Kotlin provider racing loop, speculative roster expansion `CompletableDeferred`, duplicate error classification, and episode mapping. Now translates UI requests, enforces the `13.5s` safety-net timeout (`1.5s` above Rust's `12s` budget), forwards cancellation via `DiscoveryOperationHandle`, and maps `EpisodeDiscoverySnapshot` to presentation state.
- `ExtensionManager.kt`: Replaced Kotlin's `EpisodeProviderSnapshot` SHA-256 fingerprint computation and `versionedEpisodeSnapshot` mutex cache with Rust's `getEpisodeProviderRoster()`. Removed obsolete per-provider `loadEpisodesForProvider` wrapper and unused `withLock` / `getExtensionRegistryGeneration` / `listInstalledExtensions` imports.
- All Phase 1.1 guarantees preserved: explicit cancellation, unique per-provider keys (`"$baseKey|$providerId"`), coordinated `12s`/`13.5s` deadlines, warmup active-vs-queued handoff, init-error propagation (`InitFailed`), immediate invalidation on all mutators, correlated diagnostics, incremental disk cache accounting, atomic snapshots & priority reordering.

## Architecture & ownership boundaries

| Concern | Owner | Notes |
|---|---|---|
| Episode discovery & provider racing | **Rust** (`discovery.rs`, `manager.rs`) | Single `12s` deadline, speculative expansion, first-valid-catalog return |
| Provider roster & cache fingerprint | **Rust** (`manager.rs`) | Priority order + SHA-256 of `(id, version, sha256, settings)` |
| Extension mappings, episodes & stream cache | **Rust** (`cache.rs`, `manager.rs`) | Memory + disk SWR, schema v2, content SHA-256 keys, incremental eviction |
| `__still.storage` durable KV | **Rust** (`storage.rs`) | Atomic `STILKV01` + SHA-256, 256 KiB quota, isolated per `ext_id` |
| HTTP pooling, DNS SSRF guard & rate limits | **Rust** (`network.rs`, `network_bridge.rs`) | Shared client, `SafeDnsResolver`, per-attempt budget |
| QuickJS runtime & bytecode cache | **Rust** (`runtime.rs`) | Warm slot reuse + `content_sha256` invalidation + wait-free deadline |
| UI state, navigation, `13.5s` FFI safety net | **Kotlin** (`ProviderCatalog.kt`, `ExtensionManager.kt`) | Thin presentation/lifecycle adapter |
| Watchlist, playback progress & preferences | **Kotlin** (`StillDatabase.kt`, `StillPreferences.kt`) | Unchanged; deferred to Phase 3 |

## Verification and performance

| Check | Command | Result |
|---|---|---|
| Rust unit + integration tests | `cargo test --manifest-path native/Cargo.toml --locked` | Exit `0` — **`59` unit + `18` integration passed** (`0` failed, `0` doc tests) |
| Rust clippy | `cargo clippy --manifest-path native/Cargo.toml --locked --all-targets --all-features -- -D warnings` | Exit `0` |
| Native ARM64 build + 16 KiB ELF check | `scripts/build-native.sh arm64-v8a` | Exit `0` — all `.so` verified 16 KiB aligned; `libnative_anime_core.so` stripped (`5,589,688` B) with debug symbols retained |
| Kotlin unit tests | `./gradlew --no-daemon :app:testDebugUnitTest` | Exit `0` — **`111/111` passed** (`0` fail, `0` err, `0` skip) |
| Android Lint | `./gradlew --no-daemon :app:lintDebug` | Exit `0` — `0 errors, 56 warnings, 2 hints` |
| Release APK build | `./gradlew --no-daemon :app:assembleRelease` | Exit `0` — R8 minification, resource shrinking, `lintVitalRelease` executed |
| APK verification | `scripts/verify-apk.sh`, `apksigner verify`, `aapt2 dump badging` | Exit `0` — signature OK, `zipalign -P 16` OK, 13 ARM64 `.so` libs & `assets/mpv/*` & `assets/licenses/*` verified |
| Emulator tests | — | `NOT MEASURED` (no emulator in VM) |
| Physical-device benchmarks (POCO X6 Pro) | — | `NOT MEASURED` (cold/warm startup, 120 Hz frame times, live Miruro/AniKoto latency) |

### Host-observed comparison (Phase 1.1 `f3b9eb5` vs Phase 2 `96f0e1c`)

| Metric | Phase 1.1 Baseline | Phase 2 | Delta |
|---|---|---|---|
| `ProviderCatalog.kt` lines | `995` | `430` | **`-565` (-56.8%)** |
| Packaged `libnative_anime_core.so` (stripped ARM64) | `5,432,224` B | `5,589,688` B | `+157,464` B (+2.9%; avoids ~1.2–1.5 MiB SQLite bloat) |
| Packaged APK size | `54,284,576` B (`52M`) | `54,464,800` B (`52M`) | `+180,224` B (+0.3%) |
| `classes.dex` size | `5,554,412` B | `5,573,336` B | `+18,924` B (+0.3%) |
| `BENCHMARK warm_call` (host debug) | `429 µs` | `306 µs` | **`-123 µs` (-28.7%)** |
| `BENCHMARK cached_episode` (host debug) | `70 µs` | `46 µs` | **`-24 µs` (-34.3%)** |
| `cold_us` / `warm_us` (`first_uncached_title...`) | `65,096 µs` / `50,294 µs` | `74,804 µs` / `28,749 µs` | warm **`-21,545 µs` (-42.8%)** |
| Rust tests | `55` unit + `13` integration | `59` unit + `18` integration | **`+9` tests** |

## Delivery artifacts

- **Filename:** `STILL-Phase2-RustBackend-ARM64-Minified.apk`
- **Variant / ABI / package:** `release`, `arm64-v8a`, `dev.nativeanime.alpha` (`versionCode=1`, `versionName=0.0.1`, `targetSdkVersion=36`)
- **Size:** `54,464,800` bytes (`52M`)
- **SHA-256:** `d6fea6851a9e604199b7556b921db39168a0a1e36566ef56d4a72f6b39ca7c3c`
- **MD5 (Buzzheavier response):** `5928bb901daddce02c3fdccc4dafe0b7`
- **Signature status:** **Test-signed** (temporary RSA-2048 key `CN=STILL Phase 2 Test Build, O=Local Test Signing, C=US`, cert SHA-256 `367f47556d000e4d92203c4a56781070e1bdb429e71eb895ed06c7e37444d84d`; keystore deleted immediately after signing; `STILL_KEYSTORE` not configured). **Signing compatibility:** New temporary key, so uninstall the previous test-signed APK before installing.
- **R8 & resource shrinking:** Verified (`classes.dex` = `5,573,336` B; `mapping.txt` = `524,267` lines; `usage.txt` = `71,698` lines; `resources.txt` = `882` lines).
- **16 KiB alignment:** Verified via `zipalign -c -P 16 -v 4` and `llvm-readelf` across all 13 `lib/arm64-v8a/*.so` libraries; `assets/mpv/subfont.ttf`, `assets/mpv/cacert.pem`, and `assets/licenses/*` packaged.
- **Buzzheavier download URL (anonymous upload, expires `2027-01-03T09:25:12.479313Z`):** `https://buzzheavier.com/bxl3ilvvj69v` (HTTP `201`, server-side SHA-256 confirmed exact match).

## Verification status summary

- **`VERIFIED` (host/mocked & APK packaging):** Rust episode discovery racing & speculative expansion, SWR cache & schema v2 + content SHA-256 keys, durable `__still.storage` across restart/update/uninstall/corruption/quota/rollback, connect-time `SafeDnsResolver` & subtitle SSRF hardening, QuickJS warm-slot `content_sha256` invalidation & lock-free deadline, slimmed Kotlin adapters, `cargo test` (77/77), `clippy`, `:app:testDebugUnitTest` (111/111), `:app:lintDebug` (0 errors), R8-minified 16 KiB ARM64 release APK, Buzzheavier upload.
- **`IMPLEMENTED — UNVERIFIED` (requires POCO X6 Pro physical device, Android 16 / API 36):**
  - Cold-start / force-stop / fresh-install episode discovery against **real Miruro and AniKoto extensions** (extension scripts were not modified and live network latency was not tested on mobile).
  - Real-device DNS resolution under `SafeDnsResolver` across Wi-Fi / mobile carrier networks.
  - Persistent `__still.storage` survival across Android process kill/restart with live extensions.
  - 120 Hz frame pacing, live `libmpv` ASS override/fonts, Media3 → Spyou-MPV fallback, mini-player gestures, and landscape notch HUD.
- **`DEFERRED` (Phase 3 / out of scope):**
  - Full `StillApp` / playback-session state-machine migration to Rust.
  - Watchlist and playback-progress database migration from Kotlin SQLite.
  - AniZip removal/migration.
  - Reusable CI/local test-signing keystore configuration.
