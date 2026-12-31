# STILL Phase 3 handover

Phase 3 is the final architecture phase on `refactor/phase-3-final-rust-core`. It starts at Phase 2.1 commit `57e245c3a3c9075367c3cec245f314606229414f`. The Phase 3 implementation on GitHub ends at `33f62468516cbf33c3f9b2948088c2ae464c381a` before the delivery documentation commit.

See [Phase 3 architecture and verification](PHASE_3_VERIFICATION.md) for the ownership boundaries, release checksums, extension publication evidence and device acceptance checklist. The [Phase 2.1 handover](https://github.com/frmewtwo/Native-Anime-Android/blob/57e245c3a3c9075367c3cec245f314606229414f/docs/HANDOVER.md) remains available in Git history.

## Implementation

- Rust assigns playback loads and revisions, rejects stale events, decides episode completion and auto-next, ranks sources and subtitle tracks, and bounds recovery. Android continues to apply Media3 and Spyou-MPV commands and render the Compose player.
- Continue Watching, watch history, watchlist ordering and progress validation use Rust policy over the existing SQLite store. Schema version 4 and existing episode keys remain compatible.
- Spyou-MPV initialization waits off the main thread. ASS override strips authored tags and styling while subtitles remain selectable. Turning override off restores authored styling.
- Existing Phase 2.1 extension services, AniList and optional artwork configuration remain in use. The exact Miruro and AniKoto 1.0.3 provider commit is still unavailable in the accessible remotes and checkouts.

## APK

[STILL-Final-Phase3-ARM64-Minified.apk on Buzzheavier](https://buzzheavier.com/jzblh0ihzixg). The package is minified, ARM64-only and test-signed. Its certificate differs from Phase 2.1, so the APK cannot update that installation in place.

## Acceptance

The report records host verification separately from physical-device checks. The playback migration is partial. Kotlin still sequences player preparation, platform lifecycle, discovery delivery and prefetch, and holds engine-specific track choices. See the report for the APK signature compatibility and corrected-extension and device checks required to close acceptance.

## Zangetsu Extension Compatibility (`feat/zangetsu-extension-compatibility`)

- **Base commit**: `59d83de3f73872eff347e860cef22b012f521d12` (`refactor/phase-3-final-rust-core`)
- **Implementation commit**: `c4a0a4f711862d82dad6ce22b4276b6e7710eed1`
- **Upstream contract reference**: `Spyou/Zangetsu` (GPL-3.0) — `provider_repo_registry.dart`, `js_bootstrap.dart`, `provider_info.dart`, `provider_setting_schema.dart`

### Supported extension contracts

- Zangetsu v1 repository manifests (`{ name, description, sources: [...] }`) imported and refreshed directly through STILL's existing extension manager (`native/src/extensions/zangetsu.rs`, routed via `manifest.rs` and `manager.rs`).
- Only Zangetsu native JavaScript anime extensions (`type: "anime"`) are accepted. Installed IDs are namespaced as `zangetsu.<id>` with `author: "Zangetsu-compatible"` so existing STILL extensions remain untouched.
- Adapted functions: `getInfo`, `search`, `getDetail`, `getEpisodes`, `getVideoSources`, and optional `getSettings`.
- Host API compatibility inside STILL's QuickJS sandbox: Zangetsu-shaped `fetch` (`ok`, `status`, `headers` plain object, `url`, `body`, `text()`, `json()`), `console`, `htmlText`, `absUrl`, `unpackJs`, `base64ToBytes`, `bytesToHex`, `bytesToB64`, `sha256Hex`, `globalThis.__settings`, and `extractVideo` dispatcher.
- Network isolation: explicit public HTTPS hostnames referenced in the extension script are extracted into `ExtensionManifest.network_permissions.domains` (no wildcard `*`). SHA-256 of the wrapped ES module is computed and stored at install time; repository trust defaults follow STILL's existing `Unverified` / user-trust model.
- Existing Rust caching, scheduling, cancellation, storage, matching (strict AniList identity, season, and year), sub/dub separation, header sanitization, and external subtitle validation are reused unchanged.

### Limitations & rejected contracts

- Aniyomi, CloudStream, manga, novel, and movie extensions are rejected with accurate errors.
- No Dart, Flutter, extra JS runtime, or WebView playback/Cloudflare browser solver is introduced (`fetch(..., { browser: true })` does not invoke a solver).
- `aesCtrDecrypt` rejects cleanly as unsupported in the STILL Zangetsu sandbox.
- `extractVideo` rejects with `No extractor for host: <host>` unless a matching extractor is registered in `globalThis.__extractors`.
- Zangetsu repo entry points must stay same-origin (matching STILL's `resolve_entry_url` policy).
- Host-side verification used local mocked HTTP servers; live third-party provider compatibility and physical-device playback are not claimed.

### Verification

- `cargo test --locked`: **74 unit tests passed**, **22 existing `extension_integration` tests passed**, **2 new `zangetsu_integration` tests passed** (0 failed).
- `cargo clippy --all-targets -- -D warnings`: passed (0 warnings).
- `./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleRelease -PnativeAbi=arm64-v8a`: **BUILD SUCCESSFUL** (note: Maven Central returned HTTP 429 during this build, resolved via temporary Gradle init script targeting Google's Maven Central mirror `maven-central.storage-download.googleapis.com`).
- `scripts/verify-apk.sh STILL-Zangetsu-Extensions-ARM64-MPV.apk arm64-v8a` (full MPV enforcement): **Verification successful** — v1/v2/v3 signed, 16 KiB `zipalign -P 16`, all 13 ARM64 `.so` libraries `ZIP_STORED` with 16 KiB ELF `LOAD` alignment and resolved `NEEDED` deps, including `libmpv.so`, `libplayer.so`, `libc++_shared.so`, `libavcodec.so`, `libavdevice.so`, `libavfilter.so`, `libavformat.so`, `libavutil.so`, `libswresample.so`, `libswscale.so`, `libnative_anime_core.so`, `libjnidispatch.so`, and `libandroidx.graphics.path.so`, plus non-empty `assets/mpv/subfont.ttf` and `assets/mpv/cacert.pem` (`libmpv_still.so` absent).

### APK delivery

- **File**: `STILL-Zangetsu-Extensions-ARM64-MPV.apk` (54,776,096 bytes / 53M, ARM64-v8a, R8 minified, resource-shrunk, Media3 ExoPlayer + Spyou-MPV 0.2.2)
- **SHA-256**: `3a2bb025c65a9c286dfdc3a37e81ac48602e32d9231231fd9953ce7fd403c12e`
- **MD5**: `0568fe888e3db68410a8acb43f63a666`
- **Download**: [STILL-Zangetsu-Extensions-ARM64-MPV.apk on Buzzheavier](https://buzzheavier.com/o7oqxk5phu99) (expires `2027-01-03T12:37:40Z`)
- **Signing**: Test-signed with a generated RSA-2048 keystore (`CN=STILL Test Build, O=STILL, C=US`) because no production signing keystore (`STILL_KEYSTORE`) is present in this environment. Cannot upgrade installations signed with a different key in place.

## Phase 3 Final Completion (`refactor/phase-3-completion`)

- **Base commit**: `4c8b7c258c4997a812067131fe8895b53970c1f1` (`feat/zangetsu-extension-compatibility`)
- **Upstream extensions update**: `frmewtwo/still-extensions` `main` (`fa0904092d6dab06d31d4c1dee9ad5d0d5fb79ba`) merged PR #1 after the earlier Phase 3 report, publishing Miruro `1.0.3` (`02319057...`) and AniKoto `1.0.5` (`8a9409aa...`).

### Key changes

- **Cooldown & request management replacement** (`native/src/extensions/network_bridge.rs`, `discovery.rs`, `ExtensionsSettings.kt`, `ExtensionManager.kt`):
  - Fixed the self-extending feedback loop where `ExtensionError::RateLimited` triggered `record_outcome(false)` and escalated cooldowns `15s → 30s → 60s → 120s → 240s`.
  - Removed universal `DEFAULT_PROVIDER_RPM = 30`, `FAILURE_COOLDOWN_THRESHOLD = 3`, synthetic cooldown short-circuiting, double-counted failures in `discovery.rs`, and the manual `"Clear cooldown"` chip.
  - Added bounded concurrency (global 6, per-host 3), host-scoped `(provider_id, host)` upstream `HTTP 429` / `503 + Retry-After` honoring (clamped `1..=300s`, non-recursive, automatic expiry recovery), and advisory-only separate search/playback health tracking.
- **Zangetsu compatibility hardening** (`native/src/extensions/zangetsu.rs`, `runtime.rs`, `manager.rs`):
  - Delegated Zangetsu candidate matching to Rust `matching::evaluate_candidate` via `globalThis.__still.matchAnime`.
  - Bounded `resolveAnime` to 2 normalized unique queries with a 5-minute positive in-memory search cache.
  - Skipped redundant `dub` `getDetail` calls when `sub` explicitly reports `dubCount === 0` or inline dub metadata.
  - Stripped JS comments before `extract_permitted_domains`; rejected `browser: true` / `cf: true` with an accurate unsupported-challenge error; tuned `warm_up_provider` inner/outer budgets to `1800ms` / `2500ms`.
- **Authoritative Rust playback policies & core FSM** (`native/src/playback_policy.rs`, `native/src/playback_core.rs`, `PlaybackSession.kt`, `PlaybackSessionModel.kt`, `Playback.kt`, `MpvFallback.kt`):
  - Added unified `playback_policy.rs` (subtitle language/role/ASS/persistence, mpv v0.42 ASS override properties with `sub-ass-style-overrides=""`, canonical episode keys, monotonic vs wall-clock freshness, prefetch trigger & EWMA, URL/redaction, error messages, quality/resume normalization).
  - Added `playback_core.rs` command/effect/snapshot coordinator managing revision-stamped session FSM, candidate merging/expiry pruning, single-shot prefetch triggering, engine selection with origin-scoping guard, and bounded MPV `vo`/`hwdec` fallback retries.
  - Fixed MPV `lastLoadError` data race (`AtomicReference`), capped `detachSurface` sync wait (`250ms`), moved `track-list` JSON parsing off the main thread, aligned Media3 ASS persistence with MPV, unified `renderCues` ASS check, wired `onQualityPreferenceChanged`, decoupled `ExtensionManager.signalScope`, unified Storage cache clear (`SeriesArtCache` + `episode_catalog_cache`), removed dead legacy SQLite cache methods (preserving schema v4 untouched), and delegated `parseEpisodeNumber` / `canResolveLegacyEpisode` / prefetch / EWMA to canonical owners.

### Verification

- `cargo test --manifest-path native/Cargo.toml --locked`: **83 unit tests**, **22 `extension_integration` tests**, **3 `zangetsu_integration` tests** passed (0 failed).
- `cargo clippy --manifest-path native/Cargo.toml --locked --all-targets -- -D warnings`: passed (0 warnings).
- `./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleRelease -PnativeAbi=arm64-v8a` (with temporary scratch Maven Central mirror init script): **BUILD SUCCESSFUL**, **114/114** Kotlin/JVM unit tests passed, Lint Debug & Release Lint Vital passed (0 errors).
- `scripts/verify-apk.sh STILL-Phase3-Final-ARM64-MPV.apk arm64-v8a`: **Verification successful** — v1/v2/v3 signed, 16 KiB `zipalign -P 16`, all 13 ARM64 `.so` libraries `ZIP_STORED` with 16 KiB ELF `LOAD` alignment and resolved `NEEDED` deps, `libmpv_still.so` absent, non-empty `assets/mpv/subfont.ttf` and `assets/mpv/cacert.pem`, and license assets verified.

### APK delivery

- **File**: `STILL-Phase3-Final-ARM64-MPV.apk` (`54,956,314` bytes, ARM64-v8a, R8 minified, resource-shrunk, Media3 ExoPlayer + Spyou-MPV 0.2.2)
- **Stripped `libnative_anime_core.so`**: `5,919,824` bytes (`5.65 MiB`)
- **SHA-256**: `a5fb72ab46436e82d30c8a6138983139e33476032d9215f58e7e2c51121b27a0`
- **MD5**: `a7ed87fcc37a4459cd4987deb5b7ed2b`
- **Download**: [STILL-Phase3-Final-ARM64-MPV.apk on Buzzheavier](https://buzzheavier.com/r47rj67yje8z) (expires `2027-01-03T13:35:00.479956Z`)
- **Signing**: Test-signed with a generated RSA-2048 keystore (`CN=STILL Test Build, O=STILL, C=US`, cert SHA-256 `87b433c2fbf6dea66c2bf2441e82bfd2ac25b2ce1926796799d9505c4d396e6d`). `STILL_KEYSTORE` is absent in this environment, so this build cannot upgrade differently signed installations in place.

### Remaining limitations

- Physical POCO X6 Pro device checks (120 Hz pacing, live codec switching, ASS visual rendering, thermal/battery, real cold-start TTFS/TTFF) were not executed in this remote environment.
- Zangetsu AniKoto v1.2.4 script source was unavailable (static audit referenced `Spyou/zangetsu-providers` v1.0.9); `aesCtrDecrypt`, cookie jar, external `extractVideo` extractors, and WebView/Cloudflare solver remain out of scope.
- `AniZipClient` stays in Kotlin as requested; Android SQLite (`still_local.db`, schema v4) remains the thin physical store under Rust domain policy.

## Subtitle Reliability Fix (`fix/subtitle-rendering-reliability`)

- **Base commit**: `81af9939b8f922c57004685f2bc2691e2476f35b` (`refactor/phase-3-completion`)
- **Scope**: Media3 ExoPlayer subtitle disappearance and Spyou-MPV dark/thick-outline/collapsed-spacing rendering regressions. Phase 3 backend, Zangetsu extensions, AniZip, networking/cooldown fixes, SQLite schema v4, and hardware video decoding remain intact.

### Root causes & fixes

- **Media3 ExoPlayer (subtitle disappearance & lifecycle)**:
  - **ASS-only stream track-type disable (`Playback.kt`)**: Removed the path in `applyPreferredSubtitleRole()` that called `setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)` when only ASS/SSA tracks existed and `autoSelectAssSubtitles` was false. Now only ASS groups are excluded via `TrackSelectionOverride(group, emptyList())` while `C.TRACK_TYPE_TEXT` remains enabled; exclusions automatically clear when `autoSelectAssSubtitles` turns on, on manual selection, or when non-ASS tracks appear.
  - **Preference & cue replay (`Playback.kt`, `PlaybackSession.kt`)**: Extended `LaunchedEffect` to re-run track selection and cue rendering on Media3 when subtitle style/prefs change. Cached `latestCueGroup` on `PlaybackSession` (reset on `retire()`), replayed it on overlay remount (instead of `media3Player?.currentCues`), and wired live `subtitleOverlayDiagnostics` (reporting the independent overlay `SubtitleView` rather than the intentionally hidden stock `PlayerView.subtitleView`).
  - **Subtitle pipeline correctness (`Playback.kt`, `PlaybackSession.kt`, `SubtitleProbes.kt`, `SubtitlePolicy.kt`, `PlayerControls.kt`)**: Fixed swapped `isAssOrSsaFormat` args in `renderCues`, removed double bottom-margin clamping on fraction-positioned dialogue cues, aligned Media3 `overrideMode` label to `"strip"`, clamped `ForwardingRenderer.render()` `positionUs >= 0L`, logged `subtitle-dropped` events for unresolved external tracks, appended live `subtitleEngineState` to diagnostics, passed `engineState` into `PlayerSubtitleStyleSheet`, increased sniff window from `512B` to `4096B`, added UTF-16LE/BE BOM decoding, and retried `403`/`405`/`416` `Range` probes without `Range`.
  - **Authoritative Rust policy (`native/src/playback_policy.rs`, `native/src/playback_tracks.rs`, `SubtitlePolicy.kt`)**: Fixed `"cc"` role matching to require ASCII word boundaries (preventing false positives on `"Accessible"`/`"Accent"`), stripped `#fragment` before `.ass`/`.ssa` suffix checks, updated `ExactRole`/`Secondary` selection to fall back to `label_language`, and delegated Kotlin `normalizeLanguage`, `classifyRole`, `isAssOrSsaFormat`, and `shouldPersistSubtitleSelection` to Rust.
- **Spyou-MPV (dark fill, heavy outline, collapsed word spacing across all formats)**:
  - **Video output & blending (`MpvFallback.kt`)**: Switched `DEFAULT_VO` from `"gpu-next"` (`libplacebo`) to classic OpenGL ES `"gpu"` (keeping `"gpu-next"` as `FALLBACK_VO`) to avoid Mali-G615 / Android 16 subtitle alpha/colorspace blending regressions. Explicitly set `blend-subtitles=no`, `sub-bold=no`, `sub-italic=no`, `sub-gray=no`, and `sub-spacing=0`.
  - **Balanced style defaults & alias fix (`MpvFallback.kt`)**: Removed the duplicate `"sub-shadow-color"` write (which aliases `"sub-back-color"` in `mpv v0.42.0-dev` and overwrote shadow/box alpha). Lowered heavy outlines/shadows (`3.0`/`2.0`) to balanced presets matching mpv defaults (`DropShadow`: `0.0`/`1.5`/`#80000000`; `Outline`: `1.5`/`0.0`/`#00000000`; `Both`: `1.5`/`1.2`/`#70000000`; `None`: `0.0`/`0.0`/`#00000000`; `background-box`: `0.0`/`4.0` matching mpv's `[sub-box]` profile).
  - **Fonts & fallback (`MpvFallback.kt`)**: Exported `PlusJakartaSans-Regular.ttf` alongside `PlusJakartaSans-SemiBold.ttf` (`SPACE = 0.175 em`) into `fonts/`, and generated an XML-escaped `fontconfig/fonts.conf` pointing to `/system/fonts/`, `/product/fonts/`, and `fonts/` with `Roboto`/`Noto Sans` aliases for `sans-serif` fallback (keeping `assets/mpv/subfont.ttf` intact).
  - **Engine lifecycle & diagnostics (`MpvFallback.kt`)**: Replaced unverified composite `sub-add` flags (`"select+forced"`, `"select+hearing-impaired"`) with `"select"`/`"auto"` (logging `errorString(rc)`), deferred `applySubtitleTrackPolicy` when `currentSubtitles` is non-empty, fixed `parseTrackList` passing `external-filename` as `uriPath`, made `secondarySubtitleId` `@Volatile`, switched post-init runtime options to checked `setPropertyString`, raised `MAX_RECENT_LOG_LINES` to `20`, and expanded readback verification (`sub-color`, `sub-outline-color`, `sub-outline-size`, `sub-pos`, `sub-ass-override`) with `#RRGGBB`/`#AARRGGBB`/`r/g/b/a` normalization.

### Verification (host vs packaging vs physical device)

- **Host (Rust)**:
  - `cargo test --manifest-path native/Cargo.toml --locked`: **84 unit tests**, **22 `extension_integration` tests**, **3 `zangetsu_integration` tests** passed (0 failed).
  - `cargo clippy --manifest-path native/Cargo.toml --locked --all-targets -- -D warnings`: passed (0 warnings).
- **Host (Kotlin / JVM & Lint)**:
  - `./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleRelease -PnativeAbi=arm64-v8a` (via temporary scratch Maven Central mirror init script): **BUILD SUCCESSFUL**, **119/119** JVM unit tests passed (0 failures, 0 errors, 0 skipped), `lintDebug` and `lintVitalRelease` passed.
  - Note: first Gradle invocation timed out after `lintVitalRelease`; second cached invocation completed cleanly in 5m 34s.
- **Packaging (`scripts/verify-apk.sh`)**:
  - `Verification successful` — APK Signature Scheme v2 verified (`apksigner`), 16 KiB `zipalign -P 16`, all 13 ARM64 `.so` libraries `ZIP_STORED` with 16 KiB ELF `LOAD` alignment and resolved `NEEDED` deps, `libmpv_still.so` absent, non-empty `assets/mpv/subfont.ttf` (`6,355,284` B), `assets/mpv/cacert.pem` (`200,116` B), license assets (`Apache-2.0.txt`, `GPL-3.0.txt`, `NOTICE.txt`, `PlusJakartaSans-OFL.txt`), and all font TTFs present.
- **Physical device (NOT executed in this remote environment)**:
  - POCO X6 Pro (Dimensity 8300 Ultra / Mali-G615 / Android 16 / API 36 / 120 Hz OLED) visual confirmation of Spyou-MPV white glyph fill, balanced outline, normal word spacing, and `sub-ass-override` toggle on SRT/VTT/ASS/SSA; Media3 continuous playback, seek, orientation/mini-player transitions, engine switching, and ASS-only track visibility remain pending on-device verification.

### APK delivery

- **File**: `STILL-Subtitle-Reliability-ARM64-MPV.apk` (`54,950,177` bytes / `52.4 MiB`, ARM64-v8a, R8 minified, resource-shrunk, Media3 ExoPlayer + Spyou-MPV 0.2.2)
- **Stripped `libnative_anime_core.so`**: `5,920,912` bytes (`5.65 MiB`)
- **SHA-256**: `255f56fd9c16f37c8fa91076ffdce3293753927b05a7f8cd65dfa91c8d7f11b7`
- **MD5**: `900f6a3b39835e25b4179afbece91e22`
- **Download**: [STILL-Subtitle-Reliability-ARM64-MPV.apk on Buzzheavier](https://buzzheavier.com/kh2r6cbj7b5r) (HTTP 201, expires `2027-01-03T14:54:26.993362Z`)
- **Signing**: Test-signed (APK Signature Scheme v2) with a generated RSA-2048 keystore (`CN=STILL Subtitle Reliability Test, O=STILL, C=US`, cert SHA-256 `1646876c2fec340025c3e3cad3f83cf39fd3b8fb7857a9c02e6afa3198a30643`) because `STILL_KEYSTORE` is absent in this environment. Cannot upgrade differently signed installations in place.

### Follow-up hardening (Media3 ASS fallback, Zangetsu plain-mode MPV, cross-origin headers & `zangetsu.zenkaii`)

- **Base commit**: `154be78f86ae8472ea28e8c671822082125f8973` (`fix/subtitle-rendering-reliability`)
- **Media3 subtitle disappearance**:
  - **ASS fallback selection (`native/src/playback_tracks.rs`, `SubtitlePolicy.kt`, `Playback.kt`)**: Added `is_ass` to `PlaybackSubtitleTrack` and `prefer_non_ass` to `choose_playback_subtitle`. Non-ASS tracks are still preferred when an equivalent language/role exists (and `default_track`/English non-ASS win before ASS when no preference is set), while ASS tracks are now selected as fallback on ASS-only streams (and single-track fallback when no preferred language is set) instead of leaving zero tracks selected. Removed `autoExcludedAssGroups` and empty `TrackSelectionOverride(group, emptyList())` exclusions from `Playback.kt`, and switched `applyPreferredSubtitleRole()` to `SubtitlePolicy.selectPreferredTrackOption(...)`. `overrideAssStyles = true` remains independent of track selection.
  - **Cross-origin external subtitle headers (`PlaybackDiagnostics.kt`, `Playback.kt`, `SubtitleProbes.kt`)**: Passed `isAuthorizedSubtitleHeader = isExternalSubtitle` in `resolvedMediaDataSource()` and `isAuthorizedSubtitleHeader = true` in `SubtitleProbes.probeScope()`. Tightened `PlaybackHeaderPolicy.shouldAttachHeader()` so authorized cross-origin HTTPS subtitle requests receive safe playback context headers (`Referer`, `Origin`, `User-Agent`, `Accept`, `Accept-Language`) while still blocking `Authorization`, `Cookie`, sensitive tokens, custom headers, and HTTPS→HTTP downgrades.
  - **Viewport reparenting, stale `onCues`, & non-destructive delay (`Playback.kt`, `PlaybackSession.kt`)**: Added `PlayerView.keepSubtitlesInViewport()` matching `Spyou/Zangetsu`'s `SubtitleViewport.kt` so `PlayerView.subtitleView` is reparented to the root `PlayerView` outside `AspectRatioFrameLayout`, applying pinch-zoom/pan strictly to `exo_content_frame` and keeping a persistent shadow layer `SubtitleView` for the `Both` preset. Guarded `onCues` with `loadGeneration != generation`. Removed destructive `media3Player?.seekTo(currentPosition)` on subtitle delay updates so `ForwardingRenderer` updates timing live without stalling playback or dropping active `TrackSelectionOverride`s.
- **Spyou-MPV fontconfig & Zangetsu plain-mode rendering (`MpvFallback.kt`, `Playback.kt`)**:
  - Set `FONTCONFIG_FILE` and `XDG_CACHE_HOME` via `android.system.Os.setenv(...)` **before** constructing `MPV(...)`.
  - Replaced `fonts-dir` with `sub-fonts-dir`, added `sub-font-provider=auto`, `sub-font-size=55`, and `sub-visibility` / `secondary-sub-visibility`.
  - Recorded pre-init `opt()` rejections in `initRejectedProperties`, merged them into `rejectedProperties`, expanded `SubtitleEngineAppliedState.verified` to check `sub-ass-override`, `sub-font`, `sub-scale`, `sub-color`, `sub-outline-color`, `sub-outline-size`, `sub-shadow-offset`, `sub-border-style`, `sub-back-color`, `sub-pos`, and `sub-delay`, and re-applied `applySubtitleStyleOnWorker()` after `MPV_EVENT_FILE_LOADED` / `sub-add`.
  - Adopted `Spyou/Zangetsu`'s `MpvEngine.kt` plain-mode rendering: when `overrideAssStyles = true` and the selected track is text (not bitmap PGS/VobSub/DVB/XSUB), set `sub-visibility=no`, observe `sub-text`, and render cues through a persistent Android `SubtitleView`. When `overrideAssStyles = false` or a bitmap subtitle is selected, clear plain cues and set `sub-visibility=yes` for native `libass` rendering.
- **`zangetsu.zenkaii` `NoSource` & compatibility fixes (`native/src/extensions/runtime.rs`, `native/src/extensions/zangetsu.rs`, `PlaybackSession.kt`)**:
  - Added safe minimal `globalThis.URL` (`protocol`, `hostname`, `host`, `port`, `origin`, `pathname`, `search`, `hash`, `href`, `searchParams.get/has`, `toString`) to QuickJS `TRUSTED_BOOTSTRAP_JS` so `zenkaii.js` `_resolveAcdn` unwraps direct CDN playlists instead of throwing `ReferenceError: URL is not defined`.
  - Bound `var __SOURCE_ID = __Z_SOURCE_ID;` inside the Zangetsu wrapper IIFE.
  - Scoped a temporary `globalThis.__settings[__Z_SOURCE_ID].audio = wanted` override around `getVideoSources()` (restored on resolve/reject without mutating persisted settings) so providers like `zenkaii.js` that ignore `opts.category` and read `__settings[SOURCE_ID].audio` return the requested `sub`/`dub` variant instead of failing `discovery.rs`'s strict audio filter.
  - Normalized subtitle URL suffixes (`.ass`/`.ssa` → `text/x-ssa`, `.srt` → `application/x-subrip`) ahead of defaulted `'vtt'` format strings in `__zNormalizeSubtitles`.
  - In `PlaybackSession.resolveProgressively()`, when `requiredProvider` yields no compatible candidate, recorded `required-provider-no-source` with the redacted provider outcome and surfaced its real `errorKind`/`errorMessage` when present instead of masking it behind generic `NoSource`.
  - *Note*: Upstream `MewtwoOP1/Mewtwo-repo` `providers/zenkaii.js` v1.4.1 hardcodes `dubCount: 0` in `_detailFromMedia`, and `zangetsu_avoids_redundant_dub_detail_and_caches_search` intentionally requires skipping redundant dub detail calls when `dubCount === 0`.

### Verification (follow-up)

- **Host (Rust)**: `cargo test --manifest-path native/Cargo.toml --locked` passed (**86 unit**, **22 `extension_integration`**, **4 `zangetsu_integration`**, `0` failed, including new `prefers_non_ass_when_equivalent_exists_and_falls_back_to_ass_when_only_format`, `falls_back_to_only_non_english_default_or_single_track_when_no_preference`, and `zangetsu_zenkaii_audio_scope_url_unwrap_and_ass_format_normalization`); `cargo clippy --manifest-path native/Cargo.toml --locked --all-targets -- -D warnings` passed (`0` warnings).
- **Host (JVM & Lint)**: `:app:testDebugUnitTest` passed (**120/120**, `0` failures, `0` errors, `0` skipped). Initial `:app:lintDebug` caught 6 `UnsafeOptInUsageError` annotations (`MpvFallback.kt` `Cue.Builder`, `Playback.kt` `PlayerView.subtitleView`), fixed with `@androidx.annotation.OptIn(UnstableApi::class)` / `@OptIn(UnstableApi::class)`; re-run `:app:lintDebug` passed (`BUILD SUCCESSFUL`, `0` errors). `:app:assembleRelease` (R8, resource shrinking, `lintVitalRelease`) succeeded prior to adding those two source-only `@OptIn` annotations.
- **Packaging (`scripts/verify-apk.sh`)**: `Verification successful` — APK Signature Scheme v2 verified (`apksigner`), 16 KiB `zipalign -P 16`, all 13 ARM64 `.so` libraries `ZIP_STORED` with 16 KiB ELF `LOAD` alignment and resolved `NEEDED` deps, `libmpv_still.so` absent.
- **Physical device**: **Not executed** in this remote environment; POCO X6 Pro (Android 16 / Dimensity 8300 Ultra / Mali-G615 / 120 Hz OLED) visual confirmation remains pending.

### Updated APK delivery

- **File**: `STILL-Subtitle-Reliability-ARM64-MPV.apk` (`54,950,177` bytes / `52.4 MiB`, ARM64-v8a, R8 minified, resource-shrunk, Media3 ExoPlayer + Spyou-MPV 0.2.2)
- **Stripped `libnative_anime_core.so`**: `5,926,800` bytes (`5.65 MiB`)
- **SHA-256**: `b60481b5da2dabeb1f90841ec2e358f62fc3656a1492e4c415aaea3f9628c0d3`
- **MD5**: `c3b64410691d278006d0b56795c2f3c4`
- **Download**: [STILL-Subtitle-Reliability-ARM64-MPV.apk on Buzzheavier](https://buzzheavier.com/z2g4pi0vnaqw) (HTTP 201, expires `2027-01-03T15:49:24.737711Z`)
- **Signing**: Test-signed (APK Signature Scheme v2) with the same RSA-2048 testing keystore (`CN=STILL Subtitle Reliability Test, O=STILL, C=US`, cert SHA-256 `1646876c2fec340025c3e3cad3f83cf39fd3b8fb7857a9c02e6afa3198a30643`); upgrades the previous `154be78` test build in place.

## Material 3 Expressive Redesign (`feat/complete-material-expressive-redesign`)

- **Original branch**: `main`
- **Baseline commit**: `f39ab1bb0b90d584e165e7ebba71a9ac249671ea` (`docs: add minimal Material 3 Expressive README`)
- **Inventory & architecture doc**: [M3E_REDESIGN_INVENTORY.md](M3E_REDESIGN_INVENTORY.md)

### Summary of changes

- **Colour Engine** (`StillSharedContracts.kt`, `StillDesignSystem.kt`, `AlphaBackdrop.kt`): Material You default on Android 12+ with `System` theme mode, harmonized **Periwinkle** fallback (`#C9BFFF` / `#E9B8D6` / `#B6C9F0`), curated pastel palettes (`Periwinkle`, `Sakura`, `Apricot`, `Ocean`, `Matcha`, plus optional legacy `Mint`), neutral AMOLED ladder (`#000000` → `#0B0B0B` → `#141414` → `#1E1E1E` → `#282828`), and solid tonal surfaces with Liquid Glass, blur, and decorative borders disabled.
- **Typography Engine** (`ui/theme/StillTypography.kt`, `res/font/google_sans_flex.ttf`, `assets/licenses/GoogleSansFlex-OFL.txt`): Official Google Sans Flex v6.000 (SIL OFL 1.1) with cached variable-axis `FontFamily` instances (`opsz`, `wdth`, `ROND`, `wght`) and presets (`Expressive`, `Editorial`, `Compact`, `System`). User subtitle rendering fonts remain untouched.
- **Motion Architecture** (`ui/motion/`): Dedicated native Compose spring, motion scheme, transition gate, GPU-only motion kit, 25-shape `MaterialShapes`/`Morph` catalog, hybrid ~120 Hz / ~60 FPS decorative frame pacer, shared transition keys, semantic throttled haptics, and motion preferences.
- **Branding & Splash**: Updated adaptive launcher icons (including Android 13+ monochrome), splash logo, and light/night splash themes to Periwinkle; wired `StillMotionGate` player coverage in `MainActivity.kt`.
- **UI & Player**: Upgraded floating tonal pill navigation (`AlphaChrome.kt`), Appearance settings with 3-dot palette harmony previews plus font and animation selectors (`AlphaSettings.kt`, `StillPreferences.kt`), removed remaining hardcoded mint/teal colors (`Catalog.kt`, `EpisodeBrowser.kt`, `StillBadges.kt`), solid tonal `MiniPlayer.kt` without decorative border, fixed side-panel landscape HUD centering in `computeLandscapeViewportGeometry()`, and ~60 FPS frame pacing in `WavyTimelineCanvas`.

### Verification

- **Rust**: `cargo test --manifest-path native/Cargo.toml --locked`: **86 unit**, **22 `extension_integration`**, **4 `zangetsu_integration`** passed (0 failed).
- **Android / Kotlin**: `:app:testDebugUnitTest` passed (**124/124**), `:app:assembleRelease -PnativeAbi=arm64-v8a` passed (R8 minified, resource-shrunk, `lintVitalRelease` passed).
- **APK Packaging**: `STILL_SKIP_MPV=0 ./scripts/verify-apk.sh STILL-Material-Expressive-ARM64.apk arm64-v8a` — **Verification successful** (16 KiB `zipalign -P 16`, v2/v3 signed, all 13 ARM64 `.so` libraries `ZIP_STORED` with 16 KiB ELF `LOAD` alignment and resolved `NEEDED` deps, including full Spyou-MPV `0.2.2` runtime).
- **Physical device**: **Not executed** in this remote environment; POCO X6 Pro (Dimensity 8300 Ultra / Android 16 / 120 Hz OLED) visual, 120 Hz frame pacing, live codec switching, and ASS subtitle checks remain pending on-device verification.

### APK delivery

- **File**: `STILL-Material-Expressive-ARM64.apk` (`56,557,827` bytes / `53.9 MiB`, ARM64-v8a, R8 minified, resource-shrunk, Media3 ExoPlayer + Spyou-MPV 0.2.2)
- **SHA-256**: `c5c8b4d1edbba6daf331afefc15347f3fb260fcce127752b00b0abdbdfecd937`
- **MD5**: `8c1dc8c333b8089e62854b5d9ea01ba2`
- **Download**: [STILL-Material-Expressive-ARM64.apk on Buzzheavier](https://buzzheavier.com/1hpyum2t1mga) (HTTP 201, expires `2027-01-04T22:30:02.620674Z`)
- **Signing**: Test-signed with a generated RSA-2048 keystore (`CN=STILL M3E Redesign Test, O=STILL, C=US`) because `STILL_KEYSTORE` is absent in this environment. Cannot upgrade differently signed installations in place.


