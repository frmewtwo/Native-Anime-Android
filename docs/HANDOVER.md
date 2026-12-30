# STILL — Phase 2.1 Handover (`fix/phase-2.1-rust-backend-reliability`)

## Project and repository state

- **Project:** STILL (`Native-Anime-Android`)
- **Repository URL:** `https://github.com/frmewtwo/Native-Anime-Android`
- **Active phase:** Phase 2.1 — Rust-First Backend Enforcement & Cold-Start Reliability (complete on host; physical-device verification pending; Phase 3 not started)
- **Base branch (`main`):** `e35acdebfaddb429b6bc57b68b1b8ccfe0270c17` — untouched
- **Completed Phase 2 branch (`refactor/phase-2-rust-backend`):** `fdc5d3d0295bd8546fa02895849d4c5b5a3d3622` (`6f24254`, `96f0e1c`, `fdc5d3d`) — untouched
- **Working branch:** `fix/phase-2.1-rust-backend-reliability`
- **Phase 2.1 implementation commit:** `870f5e3fb2a42baa3ab7a890f77636bb483db39d` — `fix(extensions): enforce Rust-owned backend readiness, single-flight coalescing, subscriber cancellation, and transactional refresh`
- **Remote branch URL:** `https://github.com/frmewtwo/Native-Anime-Android/tree/fix/phase-2.1-rust-backend-reliability`
- **Extension repository (`frmewtwo/still-extensions`):**
  - Local branch: `fix/phase-2.1-error-propagation-deadlines` at `fb59105c192ebb7a2141bb56a07a07ac804c4fc2` (`fix(providers): propagate transient errors, bound mirror timeouts, and prevent empty cache poisoning`)
  - Push status: **Local only — push returned HTTP 403** because the VM's scoped GitHub token is authorized for `frmewtwo/Native-Anime-Android` only. Branch is clean and ready to push from an account with write access to `frmewtwo/still-extensions`.
  - Updated extension versions & SHA-256 (SDK `1.0.0` & permissions unchanged):
    - `still.miruro` `1.0.2 → 1.0.3` (`sha256: 023190573d3703aee0eb2d3b352fbe97244559dd61e890c01ee1956230e632d1`)
    - `still.anikoto` `1.0.2 → 1.0.3` (`sha256: cd8df958b6ed8e4a479faffc143a74de26af44b8195307c6752339e4d55b11c6`)
- **Release profile preserved:** `native/Cargo.toml` retains `opt-level = "s"`, `lto = "fat"`, `codegen-units = 1`, `panic = "unwind"`, `debug = "line-tables-only"`, `strip = "none"`, with separate debug symbol retention (`app/build/outputs/native-debug-symbols/arm64-v8a/libnative_anime_core.so`) and `llvm-strip --strip-all`.
- **Date of last verification:** `2026-12-30`

## Root causes identified (code audit)

The cold-start `Retry episodes` failure (fails immediately after force-stop + launch, succeeds after waiting ~20s) stems from multiple interacting defects confirmed directly in code:

1. **P0 — Uncoordinated competing deadlines (`ProviderCatalog.kt`, `manager.rs`, `discovery.rs`):** Kotlin's `13.5s` watchdog included `ensureInitialized`, while Rust started its separate `12s` `EPISODE_LOOKUP_BUDGET` *after* blocking `load_enabled_providers` disk I/O under `std::sync::Mutex`. A foreground lookup joining an older speculative operation also inherited that speculative op's nearly exhausted deadline.
2. **P0 — Non-atomic operation registration & missing drop cleanup (`manager.rs`):** `discover_episodes` checked and inserted into `active_episode_ops` in separate critical sections, allowing duplicate ops, overwrites, and key collisions (`episode:0:<id>`). Cleanup ran only on normal return, so a dropped future could leave a zombie op permanently returning `Cancelled`.
3. **P0 — Non-subscriber-aware cancellation (`manager.rs`, `mod.rs`):** `cancel_request(request_key)` cancelled shared coalesced operations when a single subscriber departed, and coalesced waiters lacked independent subscriber cancellation handles.
4. **P1 — Incomplete foreground promotion (`scheduler.rs`, `discovery.rs`, `manager.rs`):** Provider tasks spawned during speculative roster expansion captured the original `request.priority` (`Low`) and received fresh un-promoted `CancelHandle`s, stalling in the paused `Low` queue during active playback (`effective_worker_limit = 1`).
5. **P1 — Resource / cancel-handle leaks (`discovery.rs`):** Early return of the winning provider catalog dropped losing provider futures without clearing their `active_cancels` registrations.
6. **P1 — Silent registry failure masking (`manager.rs`, `ExtensionManager.kt`, `ExtensionsSettings.kt`):** Corrupt `state.json` silently fell back to `PersistedState::default()`, and missing/unreadable scripts were silently dropped by `filter_map(...ok()?)`, causing the UI to falsely display "No playback extensions are enabled" / "No extensions installed".
7. **P1 — Destructive cache refresh & false negative caching (`discovery.rs`, `miruro.js`, `anikoto.js`):** `load_provider_episodes` deleted cached mappings/episodes/streams/references *before* fetching on `force_refresh`. Both `miruro.js` (8s timeout × 3 mirrors) and `anikoto.js` (10s timeout) swallowed network/5xx/429/timeout errors and returned `null`, which Rust negative-cached in memory for 30s (`missing_key`). `anikoto.js` also cached empty `{ episodes: [] }` in `detailCache` and empty `serverListCache` on transient failures.

## Implemented Phase 2.1 fixes

### Rust backend (`Native-Anime-Android/native`)
- **Authoritative registry readiness (`types.rs`, `manager.rs`, `mod.rs`):** Added `RegistryReadiness` (`Uninitialized`, `Initializing`, `Ready`, `NoExtensionsInstalled`, `NoExtensionsEnabled`, `CorruptedRegistry`, `MissingScripts`, `InitFailed`), `RegistryStatusSnapshot`, `RegistryTracker`, `initialize_extension_backend`, and `get_extension_registry_status`. Preserves corrupted `state.json` on disk (refuses overwriting in `persist_state_locked`), and `load_enabled_providers` explicitly reports missing/unreadable scripts rather than dropping them.
- **Atomic single-flight registration & subscriber-aware cancellation (`manager.rs`, `mod.rs`, `types.rs`):** Introduced `Arc<DiscoveryCoordinator>` owning `active_episode_ops`, `active_cancels`, `availability_cache`, `availability_generation`, `lifecycle_states`, bounded `early_cancelled` set, `subscriber_cancels`, `next_operation_id`, and `next_subscriber_id`.
  - Check + registration execute atomically inside one mutex critical section (zero I/O under lock).
  - Shared discovery runs on a detached `tokio::spawn` task so cancelling or dropping the leader subscriber never aborts other subscribers.
  - Added `SubscriberGuard` and `LeaderCleanupGuard` RAII cleanup structs; checks `op.subscribers.contains_key` before awaiting to close lost-wakeup races.
  - Added monotonic `subscriber_id: u64` to `EpisodeDiscoveryRequest` and API-28-safe `DiscoveryOperationHandle` record (kept as `uniffi::Record`, not `uniffi::Object`, to avoid API-33 `java.lang.ref.Cleaner`), with `create_discovery_operation_handle`, `promote_discovery_handle`, and `cancel_discovery_handle`.
- **Operation-wide deadline & full foreground promotion (`scheduler.rs`, `discovery.rs`, `manager.rs`):**
  - Provider snapshot disk load runs inside `spawn_blocking` bounded by the operation's coordinated deadline (`Arc<Mutex<Instant>>`).
  - Added `group_promoted: Arc<AtomicBool>` to `CancelHandle` (`new_in_group`, `is_promoted`, `is_same_group`) and `PriorityScheduler::promote_group`.
  - `ActiveEpisodeOp::promote` flips `speculative`/`promoted`, signals `expand_tx`, extends `deadline` to `now + EPISODE_LOOKUP_BUDGET` when shorter, and promotes both existing and newly added provider tasks so foreground work never stalls in a paused `Low` queue.
  - Permit acquisition loops across dynamic foreground deadline extensions.
- **RAII cancel-handle cleanup (`discovery.rs`):** Added `ProviderCancelGuard` so losing, cancelled, and dropped provider futures always unregister their `per_key` handle via `is_same_request`.
- **Transactional cache refresh & no negative-cache poisoning (`discovery.rs`, `manager.rs`):** `load_provider_episodes_with_deadline` retains previous mapping/episodes/references/streams until the replacement is validated compatible and non-empty. Never negative-caches transient errors, malformed JSON, or `force_refresh` misses. Unified `get_episode_catalog` pinned match key to `mapping_key(&provider, &query)`. Retryable provider errors are prefixed with `"{provider_name}: {msg}"`.
- **Correlated, redacted diagnostics (`latency.rs`, `network.rs`, `network_bridge.rs`):** Added `DnsLookupUs`, `RegistryInitUs`, `SubscriberJoined`, `SubscriberDetached`, and `DeadlineExtended` metrics (36 total). Instrumented `SafeDnsResolver::resolve` while preserving SSRF blocking. Classified `reqwest::Error` into timeout (`TimeoutUpstream`), SSRF policy block (`PermissionViolation`), DNS/connect failure (`ProviderUnavailable`), and generic error without logging credentials or signed URLs.

### Kotlin thin-adapter cleanup (`Native-Anime-Android/app`)
- **Removed from `ExtensionManager.kt`:** Removed Kotlin `ExtensionRegistryState` enum, `initialized`, `lastInitError`, `lastRegistryGeneration`, duplicate version-diff invalidation in `refreshState()`, redundant `ProviderCatalog.invalidateAvailability()` calls across mutators, and the 3 separate init FFI calls (`configureExtensions`, `configureExtensionDevice`, `extensionSdkVersion`).
- **Rust-observed readiness in `ExtensionManager.kt`:** Replaced with atomic `initializeExtensionBackend` and `registryStatus: StateFlow<RegistryStatusSnapshot>` (updated from coarse-grained `getExtensionStateSnapshot()`). Added `createDiscoveryHandle(requestKey)`. Forwarded `promoteStartupWarmup()` / `promote*` / `cancel*` directly to Rust. Updated `getEpisodeProviderSnapshot` to propagate `CORRUPTED_REGISTRY`, `MISSING_SCRIPTS`, and `INIT_FAILED`.
- **Replaced competing timeout in `ProviderCatalog.kt`:** Replaced `13_500L` watchdog with emergency native-bridge hang watchdog `BRIDGE_HANG_WATCHDOG_MS = 25_000L` (`EPISODE_LOOKUP_TIMEOUT_MS` kept as an alias for compatibility), incremented counter `"episode-bridge-watchdog"`, allocated `DiscoveryOperationHandle` via `StillExtensionController.createDiscoveryHandle(requestKey)`, and passed `subscriberId = handle.subscriberId`.
- **Accurate error presentation (`ExtensionsSettings.kt`, `Catalog.kt`):** Displays distinct error cards for `CORRUPTED_REGISTRY`, `MISSING_SCRIPTS`, and `INIT_FAILED` instead of falsely displaying `"No extensions installed"`. `Catalog.kt` displays `availability.errorTitle ?: "Could not load episodes"` for `RetryableError`.
- **No startup delay / non-blocking Home:** `StillApplication.kt` unchanged; no eager JS initialization or arbitrary startup delay added.

### Extension scripts (`frmewtwo/still-extensions`, local commit `fb59105`)
- **`providers/miruro.js`:** Bounded `PER_MIRROR_TIMEOUT_MS = 4000`, `API_GET_BUDGET_MS = 9000`; added `classifyHttpError()` preserving `status` and `code` (`NetworkTimeout`, `RateLimited`, `NotFound`, `ProviderUnavailable`); tracks `sawNonNotFound` across mirrors so `resolveAnime` returns `null` only on verified 404 across all mirrors (or ID mismatch) and throws transient errors instead of triggering false negative caching.
- **`providers/anikoto.js`:** Bounded `REQUEST_TIMEOUT_MS = 5000`, `RESOLVE_BUDGET_MS = 9000`; added `classifyFetchError`, `_getStrict`, `_ajaxStrict`. `scrapeSearch` and `resolveAnime` propagate transient errors instead of returning `""`/`[]`/`null`. `fetchDetail` and `fetchServers` populate `detailCache`/`serverListCache` only on non-empty/successful responses (preventing permanent empty cache poisoning). Tightened `extractPlayer` timeout to `REQUEST_TIMEOUT_MS`.
- **`scripts/extensions.mjs` & `index.json`:** Bumped `still.miruro` and `still.anikoto` to `1.0.3` and regenerated `index.json` via `node scripts/generate-index.mjs`.

## Architecture & ownership boundaries

| Concern | Owner | Notes |
|---|---|---|
| Registry initialization, readiness & state persistence | **Rust** (`manager.rs`, `types.rs`) | 8 explicit `RegistryReadiness` states; corrupted `state.json` preserved |
| Episode discovery, coalescing & deadline ownership | **Rust** (`discovery.rs`, `manager.rs`) | Atomic single-flight registration, detached task, extendable `12s` budget |
| Subscriber cancellation & RAII cleanup | **Rust** (`manager.rs`, `discovery.rs`, `mod.rs`) | Independent `subscriber_id`, `SubscriberGuard`, `LeaderCleanupGuard`, `ProviderCancelGuard` |
| Priority scheduling & foreground promotion | **Rust** (`scheduler.rs`, `discovery.rs`) | `group_promoted`, `promote_group`, expanded tasks inherit foreground priority |
| Extension mappings, episodes & stream cache | **Rust** (`cache.rs`, `discovery.rs`, `manager.rs`) | Transactional refresh, SWR schema v2, no negative-cache poisoning on transient errors |
| `__still.storage` durable KV | **Rust** (`storage.rs`) | Atomic `STILKV01` + SHA-256, 256 KiB quota, isolated per `ext_id` |
| HTTP pooling, DNS SSRF guard & error classification | **Rust** (`network.rs`, `network_bridge.rs`) | Shared client, `SafeDnsResolver` (`DnsLookupUs`), redacted error classes |
| QuickJS runtime & bytecode cache | **Rust** (`runtime.rs`) | Warm slot reuse + `content_sha256` invalidation + wait-free deadline |
| UI state, navigation & `25s` emergency bridge watchdog | **Kotlin** (`ProviderCatalog.kt`, `ExtensionManager.kt`, `ExtensionsSettings.kt`, `Catalog.kt`) | Thin presentation/lifecycle adapter observing Rust `RegistryStatusSnapshot` |
| Watchlist, playback progress & preferences | **Kotlin** (`StillDatabase.kt`, `StillPreferences.kt`) | Unchanged (out of scope for Phase 2.1) |

## Verification and performance

| Check | Command | Result |
|---|---|---|
| Rust unit + integration tests | `cargo test --manifest-path native/Cargo.toml --locked` | Exit `0` — **`59` unit + `22` integration passed** (`0` failed, `0` doc tests) |
| Rust clippy | `cargo clippy --manifest-path native/Cargo.toml --locked --all-targets --all-features -- -D warnings` | Exit `0` |
| `still-extensions` validation | `node scripts/validate.mjs` | Exit `0` — `VALIDATION PASSED` |
| `still-extensions` tests | `node --test tests/*.test.mjs` | Exit `0` — **`19/19` passed** (99 ms) |
| Native ARM64 build + 16 KiB ELF check | `scripts/build-native.sh arm64-v8a` | Exit `0` — all 11 built ARM64 `.so` verified 16 KiB aligned; `libnative_anime_core.so` stripped (`5,671,328` B), debug symbols retained (`34,331,032` B) |
| Kotlin unit tests | `./gradlew --no-daemon :app:testDebugUnitTest` | Exit `0` — **`112/112` passed** (`0` fail, `0` err, `0` skip) |
| Android Lint | `./gradlew --no-daemon :app:lintDebug` | Exit `0` — **`0 errors, 56 warnings, 2 hints`** |
| Release APK build | `./gradlew --no-daemon :app:assembleRelease -PnativeAbi=arm64-v8a` | Exit `0` — R8 minification, resource shrinking, Compose mapping, `lintVitalRelease` executed |
| APK verification | `scripts/verify-apk.sh`, `apksigner verify`, `aapt2 dump badging` | Exit `0` — signature OK, `zipalign -c -P 16 -v 4` OK, all 13 `lib/arm64-v8a/*.so` 16 KiB aligned & NEEDED resolved, MPV & license assets packaged |
| Emulator tests | — | `NOT MEASURED` (no emulator in VM) |
| Physical-device benchmarks (POCO X6 Pro) | — | `NOT MEASURED` (live cold-start/force-stop reproduction, Miruro/AniKoto latency, 120 Hz pacing) |

### New regression tests added in Phase 2.1
- **Rust (`native/tests/extension_integration.rs`, +4 tests: 18 → 22):**
  - `registry_distinguishes_uninitialized_empty_disabled_corrupted_missing_scripts_and_ready`
  - `atomic_single_flight_and_subscriber_aware_cancellation_preserve_remaining_subscriber`
  - `foreground_promotion_during_active_playback_completes_expanded_provider`
  - `transactional_refresh_preserves_cache_and_transient_errors_never_negative_cache`
- **Kotlin (`ColdStartDiscoveryRegressionTest.kt`, +1 test: 111 → 112):**
  - Updated `perProviderRequestKeysDoNotCollideAndBridgeWatchdogLeavesFullRustBudget` (verifies `BRIDGE_HANG_WATCHDOG_MS >= 20_000L` and alias consistency)
  - Added `defaultRegistryStatusStartsUninitializedAndPreservesReadinessErrors`
- **`still-extensions` (`tests/miruro.test.mjs`, `tests/anikoto.test.mjs`):**
  - Added tests for transient error propagation vs verified absence, bounded timeouts, and non-poisoning of `detailCache`/`serverListCache` (19/19 passing).
- **Test coverage note:** Prior Kotlin cold-start tests only checked `EPISODE_LOOKUP_TIMEOUT_MS > 12_000L` (a constant comparison that missed the `13.5s` budget colliding with `ensureInitialized`). End-to-end Rust integration tests now exercise actual concurrency, cancellation, active-playback promotion, corrupt registry, missing scripts, and transactional refresh against a live local mock HTTP server.

### Host-observed comparison (Phase 2 `fdc5d3d` vs Phase 2.1 `870f5e3`)

| Metric | Phase 2 (`fdc5d3d`) | Phase 2.1 (`870f5e3`) | Delta |
|---|---|---|---|
| `ProviderCatalog.kt` lines | `430` | `432` | `+2` (subscriber handle allocation + watchdog rename) |
| `ExtensionManager.kt` lines | `1037` | `1046` | `+9` (removed Kotlin registry state/invalidation; added `registryStatus` & `createDiscoveryHandle`) |
| `ExtensionsSettings.kt` lines | `719` | `744` | `+25` (distinct readiness error cards) |
| `StillApplication.kt` lines | `157` | `157` | `0` |
| Packaged `libnative_anime_core.so` (stripped ARM64) | `5,589,688` B | `5,671,328` B | `+81,640` B (+1.5%) |
| Packaged APK size | `54,464,800` B (`52M`) | `54,556,961` B (`53M`) | `+92,161` B (+0.17%) |
| `classes.dex` size | `5,573,336` B | `5,584,104` B | `+10,768` B (+0.19%) |
| Rust tests | `59` unit + `18` integration | `59` unit + `22` integration | **`+4` integration tests** |
| Kotlin unit tests | `111/111` | `112/112` | **`+1` test** |
| Android Lint | `0 errors, 56 warnings, 2 hints` | `0 errors, 56 warnings, 2 hints` | No regressions |

## Delivery artifacts

- **Filename:** `STILL-Phase2.1-RustBackend-Reliability-ARM64.apk`
- **Variant / ABI / package:** `release`, `arm64-v8a`, `dev.nativeanime.alpha` (`versionCode=1`, `versionName=0.0.1`, `minSdkVersion=28`, `targetSdkVersion=36`)
- **Size:** `54,556,961` bytes (`53M`)
- **SHA-256:** `626a77f7f58592ad146704128fd8ab5b06280309d89788afd51cd12bcc550d52`
- **MD5 (Buzzheavier response):** `5c224186e227eff85c7c2188fd50494d`
- **Signature status:** **Test-signed** with reusable local RSA-2048 keystore outside the repository (`/home/antigravity/.local/share/still-test-signing/still-test.jks`, mode `0600`, **not committed**; `CN=STILL Phase 2.1 Test Build, O=Local Test Signing, C=US`, cert SHA-256 `ef15dc3ff0ce8d114e265246bb5a947a2f36457dad0655b3ecb8cf09b7b801b2`). **Signing compatibility:** New key vs Phase 2's deleted temporary key, so uninstall the previous test-signed APK before installing.
- **R8 & resource shrinking:** Verified (`classes.dex` = `5,584,104` B; `mapping.txt` = `524,578` lines; `usage.txt` = `71,710` lines; `resources.txt` = `882` lines).
- **16 KiB alignment & packaged assets:** Verified via `zipalign -c -P 16 -v 4` and `llvm-readelf` across all 13 `lib/arm64-v8a/*.so` libraries. Packaged `assets/mpv/subfont.ttf` (`6,355,284` B), `assets/mpv/cacert.pem` (`200,116` B), and `assets/licenses/*` (`Apache-2.0.txt`, `GPL-3.0.txt`, `NOTICE.txt`, `PlusJakartaSans-OFL.txt`).
- **Buzzheavier download URL (anonymous upload, expires `2027-01-03T10:38:08.136616Z`):** `https://buzzheavier.com/3m35d7vx1y6z` (upload API returned HTTP `201` with exact matching server-side `sha256` and `size`; automated `curl -I` returned Cloudflare challenge HTTP `403`).

## Verification status summary

- **`VERIFIED` (host/mocked & APK packaging):** Authoritative Rust registry readiness (8 states + corrupt `state.json` preservation), atomic single-flight registration & detached shared discovery, subscriber-aware cancellation & RAII handle cleanup, full foreground promotion across expanded tasks during active playback, transactional cache refresh & no negative-cache poisoning on transient errors, correlated DNS/HTTP/registry diagnostics, thin Kotlin adapters with `25s` emergency bridge watchdog, `miruro.js`/`anikoto.js` strict error propagation & bounded timeouts (local commit `fb59105`), `cargo test` (81/81), `clippy`, `still-extensions` tests (19/19) & validation, `:app:testDebugUnitTest` (112/112), `:app:lintDebug` (0 errors), R8-minified 16 KiB ARM64 release APK, Buzzheavier HTTP `201` upload.
- **`IMPLEMENTED — NOT YET VERIFIED ON DEVICE` (cannot claim cold-start bug conclusively resolved without POCO X6 Pro verification):**
  - Force-stop → launch → immediate anime open episode discovery against **live Miruro and AniKoto `1.0.3`** (once `still-extensions` commit `fb59105` is pushed and updated in-app).
  - Fresh install, first extension activation, Miruro-only, AniKoto-only, and both-enabled discovery on Android 16 / Dimensity 8300 Ultra.
  - Real-device DNS resolution latency (`DnsLookupUs`) and SSRF checks across Wi-Fi and mobile carrier networks.
  - Persistent `__still.storage` survival across Android process kill/restart with live extensions.
  - 120 Hz frame pacing, mini-player animations, landscape alignment, Media3 → Spyou-MPV fallback, and ASS override/subtitle selection.
- **`PENDING USER ACTION`:**
  - Push `frmewtwo/still-extensions` branch `fix/phase-2.1-error-propagation-deadlines` (`fb59105c192ebb7a2141bb56a07a07ac804c4fc2`) to GitHub (VM token was scoped to `Native-Anime-Android` only).
- **`DEFERRED` (stopped after Phase 2.1 — Phase 3 not started):**
  - Full `StillApp` / playback-engine state-machine migration to Rust.
  - Watchlist and playback-progress database migration from Kotlin SQLite.
  - AniZip migration/removal.
