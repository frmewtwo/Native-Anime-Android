# STILL — Phase 1.1 Handover (`perf/phase-1-high-impact`)

## Project and repository state

- **Project:** STILL (`Native-Anime-Android`)
- **Repository URL:** `https://github.com/frmewtwo/Native-Anime-Android`
- **Active phase:** Phase 1.1 — Cold-Start Extension Discovery Investigation & Fix (built on top of Phase 1 + merged `fix/player-alignment-mini-player-stability`; Phase 2 not started, awaiting user approval after POCO X6 Pro testing)
- **Base branch & audit baseline commit:** `main` at `e35acdebfaddb429b6bc57b68b1b8ccfe0270c17` (untouched)
- **Merged player branch:** `fix/player-alignment-mini-player-stability` at `fe169bfdfe64eb62430c8905bcb93b6c42585acd` (untouched)
- **Working branch:** `perf/phase-1-high-impact`
- **Previous Phase 1 merge commit:** `d5855ddc7ff49c10ad9895612383cb4041d1c3b4` (handover `ea22702148ad18fa675aea2de87ca050645fb5c8`)
- **Latest implementation commit SHA (Phase 1.1):** `042e0ee4b97e1f0091a793328f86607c56b895a1`
- **Remote branch URL:** `https://github.com/frmewtwo/Native-Anime-Android/tree/perf/phase-1-high-impact`
- **Push / working-tree status:** This handover update is committed immediately on top of `042e0ee4b97e1f0091a793328f86607c56b895a1` and pushed to `origin/perf/phase-1-high-impact`. See the final delivery message for the handover commit SHA. No uncommitted changes remain after committing.
- **Pending merge/conflict/dependency issues:** None. Pinned dependencies remain unchanged. Note: `native/Cargo.toml` retains the merged `d8a8bfe` release profile (`opt-level = "s"`, `lto = "fat"`, `--gc-sections`, `--icf=safe`, symbol retention + `--strip-all`).
- **Date of last verification:** `2026-12-30`

## What changed

### Phase 1.1 — Confirmed root causes & implemented fixes (`042e0ee`)

Multiple interacting defects in the cold-start episode discovery path combined to produce `"Could not load episodes — Episode lookup timed out"` (especially on first lookup, restart/force-stop, or first extension activation):

1. **Missing Kotlin→Rust cancellation (`ProviderCatalog.kt`, `ExtensionManager.kt`, `native/src/extensions/manager.rs`)**
   - *Previous problem:* `cancelExtensionRequest()` had **zero callers in Kotlin**, foreground episode lookups passed `requestKey = null`, and UniFFI `0.33`'s generated `uniffiRustCallAsync` only invokes `poll`/`complete`/`free` (no `rust_future_cancel`). On an 8s timeout, Rust kept holding the provider's serialized worker slot and QuickJS thread until its 15s timeout expired, causing immediate retries to queue behind the abandoned zombie call and time out again.
   - *New behavior:* Every episode lookup assigns a unique per-provider `requestKey` (`episodeRequestKey(baseKey, providerId) = "$baseKey|$providerId"`). `ExtensionManager.loadEpisodesForProvider()` and `discoverSourcesForEpisode()` invoke synchronous `cancelExtensionRequest(requestKey)` in `finally` whenever not completed. `ProviderCatalog` also cancels active keys on observer drop/invalidation/timeout. Rust `cancel_request()` and `promote_request()` support both exact keys and `"$baseKey|"` prefix matching so multi-provider lookups never collide inside `register_cancel()`.
2. **Uncoordinated nested timeouts (`ProviderCatalog.kt`, `native/src/extensions/manager.rs`, `native/src/extensions/discovery.rs`)**
   - *Previous problem:* Kotlin enforced `EPISODE_LOOKUP_TIMEOUT_MS = 8_000L` (including init, snapshot, scheduler queue wait, cold QuickJS init, `resolveAnime`, and `getEpisodes`), while Rust wrapped `get_episode_catalog` in `15s`, passed a **fresh** `15s` to `load_provider_episodes()` after scheduler admission, and gave **both** `resolveAnime` and `getEpisodes` a fresh `15s` each. Same pattern in `resolve_single_provider_streams()`.
   - *New behavior:* Rust enforces a single coordinated `EPISODE_LOOKUP_BUDGET = 12s` from entry through scheduler wait, `resolveAnime`, and `getEpisodes`, propagating only remaining budget (`deadline.saturating_duration_since(Instant::now())`) across every step and reporting the exact stage (`snapshot`, `scheduler-queue`, `resolve-anime`, `get-episodes`). `resolve_single_provider_streams()` similarly shares one deadline across episode resolution and `getStreams`. Kotlin runs `getEpisodeProviderSnapshot()` outside the per-provider timer and uses `EPISODE_LOOKUP_TIMEOUT_MS = 13_500L` (`1.5s` safety-net buffer above Rust's `12s` deadline) so Rust owns deadline enforcement and emits stage diagnostics.
3. **Speculative discovery trapped on `take(1)` provider after foreground promotion (`ProviderCatalog.kt`)**
   - *Previous problem:* Speculative prefetch restricted `providers = snapshot.providers.take(1)` and used one shared `requestKey = "episode-prefetch:$traceId"`. When the user opened Details, foreground promoted that single handle but **never launched the remaining eligible providers**; if provider #1 was slow/failed, the user waited the full timeout before a recursive second lookup started from scratch.
   - *New behavior:* `AvailabilityRequest` carries `expansion: CompletableDeferred<List<Pair<String, String>>>`. When foreground joins an in-flight speculative request, it promotes the active Rust handle(s) **and** expands the running `Channel` concurrently to all remaining eligible providers without cancelling or re-running provider #1. Unpromoted speculative requests close their channel immediately after provider #1 completes.
4. **Queued warmup promoted ahead of foreground (`native/src/extensions/manager.rs`)**
   - *Previous problem:* `promote_warmup()` unconditionally promoted `WARMUP_KEY` (a 750ms-bounded empty init) to `Critical` priority even when warmup was still queued and hadn't started.
   - *New behavior:* Added `warmup_active: AtomicBool` with RAII reset (`ResetBoolOnDrop`). If warmup already holds the worker slot, `promote_warmup()` promotes it so foreground reuses the warm QuickJS runtime (preserving `first_uncached_title_and_second_uncached_title_reuse_provider_context`). If warmup is still queued, `promote_warmup()` cancels `WARMUP_KEY` immediately so foreground takes the worker slot first.
5. **Initialization failure masked as "No playback extensions are enabled" & stale `registryGeneration = -1L` (`ExtensionManager.kt`, `ProviderCatalog.kt`)**
   - *Previous problem:* When `ensureInitialized()` failed, `getEpisodeProviderSnapshot()` silently returned an empty provider list, causing `ProviderCatalog` to display `NO_EXTENSIONS_ENABLED_MESSAGE` instead of the actual init error. A failed `getExtensionRegistryGeneration()` returned `-1L`, risking a pinned stale snapshot. Only `installExtension()` called `ProviderCatalog.invalidateAvailability()` immediately.
   - *New behavior:* Added `ExtensionRegistryState { Idle, Initializing, Ready, Failed }` (`registryState: StateFlow`) and `initError: String?` on `EpisodeProviderSnapshot`. `ProviderCatalog.initFailureAvailability()` returns `RetryableError` (`errorKind = "InitFailed"`, `canRetry = true`, real cause preserved). Snapshots are never cached when `registryGen < 0L`. All mutators (`setRepositoryTrust`, `removeRepository`, `installExtension`, `setEnabled`, `updatePriority`, `reorderPriorities`, `rollback`, `removeExtension`, `saveSettings`) invalidate `ProviderCatalog` immediately upon mutation success.
6. **Lightweight redacted correlated diagnostics (`native/src/extensions/latency.rs`, `StartupLatency.kt`, `ProviderCatalog.kt`, `manager.rs`, `discovery.rs`)**
   - Added `timeoutScheduler`, `timeoutRuntime`, `timeoutUpstream`, `speculativePromoted`, `cancelled`, `providerFailure`, sanitized `provider` ID, and static `outcome` tags in `latency.rs` (zero URLs, headers, or credentials logged).
   - Added `StartupLatency.traceById()` / `incrementCounter()` and recorded `episode-snapshot`, `episode-lookup-total`, `speculative-episode-promoted`, `episode-timeout-host`, and `episode-cancelled`.

### Files modified in Phase 1.1 (`042e0ee`)

- `native/src/extensions/latency.rs`
- `native/src/extensions/discovery.rs`
- `native/src/extensions/manager.rs`
- `native/tests/extension_integration.rs`
- `app/src/main/java/dev/nativeanime/alpha/StartupLatency.kt`
- `app/src/main/java/dev/nativeanime/alpha/ExtensionManager.kt`
- `app/src/main/java/dev/nativeanime/alpha/ProviderCatalog.kt`
- `app/src/test/java/dev/nativeanime/alpha/ColdStartDiscoveryRegressionTest.kt` (new, 8 tests)

### Prior completed work preserved (Phase 1 + merged player branch)

- All Phase 1 commits (`e72e4fe`, `9e95651`, `d237c5e`, `5d0265f`): incremental disk cache indexes, pre-slot rate limiting, HTTP 4xx coalescing fix, `ExtensionStateSnapshot` + atomic priority reorder, async `StillPreferencesStore` & `StillDatabase` migration, parallel home loading, off-main `Html.fromHtml`, single-flight `MpvEngineBridge` probe, `PlaybackHeaderPolicy` cross-origin external subtitle header isolation.
- All merged `fix/player-alignment-mini-player-stability` commits (`fe169bf`, merge `d5855dd`): `MiniPlayer.kt`, V6 motion/dock/HUD redesign, `AniZipClient.kt` / episode artwork priority, `MpvSubtitleStylePolicy` ASS override fix & `SubtitleFontPreset`, `d8a8bfe` ARM64 release optimization config.

## Remaining work

- **`VERIFIED` (host/mocked & APK packaging):**
  - Cold-start deadline coordination, per-provider request keys & prefix cancel/promote, speculative foreground roster expansion, warmup active-vs-queued handoff, init-error surfacing, immediate cache invalidation on extension mutations, Rust & Kotlin regression suites, `clippy`, `lintDebug`, R8-minified 16 KiB ARM64 release APK build/verify, Buzzheavier upload.
- **`IMPLEMENTED — UNVERIFIED` (requires POCO X6 Pro physical device, Android 16 / API 36):**
  - Confirm cold-start / post-force-stop / fresh-install episode discovery against **real Miruro and AniKoto extensions** (extension repos were not modified and live third-party provider HTTP latencies were not benchmarked here).
  - Verify whether upstream Miruro / AniKoto network latency itself ever exceeds the coordinated `12s` end-to-end episode lookup budget on mobile networks — if so, inspect `extensionStartupDiagnostics()` (now includes `stage=`, `provider=`, `outcome=`, `timeoutScheduler` vs `timeoutRuntime` vs `timeoutUpstream`).
  - Confirm 120 Hz frame pacing, live `libmpv` ASS override & font export, cross-origin external subtitle header behavior under `libmpv`, Media3 → Spyou-MPV fallback while `Unknown`/`Probing`, mini-player gestures/dismissal, and landscape notch HUD on POCO X6 Pro.
- **`DEFERRED`:**
  - **Phase 2 (backend consolidation) & Phase 3 (session-based UniFFI / Rust playback engine):** Awaiting user approval after physical-device testing.
  - **AniKoto reliability investigation & Miruro resolution tuning:** Separate tasks in `frmewtwo/still-extensions`.
  - **AniZip removal/migration:** Explicitly out of scope.

## Architecture and compatibility contracts

- **Coordinated episode lookup deadline:** Rust `EPISODE_LOOKUP_BUDGET = 12s` (shared across scheduler queue wait, `resolveAnime`, and `getEpisodes`). Kotlin `EPISODE_LOOKUP_TIMEOUT_MS = 13_500L` (`1.5s` safety-net guard strictly above Rust's budget). Stream resolution similarly shares one deadline across episode resolution and `getStreams`.
- **Per-provider cancellation keys:** Format `"$baseKey|$providerId"`. Rust `promote_request` / `cancel_request` match exact key or `"$baseKey|"` prefix. Kotlin invokes synchronous `cancelExtensionRequest` in `finally` whenever an episode/stream call exits without completing.
- **Warmup handoff contract:** `promote_warmup()` promotes actively running warmup (`warmup_active == true`) to reuse the warm QuickJS runtime and cancels queued warmup (`warmup_active == false`) to avoid blocking foreground discovery.
- **Init error contract:** `EpisodeProviderSnapshot.initError` distinguishes initialization failure (`RetryableError`, `errorKind = "InitFailed"`, `canRetry = true`) from genuinely having zero enabled extensions (`NO_EXTENSIONS_ENABLED_MESSAGE`).
- **Rust release profile note:** `native/Cargo.toml` retains `d8a8bfe`'s merged release settings (`opt-level = "s"`, `lto = "fat"`, `codegen-units = 1`, `panic = "unwind"`, `debug = "line-tables-only"`, `strip = "none"`) with separate symbol retention (`app/build/outputs/native-debug-symbols/arm64-v8a/libnative_anime_core.so`) and `llvm-strip --strip-all` in `scripts/build-native.sh`. (Note: Phase 1's pre-merge baseline used `lto = "thin"`; the merged `fix/player-alignment-mini-player-stability` branch intentionally upgraded this to `lto = "fat"` + `opt-level = "s"`.)
- **No JS extension SDK breaking changes:** SDK version remains compatible; neither `still-extensions` repo nor any extension code was modified.

## Verification and performance

| Check | Command | Result |
|---|---|---|
| Rust unit + integration tests | `cargo test --manifest-path native/Cargo.toml --locked` | Exit `0` — **`55` unit + `13` integration passed** (`0` failed, `0` doc tests) |
| Rust clippy | `cargo clippy --manifest-path native/Cargo.toml --locked --all-targets --all-features -- -D warnings` | Exit `0` |
| Native ARM64 build + 16 KiB ELF check | `scripts/build-native.sh arm64-v8a` | Exit `0` — all `.so` verified 16 KiB aligned; `libnative_anime_core.so` stripped (`5,432,224` B) with symbols retained |
| Kotlin unit tests | `./gradlew --no-daemon :app:testDebugUnitTest` | Exit `0` — **`117/117` passed** (`0` fail, `0` err, `0` skip), including 8 new tests in `ColdStartDiscoveryRegressionTest` |
| Android Lint | `./gradlew --no-daemon :app:lintDebug` | Exit `0` — `0` errors, `56` warnings, `2` notes |
| Release APK build | `./gradlew --no-daemon :app:assembleRelease` | Exit `0` — R8 minification, resource shrinking, `lintVitalRelease` executed |
| APK verification | `scripts/verify-apk.sh`, `apksigner verify`, `aapt2 dump badging` | Exit `0` — signature OK, `zipalign -P 16` OK, 13 ARM64 `.so` libs & `assets/mpv/*` verified |
| Emulator tests | — | `NOT MEASURED` (no emulator in VM) |
| Physical-device benchmarks (POCO X6 Pro) | — | `NOT MEASURED` (cold/warm startup, 120 Hz frame times, live Miruro/AniKoto latency) |

### Host-observed comparison (Phase 1 pre-merge vs Phase 1.1)

- **Packaged APK size:** `55,161,183` B (`53M`, `5d0265f`) → **`54,284,576` B (`52M`, `042e0ee`)** (`-876,607` B / `-1.6%`, even with `MiniPlayer`, Expressive V6 UI, Subtitle Studio, and `AniZipClient` merged in).
- **Packaged `libnative_anime_core.so`:** `6,105,688` B → **`5,432,224` B** (`-673,464` B / `-11.0%`, from `d8a8bfe`'s `opt-level = "s"` + `lto = "fat"` + `--strip-all`).
- **Rust integration test cold vs warm provider context (`first_uncached_title_and_second_uncached_title_reuse_provider_context`):** `cold_us=66562` (`66.6 ms`) vs `warm_us=19686` (`19.7 ms`) on host.

## Delivery artifacts

- **Filename:** `STILL-Phase1.1-ColdStart-Fix-ARM64-Minified.apk`
- **Variant / ABI / package:** `release`, `arm64-v8a`, `dev.nativeanime.alpha` (`versionCode=1`, `versionName=0.0.1`, `targetSdkVersion=36`)
- **Size:** `54,284,576` bytes (`52M`)
- **SHA-256:** `5b987310a2730ee75a27ed0a306d18abadfc1479934bbcbc3d5bcc0c4396b5ec`
- **MD5 (Buzzheavier response):** `eb23c30ac2d3f656bf192c0e7b797805`
- **Signature status:** **Test-signed** (self-signed temporary RSA-2048 key `CN=STILL Phase 1.1 Test Build, O=Local Test Signing, C=US`, cert SHA-256 `327f8829911b8538d00262ee958ae1190679a70176cef550fd9215c505de71bd`; keystore deleted after signing; `STILL_KEYSTORE` not configured). **Signing compatibility:** New temporary key (previous Phase 1 temporary keystore was deleted after signing), so uninstall the previous test-signed APK before installing this one.
- **R8 & resource shrinking:** Verified (`classes.dex` = `5,554,412` B; `mapping.txt` = `525,501` lines; `usage.txt` = `71,771` lines; `resources.txt` = `882` lines; UniFFI/MPV seeds confirmed kept).
- **16 KiB alignment:** Verified via `zipalign -c -P 16 -v 4` and `llvm-readelf` across all 13 `lib/arm64-v8a/*.so` libraries; `assets/mpv/subfont.ttf`, `assets/mpv/cacert.pem`, and `assets/licenses/*` packaged.
- **Buzzheavier download URL (anonymous upload, expires `2027-01-03T08:47:18.484339Z`):** `https://buzzheavier.com/o2ewfocqzxt6` (HTTP `201`, server-side SHA-256 confirmed match).

## Next-session instructions

- **Next authorized phase:** Awaiting user approval after POCO X6 Pro testing (do **not** start Phase 2 or merge into `main` automatically).
- **What to test on POCO X6 Pro:**
  1. Force-stop → cold launch → immediately tap an anime (with Miruro only, AniKoto only, and both enabled) to confirm first-attempt episode discovery succeeds without `"Episode lookup timed out"`.
  2. Fresh install → add repo → install & enable extension → immediate episode lookup.
  3. If any timeout still occurs, capture the redacted diagnostics (`extensionStartupDiagnostics()` / player diagnostics sheet) — they now identify `stage=` (`snapshot`, `scheduler-queue`, `resolve-anime`, `get-episodes`), `provider=`, and `outcome=`.
- **Resume commands:**
  ```sh
  git fetch origin perf/phase-1-high-impact
  git checkout perf/phase-1-high-impact
  git log --oneline -n 8
  cargo test --manifest-path native/Cargo.toml --locked
  ./gradlew --no-daemon :app:testDebugUnitTest :app:lintDebug
  ```
- **Key files to inspect:** `docs/HANDOVER.md`, `app/src/main/java/dev/nativeanime/alpha/ProviderCatalog.kt`, `app/src/main/java/dev/nativeanime/alpha/ExtensionManager.kt`, `native/src/extensions/manager.rs`, `native/src/extensions/discovery.rs`, `native/src/extensions/latency.rs`.
