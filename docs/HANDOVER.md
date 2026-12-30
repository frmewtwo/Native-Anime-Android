# STILL — Phase 1 Handover (`perf/phase-1-high-impact`)

## Project and repository state

- **Project:** STILL (`Native-Anime-Android`)
- **Repository URL:** `https://github.com/frmewtwo/Native-Anime-Android`
- **Active phase:** Phase 1 — High-Impact Performance Optimization & Playback Stabilization, synchronized with `fix/player-alignment-mini-player-stability` (Phase 2 not started; awaiting user approval after device testing)
- **Base branch & audit baseline commit:** `main` at `e35acdebfaddb429b6bc57b68b1b8ccfe0270c17` (untouched)
- **Merged source branch:** `fix/player-alignment-mini-player-stability` at `fe169bfdfe64eb62430c8905bcb93b6c42585acd` (untouched)
- **Working branch:** `perf/phase-1-high-impact`
- **Pre-merge Phase 1 commit SHA:** `5d0265f859c35a21d29041670410ad67c5fd66b6`
- **Latest implementation commit SHA (merge commit):** `d5855ddc7ff49c10ad9895612383cb4041d1c3b4`
- **Remote branch URL:** `https://github.com/frmewtwo/Native-Anime-Android/tree/perf/phase-1-high-impact`
- **Push / working-tree status:** This handover file is committed immediately on top of `d5855ddc7ff49c10ad9895612383cb4041d1c3b4` and pushed to `origin/perf/phase-1-high-impact`. See the delivery message for the final handover commit SHA. No uncommitted changes remain after committing.
- **Pending merge/conflict/dependency issues:** None. All 4 merge conflicts were resolved cleanly; pinned dependency versions remain unchanged.
- **Environment notes:** Host verification executed on Linux (`ubuntu-24.04`) with Android SDK `build-tools;36.0.0`, `ndk;28.2.13676358`, `platforms;android-37.1`, Gradle `9.6.0`, and `cargo` / `cargo-ndk`. No emulator or POCO X6 Pro device is attached in this VM.
- **Date of last verification:** `2026-12-30`

## What changed

### Phase 1 commits on `perf/phase-1-high-impact` (before merge)

- **`e72e4fe` — Rust caching, networking & extension snapshot**
  - `native/src/network.rs`: Added `Budget::check_admit()` invoked before acquiring `GLOBAL_SLOTS` / `budget.slots` in `fetch()`. Added test `rate_limited_request_does_not_occupy_network_slots`.
  - `native/src/extensions/network_bridge.rs`: Added `check_admit(&self, provider_id)` before acquiring host/global slots in `fetch_with_redirects()`; narrowed `INFLIGHT_GETS` coalescing filter from `resp.status < 500` to `(200..400).contains(&resp.status)` so HTTP 4xx errors are never coalesced as cacheable responses. Added tests `does_not_coalesce_http_4xx_error_responses` and `cooling_down_provider_fails_without_acquiring_host_slots`.
  - `native/src/cache.rs`, `native/src/extensions/cache.rs`: Replaced full `fs::read_dir` scans on every write with lazy incremental directory indexes (`DIR_INDEX`, `EXT_DIR_INDEX`), kept consistent on remove/clear/invalidate. Added test `incremental_disk_index_enforces_file_limit`.
  - `native/src/extensions/types.rs`, `native/src/extensions/mod.rs`, `native/src/extensions/manager.rs`: Added `ExtensionStateSnapshot` UniFFI record and `get_extension_state_snapshot()` (replaces 6 sequential extension refresh calls); added atomic `reorder_extension_priorities(ordered_ids)` (single lock, single persist, single cache invalidation); fixed duplicate `request_key` registration in `get_episode_catalog()` to call `self.register_cancel(key)` so prior tasks are cancelled instead of leaked. Added tests `duplicate_request_key_registration_cancels_previous_handle` and `atomic_reorder_and_state_snapshot_stay_coherent`.
- **`9e95651` — Off-main-thread startup, parallel home loading, UI memoization & extension UI batching**
  - `app/src/main/java/dev/nativeanime/alpha/StillPreferences.kt`: Async off-main initialization (`loadSynchronously = false` in `get(context)`, `true` default in `createForTesting`), `initExecutor`, `warmAsync(context)`, `isReady`, `initialized: StateFlow<Boolean>`, and `themeModifiedBeforeLoad` / `playbackModifiedBeforeLoad` guards so async load never overwrites concurrent edits.
  - `app/src/main/java/dev/nativeanime/alpha/StillApplication.kt`, `app/src/main/java/dev/nativeanime/alpha/MainActivity.kt`: Calls `StillPreferencesStore.warmAsync(this)` on startup and holds the splash screen via `splashScreen.setKeepOnScreenCondition { !StillPreferencesStore.isReady }` (no artificial delay; prevents theme flash).
  - `app/src/main/java/dev/nativeanime/alpha/StillDatabase.kt`: Moved `migrateLegacyPreferences()` out of `StillDatabase.get()` onto `writeExecutor` with `ensureLegacyMigrated()` guards on read methods.
  - `app/src/main/java/dev/nativeanime/alpha/Catalog.kt`: Removed `home != null` gate so `loadDiscovery()` and `loadDiscoveryExtra()` execute in parallel once `catalogReady` is true; moved AniList `Html.fromHtml` synopsis parsing to `Dispatchers.Default` with plain-text fast path (`'<' !in raw && '&' !in raw`); memoized Home shelf lists, `Shelf` metadata & `ImageRequest`s, and `WatchlistShelf` metadata.
  - `app/src/main/java/dev/nativeanime/alpha/EpisodeBrowser.kt`: Memoized `progressFraction`, `validThumbUrl`, `secondaryLine`, `episodeBadge`, and `ImageRequest` in `EpisodeBrowserRow`.
  - `app/src/main/java/dev/nativeanime/alpha/ExtensionManager.kt`, `app/src/main/java/dev/nativeanime/alpha/ExtensionsSettings.kt`: Unified 6 StateFlows into single `uiState: StateFlow<ExtensionUiSnapshot>` backed by `getExtensionStateSnapshot()`; cached `sdkVersion` (eliminating synchronous UniFFI calls in Compose); switched Move Up/Down to atomic `reorderPriorities()`; preserved `lastInitError`; keyed `getEpisodeProviderSnapshot()` by both `availabilityGeneration` and Rust `registryGeneration`; rethrew `CancellationException` in mutators.
- **`d237c5e` — MPV single-flight probe, ASS defaults & external subtitle header isolation**
  - `app/src/main/java/dev/nativeanime/alpha/MpvFallback.kt`: Added `MpvAvailabilityState` (`Unknown`, `Probing`, `Available`, `Unavailable`), `SingleFlightAvailabilityProbe`, `awaitAvailability()`, and `MpvFallbackPolicy.shouldOfferFallbackForState(...)`.
  - `app/src/main/java/dev/nativeanime/alpha/AlphaSettings.kt`: Replaced synchronous `MpvEngineBridge.isAvailable` inside Compose with `availabilityState.collectAsState()` + `LaunchedEffect { if (Unknown) awaitAvailability() }`.
  - `app/src/main/java/dev/nativeanime/alpha/PlaybackSession.kt`: Kept MPV lazy on Media3 start; awaited single-flight probe on `switchEngine()` / `onPlayerError()` when state is `Unknown`/`Probing`; avoided redundant `availableSources` emissions via `LinkedHashMap`; parallelized MPV prep (stream/subtitle URI resolution, CA bundle export, subtitle font export) via `coroutineScope`/`async(Dispatchers.IO)`; forwarded `autoSelectAss` consistently to both `SubtitleProbes.resolve(...)` and `SubtitlePolicy.selectPreferredIndex(...)`.
  - `app/src/main/java/dev/nativeanime/alpha/PlaybackDiagnostics.kt`: Fixed `PlaybackHeaderPolicy.shouldAttachHeader()` ignoring `isExternalSubtitle`; cross-origin external subtitles now block all media-context headers, allowing only non-sensitive HTTPS headers when `isAuthorizedSubtitleHeader = true`.
  - `app/src/main/java/dev/nativeanime/alpha/Playback.kt`: External subtitle origin matching now includes port (`Triple(scheme, host.lowercase(), port)`).
  - `app/src/main/java/dev/nativeanime/alpha/StillSharedContracts.kt`, `app/src/main/java/dev/nativeanime/alpha/SubtitleProbes.kt`: Set default `overrideAssStyles = true` (`autoSelectAssSubtitles = false`, `autoPairForcedSigns = false`) and added `autoSelectAss` parameter to `SubtitleProbes.resolve()`.
- **`5d0265f` — Regression tests**
  - Added `app/src/test/java/dev/nativeanime/alpha/Phase1PerformanceRegressionTest.kt` (4 tests).
  - Updated `app/src/test/java/dev/nativeanime/alpha/PlaybackHotfixTest.kt` (cross-origin external subtitle header blocking & authorized non-sensitive HTTPS subtitle header check) and `app/src/test/java/dev/nativeanime/alpha/PlayerOverhaulTest.kt`.

### Integrated from `fix/player-alignment-mini-player-stability` (`fe169bf`, 8 commits)

- **`d6af908`:** Mandatory fresh-install defaults (`autoSelectAssSubtitles = false`, `overrideAssStyles = true`), `SubtitleFontPreset` (`Default`, `PlusJakarta`, `SansSerif`, `Serif`, `Monospace`) persisted via `KEY_SUBTITLE_FONT`, `MpvSubtitleStylePolicy` property plan (clearing `sub-ass-style-overrides` to avoid `mpv#14800`, `sub-outline-*`/`sub-border-*` alias fallback for mpv 0.42), font export to `configDir/fonts`, applied-property read-back into `PlayerPlaybackSnapshot.subtitleEngineState`, and ASS/Signs & Songs test fixtures in `scripts/make-playback-fixtures.sh`.
- **`b0f0648` / `e66ce11` / `d5e361c` / `f94d81b` / `f02537d`:** Expressive V6 motion/glass fallback & stationary connected dock primitives (`StillDesignSystem.kt`), redesigned landscape/portrait HUD with symmetrical notch layout, wavy timeline and Subtitle Studio (`PlayerControls.kt`, `Playback.kt`), unified coordinated `MiniPlayer.kt` with gestures/animations/dismissal, pinch-zoom independence, Home mini-player slot, continuous hero parallax drag, 8-item featured limit, and Home branding fixes.
- **`d8a8bfe`:** Removed hero top-right buttons, added M3E `PullToRefreshBox`, updated GPL-3.0 open-source license notices in `AlphaSettings.kt`, enabled ARM64 release optimizations in `native/Cargo.toml` (`opt-level = "s"`, `lto = "fat"`, `debug = "line-tables-only"`, `strip = "none"`, `panic = "unwind"`), `native/.cargo/config.toml` (`--gc-sections`, `--icf=safe`), `scripts/build-native.sh` (retain debug symbols at `app/build/outputs/native-debug-symbols/<abi>/libnative_anime_core.so`, strip packaged `.so`), `app/build.gradle.kts` (`localeFilters += "en"`, exclude `DebugProbesKt.bin` / `META-INF/*.kotlin_module`), and `app/proguard-rules.pro` (`-keepattributes`, strip `Log.v`/`Log.d` in release).
- **`fe169bf`:** Episode artwork priority & readable playback titles (`AniZipClient.kt`, `EpisodeArtworkAndTitlesTest.kt`, `Catalog.kt`, `Playback.kt`, `ProviderCatalog.kt`, `TitleArtwork.kt`).

### Merge conflict resolutions (`d5855dd`)

Only 4 files conflicted; the remaining 5 overlapping files (`AlphaSettings.kt`, `MainActivity.kt`, `Playback.kt`, `StillPreferences.kt`, `StillSharedContracts.kt`) auto-merged cleanly and were verified to preserve both branches' changes:

1. **`app/src/main/java/dev/nativeanime/alpha/Catalog.kt`**
   - *`ContinueWatchingShelf`*: Preserved the incoming `EpisodeDisplayResolver` + AniZip + provider episode artwork/title resolution (and `cw-$id-${it.episodeKey}` key) while keeping Phase 1's `remember(entry.positionMs, entry.durationMs)` memoization for `progress`.
   - *`WatchlistShelf`*: Preserved the incoming clean `BasicText(text = item.title, ...)` card layout while keeping Phase 1's `remember(item.year, item.format)` memoization for `meta`.
   - *Verified auto-merged:* Parallel `loadDiscovery()` + `loadDiscoveryExtra()` calls (no `home != null` gate) and async `Dispatchers.Default` `Html.fromHtml` synopsis parsing remain intact.
2. **`app/src/main/java/dev/nativeanime/alpha/MpvFallback.kt`**
   - *`ensureCreated()` & `applySubtitleStyleOnWorker()`*: Adopted the incoming `sub-ass-style-overrides = ""`, `currentStyle.overrideAssStyles`-driven `sub-ass-override` / `secondary-sub-ass-override`, `MpvSubtitleStylePolicy`, `sub-border-*` fallback aliases, and applied-property read-back into `subtitleEngineState`.
   - *Verified auto-merged:* `MpvAvailabilityState` and `SingleFlightAvailabilityProbe` remain intact.
3. **`app/src/main/java/dev/nativeanime/alpha/PlaybackSession.kt`**
   - Reused the existing local `autoSelectAss` variable (captured from `playbackPrefs.subtitleStyle.autoSelectAssSubtitles` at line 1201) so `SubtitleProbes.resolve(...)` and `SubtitlePolicy.selectPreferredIndex(...)` always read the same value.
4. **`app/src/test/java/dev/nativeanime/alpha/PlayerOverhaulTest.kt`**
   - Kept the incoming richer tests (`subtitleDefaultsDisableAutoAssAndEnableAssStyleOverrides`, `mpvSubtitleStylePolicyAppliesFullOverrideWhenEnabledAndRestoresAuthoredWhenDisabled`, `overrideAssAndAutoSelectAssRemainIndependent`) including `assertFalse(defaults.autoPairForcedSigns)` and `assertEquals(SubtitleFontPreset.Default, defaults.font)`. Note: `SubtitleStudioPreset.Fansub` now inherits `overrideAssStyles = true` per `d6af908`'s merged `StillSharedContracts.kt`.

### Already-existing optimizations inspected and left unchanged

- `StillApplication.kt`: Lazy MPV initialization and bounded Coil memory (`24 MiB`) / disk (`96 MiB`) caches.
- `Catalog.kt`: Independent `ContinueWatchingShelf` and `WatchlistShelf` loading, `catalogReady` before reading encrypted TMDB credentials, and two-frame deferred extension warmup (`warmUpAfterHomeFrame`).
- `ProviderCatalog.kt`: Speculative prefetch promotion, stale-while-revalidate episode catalog caching, and superseded refresh cancellation.
- `SubtitleProbes.kt`: Skipping tracks with resolved MIME types and `(url, headers)` cache isolation.
- `LazyColumn` / `LazyRow` stable keys.

## Remaining work

- **`VERIFIED`:** Phase 1 Rust/Kotlin optimizations, merge conflict resolution with `fix/player-alignment-mini-player-stability`, host Rust unit/integration tests, host Kotlin unit tests (109/109), and Android `lintDebug`.
- **`IMPLEMENTED — UNVERIFIED` (requires POCO X6 Pro physical device, Android 16 / API 36):**
  - Cold/warm startup latency, 120 Hz frame pacing (`8.33 ms` budget), time-to-first-episode/stream/frame, and memory footprint after combining Phase 1 + Expressive V6 UI / Mini-player / AniZip artwork resolution.
  - Live `libmpv.so` ASS override behavior (`sub-ass-override=force`, `sub-ass-style-overrides=""`, font export, `sub-outline-*`/`sub-border-*` alias fallback, property read-back in `subtitleEngineState`), toggling to native ASS styling, forced/Signs & Songs pairing, and track switching on both engines.
  - Live cross-origin external subtitle header behavior under `libmpv`: `PlaybackHeaderPolicy` strictly blocks cross-origin headers for Media3 and `SubtitleProbes`, while `libmpv` relies on `requiresOriginScopedClient` + `mpvSafeHeaderProperties` to exclude sensitive/credential headers. Confirm non-credential header inheritance against real provider CDNs before altering `mpv` `loadfile` options.
  - Automatic Media3 → Spyou-MPV fallback when Media3 fails while MPV availability is `Unknown` or `Probing`.
  - Mini-player gestures, dismissal, orientation transitions, symmetrical notch landscape HUD, and pull-to-refresh on physical OLED hardware.
- **`DEFERRED`:**
  - **Fresh release APK for merged HEAD `d5855dd`:** Explicitly skipped per user instruction ("No APK packaging, signing or uploading is required"). A pre-merge Phase 1 APK exists from `5d0265f` (see Delivery Artifacts).
  - **Full Rust native rebuild with `d8a8bfe`'s `opt-level="s"` / `lto="fat"` / strip settings:** Deferred until the next APK build request; `cargo test --locked` already verified Rust compilation and tests on the merged tree.
  - **Phase 2 (backend consolidation) & Phase 3 (session-based UniFFI / Rust playback engine):** Awaiting user approval after physical-device testing.
  - **AniZip removal/migration:** Explicitly out of scope; kept separate.
  - **AniKoto reliability investigation:** Separate task in `frmewtwo/still-extensions`.

## Architecture and compatibility contracts

- **MPV availability contract:** `MpvAvailabilityState { Unknown, Probing, Available, Unavailable }` via `SingleFlightAvailabilityProbe`; `MpvEngineBridge.isAvailable` never loads native libs or blocks the main thread. Concurrent probes share one `CompletableDeferred<Boolean>`.
- **Subtitle defaults & migration:** Fresh/default `SubtitleStyleConfig` has `overrideAssStyles = true`, `autoSelectAssSubtitles = false`, `autoPairForcedSigns = false`, `font = SubtitleFontPreset.Default`. Existing saved user preferences (`subtitle_override_ass`, `subtitle_auto_select_ass`, etc.) survive upgrades untouched. `SubtitleFontPreset` persists via `KEY_SUBTITLE_FONT = "subtitle_font"`.
- **Subtitle header isolation:** `PlaybackHeaderPolicy.shouldAttachHeader()` rejects all media-context headers on cross-origin external subtitles unless `isAuthorizedSubtitleHeader = true`, non-sensitive header, and HTTPS. External subtitle origin matching includes `(scheme, lowercase host, port)`.
- **Extension UniFFI additions (additive, SDK-compatible):** `ExtensionStateSnapshot`, `get_extension_state_snapshot()`, `reorder_extension_priorities(ordered_ids)`. Persistent SQLite episode-catalog cache key remains deterministic from provider ID + version + `settingsJson` (runtime snapshot caches also track `registryGeneration` and `availabilityGeneration`).
- **Release & packaging config (merged from `d8a8bfe`):** `app/build.gradle.kts` keeps `isMinifyEnabled = true`, `isShrinkResources = true`, `ndk.abiFilters += nativeAbi` (default `arm64-v8a`), `useLegacyPackaging = false` (16 KiB uncompressed `.so`), `localeFilters += "en"`, and excludes `DebugProbesKt.bin` / `META-INF/*.kotlin_module`. `native/Cargo.toml` uses `opt-level = "s"`, `lto = "fat"`, `codegen-units = 1`, `panic = "unwind"`, `strip = "none"`, `debug = "line-tables-only"`, with separate symbol retention and `--strip-all` in `scripts/build-native.sh`.
- **Standing policies preserved:** AniList default metadata/posters; TMDB title logos only with valid user-provided key; Material 3 Expressive design; Continue Watching/Watchlist/History identity; no embedded API keys; no changes to `main` or `fix/player-alignment-mini-player-stability`.

## Verification and performance

### Post-merge verification on `d5855dd` (host / mocked only)

| Check | Command | Result |
|---|---|---|
| Rust tests | `cargo test --manifest-path native/Cargo.toml --locked` | Exit `0` — `55` unit passed, `11` integration passed, `0` doc tests (`0` failed) |
| Kotlin compile, unit tests & Lint | `./gradlew --no-daemon :app:testDebugUnitTest :app:lintDebug` | Exit `0` — **`109/109` unit tests passed** (`0` fail, `0` err, `0` skip); Lint: `0` errors, `56` warnings, `2` notes |
| Conflict marker check | `rg -n "^(<<<<<<<|=======|>>>>>>>)" app/ native/ scripts/` | `NONE` |
| Emulator tests | — | `NOT MEASURED` (no emulator in VM) |
| Physical-device benchmarks (POCO X6 Pro) | — | `NOT MEASURED` (cold/warm startup, 120 Hz frame times, TTFB/TTFF, memory) |

Kotlin unit test breakdown (`109` total): `ColdStartMediaRegressionTest` (4), `EpisodeArtworkAndTitlesTest` (8), `ExtensionPolicyTest` (12), `FunctionalityRegressionTest` (12), `M3eDesignSystemTest` (8), `MiniPlayerPhysicsTest` (10), `Phase1PerformanceRegressionTest` (4), `PlaybackAndProviderTest` (7), `PlaybackHotfixTest` (13), `PlayerOverhaulTest` (10), `StillBadgesTest` (6), `StillLogicTest` (8), `SubtitlePolicyTest` (5), `SubtitleStartupRegressionTest` (2).

### Pre-merge verification on `5d0265f`

- `cargo clippy --manifest-path native/Cargo.toml --locked --all-targets --all-features -- -D warnings`: exit `0`. (No Rust files changed during the merge.)
- `./gradlew --no-daemon :app:assembleRelease` + `scripts/verify-apk.sh`: exit `0` (before merging `fe169bf`).

## Delivery artifacts

- **No new APK was packaged, signed, or uploaded for merged HEAD `d5855dd`**, per the synchronization request.
- **Previous pre-merge Phase 1 APK (built from `5d0265f`, does NOT include `fix/player-alignment-mini-player-stability`):**
  - Filename: `STILL-Phase1-Optimized-ARM64-Minified.apk`
  - Variant / ABI / package: `release`, `arm64-v8a`, `dev.nativeanime.alpha` (`versionCode=1`, `versionName=0.0.1`, `targetSdkVersion=36`)
  - Size: `55,161,183` bytes (`53M`)
  - SHA-256: `fc30ccb46944aa461c04f1c3991b4b5909916570f887a46b220d1f2a7436cdad`
  - Signature status: **Test-signed** (self-signed temporary RSA-2048 key, deleted after signing; cert SHA-256 `9a389c4c97f7238dc8c82ece52af20ea86836fa7b3e9507b3b755875f819a5ad`). Incompatible with production-signed installs without uninstalling first.
  - R8 & resource shrinking: Executed (`classes.dex` = `5,465,284` B; `mapping.txt` = `516,639` lines; `usage.txt` = `71,318` lines; `resources.txt` = `882` lines).
  - 16 KiB alignment: Verified via `zipalign -c -P 16 -v 4` and `llvm-readelf` on all 13 `lib/arm64-v8a/*.so` libraries.
  - Download URL (anonymous Buzzheavier upload, expires `2027-01-03T08:05:21.461957Z`): `https://buzzheavier.com/1dczzkurqdwv`

## Next-session instructions

- **Next authorized phase:** Awaiting user approval (do **not** start Phase 2 or merge into `main` automatically).
- **Recommended next step:** Build a fresh minified, 16 KiB aligned ARM64 release APK from the synchronized `perf/phase-1-high-impact` HEAD (including `d8a8bfe`'s `opt-level = "s"` / fat-LTO Rust profile and symbol stripping) for POCO X6 Pro testing, then collect physical-device feedback before scoping Phase 2.
- **Resume commands:**
  ```sh
  git fetch origin perf/phase-1-high-impact
  git checkout perf/phase-1-high-impact
  git log --oneline -n 8
  cargo test --manifest-path native/Cargo.toml --locked
  ANDROID_NDK_HOME=/opt/android-sdk/ndk/28.2.13676358 ANDROID_NDK_ROOT=/opt/android-sdk/ndk/28.2.13676358 scripts/build-native.sh arm64-v8a
  ./gradlew --no-daemon :app:testDebugUnitTest :app:lintDebug
  ```
- **Key files to inspect if continuing:** `docs/HANDOVER.md`, `app/src/main/java/dev/nativeanime/alpha/MpvFallback.kt`, `app/src/main/java/dev/nativeanime/alpha/PlaybackSession.kt`, `app/src/main/java/dev/nativeanime/alpha/MiniPlayer.kt`, `app/src/main/java/dev/nativeanime/alpha/Catalog.kt`, `native/src/extensions/manager.rs`.
