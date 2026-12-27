# Implementation progress

## Playback overhaul

Branch `codex/playback-overhaul` starts at `2956e9a1c940bdeee38c0ac3e98e7408992f433b`, verified as the current remote `agy/extension-system` head. The remote `main` baseline is `59c8e239362baabff28d46f4f4ddd78b43374be6`.

### Checkpoint 1 — Playback ownership and transport diagnostics

- The catalog previously lost its in-memory playback request when fullscreen recreated the activity. The activity-scoped playback model now retains the session, engine, and source across activity recreation. The surface binds and unbinds separately. Backgrounding pauses playback and preserves intent. Closing the player restores the previous requested orientation.
- Updating the selected source after initial discovery previously invalidated the engine effect. Engine transitions now run from explicit episode, source, retry, and engine commands. The state handle stores episode identity, playback preferences, provider preference, and resume position. Signed media URLs and request headers stay in memory.
- Media3 reports nested HTTP status and redacted exception types. Rejected authorization and protected streams suppress automatic engine fallback. Libmpv uses redacted failure categories and native error codes. Sources that depend on origin-scoped headers use Media3 request handling.
- Added synthetic HLS and DASH alongside the existing two MP4 fixtures. The emulator smoke script checks moving frames, captions, seek and episode switching, and tests the same paused position and engine through repeated fullscreen and background round trips.
- Local Android compilation and all 35 Kotlin unit tests passed. FFmpeg decoded audio and video from the MP4, HLS and DASH fixtures before Android runtime testing.
- Baseline Rust tests at `2956e9a` passed locally (40 unit and four integration). The existing baseline ARM64 APK artifact checksum verified, and its unchanged native libraries were reused for this checkpoint. [Baseline ARM64 run](https://github.com/frmewtwo/Native-Anime-Android/actions/runs/52100364585) · [Baseline emulator run](https://github.com/frmewtwo/Native-Anime-Android/actions/runs/52108974917)
- Read current Zangetsu scheduler and playback resolver, Nuvio CMP player and Android runtime, CloudStream provider API and plugin manager, Aniyomi extension loader and manager, and Next Player controls and player model. The maintained Next Player repository is `anilbeesetti/nextplayer`. The official Android lifecycle, saved-state, Media3, Compose performance, Macrobenchmark, Perfetto FrameTimeline, Tokio, Reqwest, QuickJS-NG and rquickjs references informed the implementation and verification plan.

### Checkpoint 2 — Extension workers and progressive playback

- Added up to three independently scheduled QuickJS OS threads. Provider-affine leases bound work to a thread, preserve warm context state, and keep provider operations serialized. Worker statistics report calls actually executing. Queued cancellation, interruption, bounded host work, and timer and HTTP cancellation release worker and network capacity.
- UniFFI emits validated batches as each provider finishes. Playback prepares from the first suitable batch, and slower batches can populate the source list. Availability and Watch share cached provider mappings and episode lists. The pipeline carries title hints, format, year, strict audio preference, and explicit identity for duplicate episode numbers. Retry bypasses the short-lived stream cache.
- Details checks two providers at a time, renders cached availability immediately, and coalesces repeated requests. Extension playback and memory-pressure coordination runs off the UI thread. Startup retains the existing lazy extension initialization and the catalog library path. QuickJS contexts are capability-restricted execution environments. Hardware and process-isolation benchmarks remain pending.
- Local Rust formatting, clippy, 41 Rust unit tests, five integration tests, regenerated bindings, and 35 Kotlin tests passed. The deterministic overlap test held a preferred provider's HTTP response and verified that a second worker returned a valid source before release. It also verified memory-pressure eviction.
- Ten Cloud host fixture runs measured warm JS calls at p50 0.310 ms and p95 3.942 ms, and cached episode/source lookup at p50 0.060 ms and p95 0.125 ms. The starting branch records single samples of 0.604 ms and 0.143 ms on a different host, so these results do not establish a comparable speedup. Physical startup, first-frame latency and 120 Hz frame timing remain unmeasured.
- The baseline emulator booted and launched the app, then Android's first-use fullscreen dialog covered the UI and blocked the first-frame assertion. The checkpoint APK at `c47d204` verified its debug signature and ZIP and native ELF alignment. Lint flagged the activity cast and `008e532` switched both playback entry points to the activity composition local. `32741de` handles the specific Android fullscreen dialog in the smoke harness. [Baseline runtime log](https://github.com/frmewtwo/Native-Anime-Android/actions/runs/52108974917)

### Checkpoint 3 — STILL Cinema

- Added a compact title, source, and options header. Portrait uses a four-action bottom row and landscape groups episode and track controls separately from fullscreen and next. Video remains the focus, with an expressive play/pause button and wavy timeline.
- The source sheet shows usable sources progressively with provider, server, audio and quality labels. Pending and unsuccessful providers have distinct states. Selecting a source or asking to try a provider preserves the current playback position.
- Options include speed, screen fit, quality, engine, subtitle appearance, screen lock and the previous episode. Audio and subtitles share a primary control. Modal sheets suppress background gestures and pause control auto-hide.
- All 36 Kotlin tests passed. The player smoke script checks the new audio and subtitles control, preserves playback state across repeated fullscreen, background and font-scale changes, and captures portrait, landscape, large-text and options views when Android runtime verification is available.
- The corrected emulator workflow did not start. GitHub's check annotation reports failed recent account payments or an insufficient spending limit. This workspace has no Android emulator or KVM. [Blocked check](https://github.com/frmewtwo/Native-Anime-Android/actions/runs/52111824487/job/161136392157)

### Checkpoint 4 — Signed ARM64 validation

- The final minified smoke APK was built from `1d9d80b27f7f16befcdd25618d01d3b68a941a1f`, which is embedded in its version-control metadata. The artifact is Android debug-signed and installs as `dev.nativeanime.alpha.smoke`. Its SHA-256 is `5b9e769cf368e9a518c187c4099fc5965fe36672db3ac643322e00e90d2d7607`.
- Passed 46 Rust tests, Kotlin binding generation, 36 Kotlin tests, and Android smoke lint with zero errors. APK signature, ZIP alignment, and 16 KiB ELF load alignment and dependencies passed for all 13 ARM64 libraries. The updated Rust library was cross-compiled and the previously verified libmpv and FFmpeg libraries were reused.
- Host runtime verification used the native Rust library and generated JVM bindings. The Kotlin callback received the fast provider's validated HLS fixture at 21 ms while the slow fixture finished at 616 ms. This measures delivery of a synthetic source in the host process. FFmpeg also decoded audio and video from the synthetic MP4, HLS, and DASH fixture files.
- The first checkpoint's emulator run received the native binding protocol on 16 KiB Android. Its first-frame UI check was blocked by Android's immersive education dialog. A subsequent workflow containing the dialog-handling fix was refused before runner allocation because of the account's payment or spending-limit configuration. [First checkpoint runtime](https://github.com/frmewtwo/Native-Anime-Android/actions/runs/52110325429) · [Blocked runner](https://github.com/frmewtwo/Native-Anime-Android/actions/runs/52111824487/job/161136392157)

### Remaining Android acceptance checks

1. Run the existing `phase-0.yml` emulator-only dispatch from the feature branch when runner access resumes. It reuses the synthetic assets and `scripts/smoke-android.sh` for moving video, captions, seeking, episode and engine transitions, repeated fullscreen rotation, and background/foreground checks. Collect the portrait, landscape, controls and large-text screenshots from the emulator evidence artifact. The exact starting branch's playback screenshots need a separate baseline capture.
2. On the POCO X6 Pro, verify audible audio, both engines, source and track switching, process recreation, auto-next, orientation restoration, and app behavior at 120 Hz. Compare cold and warm startup, First Frame and FrameTimeline at the same settings against `main` and `agy/extension-system`. CPU and memory soak tests and a measured comparison with extension process isolation remain open.
3. Verify authorized live providers separately from fixture results, including origin-scoped headers, redirects, external subtitles, expiry and access rejections. Scoped-header sources currently require Media3. The legacy AniKoto interface needs an authorized direct media contract for native playback.

## Phase 0 — Native Foundation

The independent project has a Kotlin/Compose shell, a Rust library, UniFFI Kotlin binding generation, and a minified ARM64 smoke build workflow. The shell displays the result of a real native call. The instrumentation test checks that Kotlin coroutine cancellation drops the Rust future. This is a foundation check for the future provider path.

| Gate | Status |
| --- | --- |
| Approved plan and phase order | Updated in PLAN.md |
| Gradle wrapper verification | Wrapper JAR matched the published Gradle SHA-256 |
| Rust host checks | Formatting, Clippy, and locked Cargo test command passed on the retried run |
| Gradle configuration | Gradle 9.6.0 offline help passed from Android |
| Kotlin and Jetpack Compose compilation | Passed in the minified ARM64 build's Kotlin compilation task |
| ARM64-v8a Rust and UniFFI code generation | Passed in CI |
| Android lint | Passed in the ARM64 build |
| ARM64 APK signing and ELF/ZIP 16 KiB checks | Passed for all three packaged native libraries |
| Runtime native round trip | Passed on the Android 16 x86_64 emulator with 16 KiB pages |
| Instrumented cancellation test | Retained for the debug test variant outside the minimum release gate |
| POCO install and 16 KiB runtime | Pending physical/emulator evidence |
| User-facing artwork and playback | Later phases |

### Build evidence

- The private repository is `frmewtwo/Native-Anime-Android`. The Android smoke package uses the provisional namespace `dev.nativeanime.alpha` and a separate debug-signed smoke application ID. The release identity and alpha signing key remain owner decisions.
- The first runner lacked `sdkmanager` on its path. CI now explicitly provisions pinned Android command-line tools. The retried run passed SDK and NDK setup. [First run](https://github.com/frmewtwo/Native-Anime-Android/actions/runs/51840662006) · [Retried run](https://github.com/frmewtwo/Native-Anime-Android/actions/runs/51840784347)
- Host UniFFI Kotlin generation ran successfully in the retried build. Cargo NDK then treated the short API selector as a package selector. The native build now sets `CARGO_NDK_PLATFORM=28` and uses the same NDK path in both Android NDK environment variables.
- Gradle on Android exposed a source-directory DSL incompatibility. The source set now uses concrete paths for generated Kotlin and JNI libraries. A local offline Gradle configuration check passed with both registers. Current CI builds the minified ARM64 artifact and uses an Android 16 x86_64 image with an explicit 16 KiB page size check for the native test. [Current run](https://github.com/frmewtwo/Native-Anime-Android/actions/runs/51842019779)


## Independent AniKoto source check

| Path | Observed evidence | Remaining gate |
| --- | --- | --- |
| Public AniKoto API | Current docs describe a server-side recent catalog and series-by-ID API with episode embeds. They give no verified direct-native track or media contract. [API docs](https://anikotoapi.site/) | Operator approval for direct Android use, explicit native stream and request contract, and a playable fixture. |
| Owner's existing source | The identified owner repository contains a dedicated JavaScript provider and provider tests at the pinned revision. Its code distinguishes sub/dub, enumerates episodes and attempts resolution through multiple external steps. Local Th3-Anime-Fresh notes record successful HTTP responses and explicitly leave player runtime unverified. [Owner source](https://github.com/frmewtwo/mewtwo-repo/blob/5b77183a0da63a913e5869e908a6c78fc4fe1c8c/providers/anikoto.js) | Verify ownership/permission for the integration and authorized native transport. Measure actual requests, track support, resolution timing and playback only against approved fixtures. |
| Zangetsu Desktop | Local revision `81a87f4` treats AniKoto as a provider within a shared JS scheduling/resolution path and includes fake-repository source matching tests. This provides reference behavior for timeouts and preventing stale results. | The Desktop runtime and source registry establish no Android-native playback or permitted origin contract. |
| Built-in Rust adapter | The approved plan defines the narrow boundary. Endpoint behavior and performance require a permitted API or approved direct integration. | Compare eligible paths on identical authorized fixture episodes. No live playback or provider winner has been established. |

The original Alpha 04 references are still missing from the shared workspace. Functional implementation can proceed as dependency gates pass.

### Remaining minimum foundation gates

The ARM64 build completed Rust compilation, binding generation, and Kotlin/Compose compilation. R8 stopped before packaging on four desktop AWT references from JNA. Commit `73673d1` suppresses those four warnings only. The next run verifies APK assembly/signing, 16 KiB ELF/ZIP alignment, and a real Kotlin-to-Rust call with the smoke test. MPV/FFmpeg, performance benchmarks, Baseline Profiles, advanced caching, production optimization, and UI polish are outside this phase. [Build that exposed R8 failure](https://github.com/frmewtwo/Native-Anime-Android/actions/runs/51842019779) · [Corrected build](https://github.com/frmewtwo/Native-Anime-Android/actions/runs/51843019207)

The smaller emulator partition and unused-NDK cleanup resolved the hosted runner's disk failure. The Android 16 emulator booted and passed the `PAGE_SIZE = 16384` assertion. The production app variant passed R8 on that runner. Instrumentation APK shrinking exposed two absent AndroidX Test annotations, so the test configuration now supplies the Error Prone annotations jar. The ARM64 packaging job assembles only the APK it publishes. The current run checks both artifacts on the same revision. [16 KiB boot and test build log](https://github.com/frmewtwo/Native-Anime-Android/actions/runs/51843580433) · [Current ARM64 and smoke run](https://github.com/frmewtwo/Native-Anime-Android/actions/runs/51845432233)

The ARM64 job produced a 2 MiB minified APK at `11a9d7a`, signed with the CI smoke key. APK signature and ZIP alignment passed. ELF checks passed for the Rust core, JNA dispatch and AndroidX graphics path library. The downloaded APK matched the published checksum. The POCO has yet to run this build. The minimum runtime gate now installs the minified emulator variant, launches it, and asserts the UI received protocol 1 from a real Rust call. This avoids shrinking a second app solely to host the test harness. [Verified ARM64 artifact](https://github.com/frmewtwo/Native-Anime-Android/actions/runs/51845432233) · [Direct native smoke](https://github.com/frmewtwo/Native-Anime-Android/actions/runs/51900632760)

**Phase 0 complete.** The direct smoke job installed and launched the minified app and observed Kotlin receive protocol 1 from Rust. The ARM64 artifact already passed build, signing, and both alignment checks. The physical POCO install remains a separate device check. [Passing runtime smoke](https://github.com/frmewtwo/Native-Anime-Android/actions/runs/51900632760)

## Phase 1 — Metadata and Images

Started with the Rust AniList discovery request and response model. The same GraphQL document used in the code returned 20 trending summaries and 20 seasonal summaries from AniList, with no GraphQL errors. The model preserves unknown counts, years and ratings and distinguishes GraphQL errors from empty shelves. Android catalog integration, search/details, and TMDB artwork are pending. Phase 0's APK remains the verified installable foundation.

The Android catalog now loads AniList discovery, paginated search, details, related seasons and numbered episodes through UniFFI. Optional TMDB artwork uses an on-device Keystore-protected token, official image sizes and conservative identity matching. Reviewed backdrops, logos and nontrivial season locators require verified entries in `native/src/reviewed_artwork.json`. Artwork failures leave catalog navigation available. TMDB live verification still needs an authorized token and reviewed hero assets. Validated automatic matches are cached in-process.

The ARM64 phase build passed five Rust tests, Clippy, Android Lint, signing and 16 KiB ELF/ZIP alignment. The local APK matched its checksum. [ARM64 verification](https://github.com/frmewtwo/Native-Anime-Android/actions/runs/51908410679)

The Android 16 emulator passed the minified Kotlin–Rust bridge check in 16 KiB mode and loaded the live AniList Home catalog. Live TMDB artwork and the POCO install remain unverified. [Android smoke verification](https://github.com/frmewtwo/Native-Anime-Android/actions/runs/51910513118)

## Phase 2 and Phase 3 — still.

On the POCO X6 Pro, the owner verified launch, discovery and search. Poster loading was limited to the first Home items. Visible Home and Search rows now start cancellable, coalesced artwork requests. AniList supplies identity and TMDB supplies image assets. The matcher accepts corroborated TV season premieres, including upcoming seasons with sufficient evidence. Shared split-cour episode offsets still need reviewed mappings.

The owner-provided Alpha 09 HTML is preserved unchanged in design/reference. The native palette and launcher icon now use that reference. Full navigation, blur and visual refinement are scheduled after the playable path.

Live AniKoto remains gated. The supplied API still documents embeds and recommends server-side integration. The previously inspected sources establish neither an operator-authorized direct Android stream contract nor a playable authorized fixture. No provider bypass or replacement was added.

The Media3 path runs clearly labeled synthetic QA episodes and implements a shared player surface, seek, alternate audio and subtitle selection, episode switching, resume and lifecycle release. The 9.4 MiB ARM64 QA APK built, passed signing and 16 KiB checks, and matched its download checksum. CI passed the native bridge and live catalog smoke, then lost the player after the host AVC decoder failed to initialize. Emulator-only codec selection now prefers guest software decoders. The owner confirmed working playback on the POCO X6 Pro using the ARM64 QA APK. The decoder type, seeking, audio and subtitle switching, resume, and live AniKoto playback were not confirmed by that report. [ARM64 build and first smoke](https://github.com/frmewtwo/Native-Anime-Android/actions/runs/51915029400) · [Playback rerun](https://github.com/frmewtwo/Native-Anime-Android/actions/runs/51916517774)

Android 16 emulator playback passed with guest decoders. Media3 rendered the synthetic video and WebVTT cues, exposed the audio controls, sought forward, and switched to the second episode. The physical decoder type and actual audio-track switching remain unverified. [Passing playback smoke](https://github.com/frmewtwo/Native-Anime-Android/actions/runs/51916517774)

## Alpha 09 native catalog and playback performance

The reviewed Sol cache patch is integrated at `c76bbd2`. AniList discovery and Details cache for 15 minutes on disk, and searches reuse a small one-minute in-memory cache. TMDB artwork and verified identities survive restarts. Cache files have versioned keys, expiry, atomic replacement and disk limits. Identical cold artwork and catalog reads share a request gate. Service cooldowns retain the longest deadline, and transient read failures get one retry within a single queued request budget.

The native catalog now has Alpha 09 floating navigation, Home and Details hero layouts, Search, compact episodes and a source sheet. Shelf prefetch is limited to one upcoming poster and cancels on viewport changes. Android 16 requests an adaptive high frame rate while catalog lists scroll, then restores the prior preference. Supported devices can blur the bounded source sheet. Media3 position updates are isolated to the timeline, and playback has speed, fit and language controls. Exact visual parity, blur equivalence and frame pacing still need physical measurements.

Nine Rust tests and seven host JVM cache and cancellation checks passed. Rust formatting and Clippy passed. AniKoto remains gated by the operator-approved native contract and authorized test episode in PLAN.md. The MPV bridge, validated fallback and production signing remain open.

The minified ARM64 QA APK at source commit `05034fd` is in `artifacts/still-05034fd/`. Android lint passed with 15 warnings and no errors. The APK signature and 16 KiB ZIP and ELF alignment verified for all three native libraries. The built APK contains the final poster-expiry fix and the existing synthetic playback fixtures. This local QA build used the Android SDK and Termux ARM64 tools, including Rust 1.100.1 for the native library. Its QA signing certificate differs from the Phase 3 CI APK. Device launch and playback verification are pending. Private release signing reads the owner-provided `STILL_KEYSTORE`, `STILL_KEYSTORE_PASSWORD`, `STILL_KEY_ALIAS` and `STILL_KEY_PASSWORD` environment variables.

## Cloud Handover (`agy/cloud-handover`) — 2026-12-26

Paused local development to migrate to the Antigravity Cloud Android environment (Codex quota exhausted). This branch (`agy/cloud-handover`) starts from `main` at `7a8a048` (which is 21 commits ahead of `origin/main` and matches `origin/qa/alpha09-artwork-7a8a048`) and adds the in-progress UI, playback, and performance refinements plus rendered Alpha 09 reference screenshots. Do **not** merge into `main` until verification passes.

### Design & Provider Invariants (preserve verbatim)

- **Design, logo & branding:** Preserve exact Alpha 09 dark palette (`#12181B` background, `#20292D` panel, `#C4E7DE` accent), `still.` wordmark, launcher icon (`app/src/main/res/drawable/still_icon.xml`), floating rounded bottom navigation, and pill split-corner hero actions.
- **Design references in repo:**
  - `design/reference/alpha-09.html` (authoritative Alpha 09 HTML prototype)
  - `design/reference/alpha09-screens/{home,detail,player,search,settings}.png` (rendered reference screenshots copied from local `artifacts/alpha09-reference/`)
- **Artwork provider:** AniList is the **default** metadata and artwork provider (covers/banners render directly without any API key). TMDB is **optional** behind a user-supplied, Keystore-protected API token and verified identity matching (`native/src/artwork.rs`, `native/src/reviewed_artwork.json`).

### Completed & Included on This Branch

1. **Prior committed work (`c76bbd2..7a8a048`, 21 commits ahead of `origin/main`):**
   - Bounded persistent disk/in-memory caching for AniList discovery/Details (15 min disk, 1 min in-memory search) and TMDB identities/artwork, single-flight coalescing, offline cache fallback, and credential-scoped TMDB cache isolation (`native/src/cache.rs`, `native/src/anilist.rs`, `native/src/artwork.rs`, `native/src/network.rs`).
   - AniList artwork exposed and rendered by default; optional TMDB token validation & credential UI (`AlphaSettings.kt`, `ArtworkCredential.kt`).
   - Alpha 09 floating navigation, Home & Details hero layouts, Search, compact episodes, source sheet, Android 16 scroll frame-rate hint (`CatalogFrameRate.kt`), and bounded frosted blur.
   - Shared `PlayerTransport` interface decoupled from Media3 (`PlayerTransport.kt`), Alpha 09 player overlay/sheets (`PlayerControls.kt`), isolated 4 Hz timeline state, speed/fit/language controls, retry ceiling, and safe surface detach before `ExoPlayer.release()`.
   - Private release signing support via `STILL_KEYSTORE`, `STILL_KEYSTORE_PASSWORD`, `STILL_KEY_ALIAS`, `STILL_KEY_PASSWORD` (`app/build.gradle.kts`).
   - Emulator smoke script updated to capture live Home/Details/Search/Settings/Player screenshots and verify default AniList artwork (`scripts/smoke-android.sh`, `.github/workflows/phase-0.yml`).

2. **New changes committed in this handover (compiled & R8-minified locally; lint/runtime verification pending):**
   - `StillApplication.kt` + `AndroidManifest.xml`: Configured Coil 3 `SingletonImageLoader.Factory` with `PLAN.md` §9 budgets (24 MiB memory / 96 MiB disk standard; 12 MiB / 48 MiB low-RAM) and `onTrimMemory` cleanup at `TRIM_MEMORY_BACKGROUND`.
   - `AlphaBackdrop.kt`: Switched navigation blur mask to `drawWithCache` to avoid per-frame `Path` allocations during scrolling.
   - `AlphaSheet.kt`: Constrained bottom sheets to `widthIn(max = 560.dp)` centered horizontally for landscape/wide screens.
   - `AlphaSettings.kt`: Added `Side gestures` toggle (`side_gestures`, default `true`) in `Controls` and displayed live Coil artwork disk cache usage on `Storage` (refreshed after clearing).
   - `Catalog.kt`: Moved `GraphicsLayer` `renderEffect`/`colorFilter` setup into `LaunchedEffect`; computed Search thumbnail pixel width once outside `LazyColumn`; added `24.dp` bottom padding on Details `LazyColumn`; added `format · year` metadata line on `RelatedAnime` cards; replaced `height(heroHeight)` + `Spacer(weight(1f))` inside `LazyColumn` with `heightIn(min = heroHeight)` + `Alignment.TopStart`/`BottomStart` so short landscape screens do not clip hero content.
   - `PlayerTransport.kt`, `Playback.kt`, `PlayerControls.kt`:
     - Added `bufferedPositionMs: MutableLongState` updated in listener events and the 4 Hz loop; rendered buffered progress track inside isolated `PlayerTimeline`.
     - Persisted `fitMode` changes from `PlayerOptionsSheet` into `playback_settings` (`"fit"`).
     - Re-applied `subtitleView` fractional text size in `AndroidView.update`, set drop-shadow caption style, and lifted bottom padding when controls are visible.
     - Added 3 s auto-hide for player controls during uninterrupted playback (suspended when paused, buffering, error, before first frame, locked, sheet open, scrubbing, or TalkBack touch exploration).
     - Added double-tap left/right (±10 s seek) and side-region vertical drags for window brightness (left, restored on exit) and media volume (right, min ±1 step), respecting `side_gestures`, `locked`, touch slop, axis lock, and 24 dp back-gesture edge exclusions.
   - `scripts/smoke-android.sh`: Added `ensure_controls` helper so emulator taps reveal controls cleanly if the 3 s auto-hide fires between `uiautomator dump` calls.

### Build, Test & CI Status at Handover

- **Local build (canceled on handover):** `:app:compileSmokeKotlin` passed with **0 errors** (6 deprecation/nullability warnings listed below), and `:app:minifySmokeWithR8` and `:app:lintVitalAnalyzeSmoke` completed. The Gradle run was stopped during `:app:generateSmokeLintReportModel` when pausing development, so the APK assembly, `:app:lintSmoke`, and `scripts/verify-apk.sh` for the **new handover edits** have **not** finished yet.
- **GitHub Actions run `51947098839` (on `qa/alpha09-artwork-7a8a048`, before handover edits):**
  - URL: https://github.com/frmewtwo/Native-Anime-Android/actions/runs/51947098839
  - Status at handover: `in_progress` — SDK/NDK, Cargo NDK, x86_64 bindings, and `Assemble minified emulator APK` succeeded; `android-emulator-runner` was running. No failures reported so far.
  - Note: `Minified ARM64 APK` job was skipped on that branch push event (it runs on `main` pushes, PRs, or `workflow_dispatch` with `run_arm64: true`).
- **Last verified local ARM64 APK:** `artifacts/still-05034fd/still-05034fd-arm64-qa.apk` (built from `05034fd`, excluded from git via `.git/info/exclude`). Passed lint (0 errors, 15 warnings), signature, and 16 KiB ZIP/ELF alignment.
- **Prior verified Rust/JVM checks (before Kotlin-only handover edits):** 9 Rust tests, `cargo fmt --check`, `cargo clippy -- -D warnings`, and 7 host JVM cache/cancellation checks passed on the `native/` revision `1d021b6` (unchanged by this handover).

### Known Warnings & Potential Bugs to Check

1. **Compiler warnings from `:app:compileSmokeKotlin`:**
   - `Playback.kt:598`: unnecessary safe call on non-null `WindowInsetsControllerCompat`.
   - `AlphaSettings.kt:369,371` and `Catalog.kt:651`: deprecated `BasicTextField(value=...)` / `PasswordVisualTransformation` / `VisualTransformation` (Compose Foundation 1.13.1).
   - `PlayerControls.kt:870`: deprecated `Slider(value=...)` overload (Material 3 1.5.0).
2. **Unverified runtime behavior of handover edits:**
   - `AlphaHero` layout with `Alignment.BottomStart` + `heightIn(min = heroHeight)` inside `LazyColumn` needs visual verification in both portrait and landscape (especially checking artwork/title spacing when `heroHeight` is short).
   - Double-tap + vertical drag `pointerInput` coexistence with player buttons and system back-gesture edges needs physical/emulator verification; note `detectTapGestures(onDoubleTap = ...)` adds ~300 ms tap-toggle latency by design.
   - `PlayerTimeline` buffered bar sits inside `Box` behind `Slider` with `padding(horizontal = 8.dp)` — verify thumb/track visual alignment on device.
   - `onTrimMemory` clearing memory cache at `TRIM_MEMORY_BACKGROUND`: confirm quick app switching does not cause distracting poster reloads.
   - Auto-hide 3 s timer + `ensure_controls` in `scripts/smoke-android.sh` has not been run on the emulator yet.

### Blockers

- **Live AniKoto playback remains gated** (see `PLAN.md` §6): requires an operator-approved direct Android media contract and authorized test episode. Do not bypass, proxy, scrape embeds, or swap in unauthorized providers.
- **Production release signing:** owner-supplied keystore environment variables (`STILL_KEYSTORE`, `STILL_KEYSTORE_PASSWORD`, `STILL_KEY_ALIAS`, `STILL_KEY_PASSWORD`) are required for a release-signed APK.
- **Physical device verification:** POCO X6 Pro runtime check of the latest APK (first-frame, hardware decoder type, seeking, audio/subtitle switching, gestures, frame pacing, RAM/PSS, and 16 KiB execution).
- **Optional TMDB live verification:** requires an authorized TMDB API token and reviewed hero assets in `native/src/reviewed_artwork.json`.
- **Phase 5 libmpv fallback:** not started; native build recipe, licensing review, and fallback validation remain open.

### Exact Next Steps for Cloud Agent

1. Check completion of GitHub Actions run `51947098839` (`gh run view 51947098839`) and download/inspect `emulator-alpha09-screens` against `design/reference/alpha09-screens/`.
2. Checkout `agy/cloud-handover` and trigger CI (or open a draft PR / run `workflow_dispatch` on `agy/cloud-handover` with `run_arm64: true` and `run_emulator: true`) to verify:
   - Rust checks (`cargo fmt --all --check`, `cargo clippy --locked --all-targets --all-features -- -D warnings`, `cargo test --locked`)
   - `:app:assembleSmoke :app:lintSmoke` + `scripts/verify-apk.sh` (signing + 16 KiB ZIP/ELF alignment)
   - `scripts/smoke-android.sh` (including new `ensure_controls` helper and captured screenshots)
3. Inspect the new emulator screenshots side-by-side with `design/reference/alpha09-screens/` and fix any visual spacing issues (especially `AlphaHero`, `PlayerTimeline` buffered track, and landscape `AlphaSheet`).
4. Clean up the minor `WindowInsetsControllerCompat` warning in `Playback.kt` (and optionally migrate deprecated `BasicTextField` / `Slider` only if low-risk).
5. Remaining planned work after verification:
   - Room persistence for Continue Watching / episode progress (currently `SharedPreferences`) and durable validated artwork mappings (`PLAN.md` §4).
   - Macrobenchmark / Baseline Profile generation (`:benchmark` module) and performance measurements against `PLAN.md` §9 budgets on POCO X6 Pro.
   - Live AniKoto integration once the operator contract gate is unblocked.
   - Phase 5 libmpv bridge & compatibility fallback (only after ExoPlayer slice and native/licensing review pass).
   - Keep `main` unmerged until reviewed and approved by the owner.

### Exclusions Confirmed

- `.gemini/` (local agent config), `/artifacts/` (local APKs & scratch dumps), `native/target/`, `.gradle/`, `.kotlin/`, `**/build/`, `local.properties`, and all `*.jks`/`*.keystore` files are **not** committed on this branch.
- Secret scan on staged/unstaged handover diffs returned no matches.

## Cloud-Local Verification & Fixes (`agy/cloud-handover`) — 2026-12-26

Switched routine development/builds to the cloud-local Linux VM (`4` cores, `15 GiB` RAM, `84 GiB` free disk; no `/dev/kvm`, so emulator smoke stays on GitHub Actions). Persistent setup is captured in `/home/antigravity/env-setup.sh` (Android SDK 37.1, Build Tools 36.0.0, NDK r28c, Rust Android targets, `cargo-ndk 4.1.2`, `ffmpeg`, local Google Maven Central mirror init script to avoid shared-IP `429` limits).

### Changes Committed After Handover (`552b68f`)

1. **`1403e18` — Alpha 09 parity, timeline track, landscape width, smoke timeout:**
   - `Catalog.kt`: Fixed Home hero `Details` button to use the secondary right-rounded split pill with trailing chevron when `Watch` is present (and full pill rounding when solo), matching `design/reference/alpha09-screens/home.png`. Added `year · genre` on Home shelf cards and `year · genre / genre` on Search rows.
   - `native/src/anilist.rs`: Added `genres` (`#[serde(default)]`) to `AnimeSummary`, `DISCOVERY_QUERY`, and `SEARCH_QUERY` (preserving AniList as default and TMDB as optional). `cargo fmt --all --check && cargo test --locked` passed (`10/10`).
   - `PlayerControls.kt`: Drew the full inactive track and buffered segment in one aligned `Canvas` behind a transparent `Slider` inactive track.
   - `AlphaSettings.kt`: Centered and constrained Settings list width to `680.dp` on wide/landscape screens.
   - `Playback.kt`: Removed unnecessary safe-call warning on `WindowInsetsControllerCompat`.
   - `scripts/smoke-android.sh`: Added `adb get-state` check and `timeout 20` around `uiautomator dump` so emulator disconnects fail fast.
2. **`78f684e` — Persistent SQLite storage & lazy `libmpv` fallback contract:**
   - `StillDatabase.kt`: Added WAL-mode indexed SQLite store (`episode_progress`, 500-row bounded `artwork_mappings`) with one-time migration from `playback_progress` `SharedPreferences` and daemon-executor async writes (`saveProgressAsync` / `markCompletedAsync`) so exit checkpoints survive composition disposal.
   - `MpvFallback.kt`: Added lazy `mpv_still` JNI probe and `MpvFallbackPolicy` per `PLAN.md` §7 (no eager library load, no engine loop, clear-media scheme guard). Wired into `PlayerTransport.kt`, `Playback.kt`, and `AlphaSettings.kt` without modifying Media3 playback behavior.
3. **Lint & emulator stability fixes (current commit):**
   - `Playback.kt`: Added `@OptIn(UnstableApi::class)` on `PlayerFitMode.toResizeMode()`, resolving all 3 `UnsafeOptInUsageError` lint failures seen in both local lint and CI run `51950688742`.
   - `Catalog.kt`: Excluded `Build.HARDWARE == "ranchu"` from continuous frosted `GraphicsLayer` blur (physical devices retain full Alpha 09 frosted blur). Both CI runs `51947098839` and `51950688742` passed protocol-1 native smoke, then lost `emulator-5554` 77–94s after launching `CatalogApp`.

### Cloud-Local Verification Status

- **ARM64 QA APK:** `app/build/outputs/apk/smoke/app-smoke.apk` (`9.9 MiB`, CI debug smoke signing key).
  - `:app:assembleSmoke` (R8 minified + resource shrunk): **PASS**
  - `:app:lintSmoke`: **PASS** (0 errors)
  - `scripts/verify-apk.sh` (ZIP alignment, APK signature, 16 KiB ELF alignment for `libandroidx.graphics.path.so`, `libjnidispatch.so`, and `libnative_anime_core.so`): **PASS**
  - Rust `cargo fmt --all --check && cargo test --locked`: **PASS** (`10/10`)
- **CI Status:** Run `51950688742` (`1403e18`) caught the 3 `UnsafeOptInUsageError` lint errors (now fixed) and confirmed `emulator-5554` disconnected after `CatalogApp` launched. Next step: run `phase-0.yml` on `agy/cloud-handover` with `run_arm64=false`, `run_emulator=true` to verify the `ranchu` blur guard and inspect captured Alpha 09 emulator screenshots.

### Remaining Gates (unchanged / owner-dependent)

- Live AniKoto integration remains gated on the operator-approved native contract (`PLAN.md` §6).
- Private release signing requires `STILL_KEYSTORE`, `STILL_KEYSTORE_PASSWORD`, `STILL_KEY_ALIAS`, `STILL_KEY_PASSWORD`.
- Optional TMDB live verification requires an authorized TMDB token and reviewed hero entries.
- Phase 5 native `libmpv` binary build/licensing review (`libmpv_still.so`) remains open.
- Physical POCO X6 Pro runtime, frame-pacing, decoder, gesture, and memory checks remain pending owner testing.

## Final Alpha Milestone (`agy/cloud-handover`) — 2026-12-26

Evolved Alpha 09 into a unified, Material 3 Expressive alpha candidate verified locally on the cloud VM (keeping `main` untouched).

### Completed in This Milestone

- **Design System (`StillDesignSystem.kt`):** Added `StillTheme` wrapping official Material 3 `1.5.0` `MaterialExpressiveTheme` + `MotionScheme.expressive()` (automatically falling back to `MotionScheme.standard()` when reduced motion or system animation scale = 0), centralized semantic color/spacing/spring tokens, `stillSpringPress`, `StillSplitButton` (morphing connected corner radius on press), `StillIconButton`, `StillChip`, `StillSwitchRow`, `StillSectionHeader`, `StillStatusCard`, and official M3 Expressive `LoadingIndicator` (`StillLoadingView`).
- **Transparent Edge-to-Edge (`MainActivity.kt`, `Catalog.kt`, `AlphaSettings.kt`):** Configured `enableEdgeToEdge` with transparent dark `SystemBarStyle`s and API-29-guarded `isNavigationBarContrastEnforced = false`. Removed root `safeDrawingPadding()` so hero artwork and backgrounds extend behind the transparent status bar and display cutouts; applied `statusBarsPadding()`, `navigationBarsPadding()`, and `displayCutoutPadding()` strictly to foreground interactive chrome.
- **Frosted-Glass Navigation (`AlphaBackdrop.kt`, `AlphaChrome.kt`, `Catalog.kt`):** Switched blur capture coordinates to `positionInWindow()`, expanded capture margin with `TileMode.Mirror` (`24.dp`, `1.35×` saturation boost), reduced the overly opaque `0xC2` tint to a translucent vertical glass gradient with top specular border, and migrated the pill indicator to an expressive spring (`StillMotion.dpSpatial`).
- **Home, Search & Details (`Catalog.kt`, `EpisodeBrowser.kt`):**
  - Tightened Home hero height and artwork focal crop (`Alignment.TopCenter`) with multi-stop readability scrim to eliminate excessive gap between artwork and title.
  - Wired real **Continue Watching** shelf from `StillDatabase.continueWatching(12)` (hidden cleanly when empty).
  - Added persisted **recent searches** chips in Search (`SharedPreferences("search_history")`, up to 8, clearable) and expressive loading/empty/error cards.
  - Created reusable `EpisodeBrowser.kt` (`EpisodeRangeSelector` for >24 episodes + `EpisodeBrowserRow` supporting real episode artwork, progress bars, watched/current state, and compact fallback rows without inventing metadata). Used across both Details and the in-player episode picker.
  - Added smooth `animateContentSize` on Details synopsis expansion.
- **Player UI Redesign (`PlayerControls.kt`):** Added shape-morphing central Play/Pause button (circle ↔ rounded squircle via `animateDpAsState` + spring press), official M3 Expressive `LoadingIndicator` while buffering after first frame, and unified `PlayerEpisodesSheet` reusing `EpisodeRangeSelector` and `EpisodeBrowserRow`. Kept 4 Hz position/buffer updates isolated inside `PlayerTimeline`.
- **Settings Consistency (`AlphaSettings.kt`):** Applied edge-to-edge top insets, delegated chips/switches to `StillChip`/`StillSwitchRow`, grouped synthetic playback testing clearly under `QA & diagnostics` (smoke/QA builds only), and displayed honest `AniKoto` and `libmpv` status cards.

### Verification Results (Cloud-Local)

- **Rust:** `cargo fmt --all --check && cargo test --locked` — **PASS (`10/10`)**
- **Build & Minification:** `:app:assembleSmoke` (R8 + resource shrinking, ARM64-v8a) — **PASS**
- **Android Lint:** `:app:lintSmoke` — **PASS (`0` errors)**
- **Signature & 16 KiB Alignment:** `scripts/verify-apk.sh` — **PASS** (`libandroidx.graphics.path.so`, `libjnidispatch.so`, `libnative_anime_core.so`)
- **Final QA APK:** `still-final-alpha-arm64-qa.apk` (`10 MiB`, debug smoke signature)
- **SHA-256:** `0c615a5439a607414a6a9a254ceb7bfd36dd875d9befe7a48b5b8cfc25e79eeb`

### Honest External Blockers (not claimed as complete)

- **Live AniKoto playback:** Still externally blocked pending an operator-approved direct Android media contract and authorized test episode (`PLAN.md` §6). Details/Settings display an honest unavailable state; synthetic fixtures remain clearly labeled under `QA & diagnostics`.
- **Native `libmpv` binary:** `MpvEngineBridge` and `MpvFallbackPolicy` provide the lazy probe and single-fallback contract, but the compiled LGPL `libmpv_still.so` binary and licensing review are not yet packaged. Media3 ExoPlayer remains the active playback engine.
- **Physical-device & emulator visual checks:** No `/dev/kvm` exists in this cloud VM. Prior emulator runs `51947098839`, `51950688742`, and `51952931966` all passed protocol-1 native smoke but disconnected `emulator-5554` 77–94 s after `CatalogApp` launched (likely API 36 `google_apis_ps16k` SwiftShader/emulator issue outside `frosted` blur). Physical verification on the POCO X6 Pro (edge-to-edge, backdrop blur, 120 Hz spring feel, playback controls, memory, and 16 KiB runtime) is ready for owner testing.
- **Private release signing:** Requires owner-supplied `STILL_KEYSTORE`, `STILL_KEYSTORE_PASSWORD`, `STILL_KEY_ALIAS`, `STILL_KEY_PASSWORD`.
- **Optional TMDB artwork:** Works strictly when an authorized token is configured; AniList remains the default metadata and artwork provider with no key required.

## Final Alpha — Complete Corrections & Polish (`agy/cloud-handover`) — 2026-12-26

Completed the targeted functional and visual fixes identified during physical testing on the POCO X6 Pro (keeping `main` untouched).

### Key Changes

- **Root `StillTheme` & fast AniList artwork (`MainActivity.kt`, `StillApplication.kt`, `Catalog.kt`):**
  - Hoisted `StillTheme` (`MaterialExpressiveTheme` + `MotionScheme.expressive()`) to `MainActivity` root with live `SharedPreferences` observation for `motion`, covering both Catalog and standalone Playback.
  - Configured Coil 3 with a shared `OkHttpClient` (`ConnectionPool(8, 5m)`, bounded dispatch `16` total / `6` per host on standard devices and `8` / `4` low-RAM, `6s` connect / `12s` read timeout, `retryOnConnectionFailure`), hardware bitmaps, `160 ms` crossfade, explicit `memoryCacheKey`/`diskCacheKey`, and non-blocking 2-item `enqueue` prefetch in shelves.
- **Home hero scrolling & carousel (`Catalog.kt`):**
  - Converted the Home hero into a `HorizontalPager` carousel (up to 5 featured titles) inside the single vertically scrolling `LazyColumn` with natural vertical drag priority, `55%` adaptive portrait height (`320..480 dp`), adaptive landscape height, and page indicator dots.
- **Smoked-glass floating nav & iOS-style draggable pill (`AlphaChrome.kt`, `Catalog.kt`):**
  - Removed the bright top specular border, hard outline, and hardcoded `316.dp` width.
  - Derived `LocalCatalogBottomPadding` from the measured rendered capsule height + margins + nav bar insets.
  - Preserved icons at large accessibility font scales; standardized `AlphaGlyph` paths on uniform geometric curves.
  - Implemented horizontal drag pill tracking with `Animatable`, `VelocityTracker`, subtle drag scale (`1.045×`), interpolated icon/label tints, boundary haptics, cancel recovery, and commit on release.
- **TMDB keyboard & expressive sheets (`AlphaSheet.kt`, `AlphaSettings.kt`):**
  - Fixed keyboard occlusion with `SOFT_INPUT_ADJUST_RESIZE`, `imePadding()`, `navigationBarsPadding()`, `displayCutoutPadding()`, `BringIntoViewRequester`, and `ImeAction.Done` / `ImeAction.Search`.
  - Added spring sheet entrance and velocity-aware vertical drag-to-dismiss handle.
  - Wrapped `Choices` chips in `FlowRow` and added keyword search across nested preference pages.
- **Player redesign & disabled control fix (`PlayerControls.kt`, `Playback.kt`):**
  - Replaced `Slider` with a single-geometry expressive wavy `PlayerTimeline` (animated wave while playing when motion is enabled, flattens smoothly when paused/scrubbing/reduced motion, expanding pill thumb, aligned buffered track, tap-to-toggle remaining time, full progress semantics).
  - Fixed missing `enabled = enabled` on `CompactToolButton` and `ToolButton`.
  - Added `stillSpringPress` to `RoundIconButton` and `SeekStepButton`.
  - Restricted diagnostic badges (`Video ready`, `Caption received`) strictly to QA fixture episodes and removed `"Test media"` and raw codec strings from ordinary playback UI.
- **Continue Watching, Resume & clean copy (`StillDatabase.kt`, `Catalog.kt`, `EpisodeBrowser.kt`, `AlphaSettings.kt`):**
  - Added `progressVersion` `StateFlow`, `progressForAnime`, and `latestEpisodeForAnime`; excluded `fixture-%` and null `anime_id` rows from Continue Watching; passed `animeId` on every `Playback.kt` checkpoint.
  - Connected Continue Watching cards directly to resume and Details to show real per-episode watched/progress bars + `"Resume E$n"`.
  - Removed `PLAN.md §6`, `"operator-approved contract"`, `"Local QA fixture"`, and internal engine jargon from user-facing UI.
- **Unit tests (`app/src/test/java/dev/nativeanime/alpha/StillLogicTest.kt`):**
  - Added JVM unit tests for sliding nav snap/velocity resolution, episode range splitting, and player time/speed formatting.

### Cloud-Local Verification

- **Rust:** `cargo fmt --all --check && cargo test --locked` — **PASS (`10/10`)**
- **JVM Unit Tests:** `:app:testDebugUnitTest` — **PASS**
- **R8 ARM64 Build:** `:app:assembleSmoke` — **PASS**
- **Android Lint:** `:app:lintSmoke` — **PASS (`0` errors)**
- **Signature & 16 KiB Alignment:** `scripts/verify-apk.sh` — **PASS** (`libandroidx.graphics.path.so`, `libjnidispatch.so`, `libnative_anime_core.so`)
- **Verified APK:** `app/build/outputs/apk/smoke/app-smoke.apk` (`11 MiB`, debug smoke signature)
- **SHA-256:** `35dd0d59e77831314738ac87f46dcdbb26b51750b2c7a53ab78e57d93221210f`

### Remaining External Blockers (unchanged)

- **Live AniKoto playback:** Still externally gated on an operator-approved direct native contract and authorized test episode (`PLAN.md` §6). UI shows an honest unavailable state without inventing or bypassing sources.
- **Native `libmpv` binary:** Lazy probe and fallback policy exist (`MpvFallback.kt`), but the compiled LGPL `libmpv_still.so` binary and licensing review remain open. Media3 ExoPlayer is the active engine.
- **Emulator visual checks & physical device validation:** Cloud VM has no `/dev/kvm`; prior API 36 `google_apis_ps16k` CI runs passed protocol-1 native smoke before `emulator-5554` disconnected after launching `CatalogApp`. Final physical validation (backdrop blur, Home hero scroll, iOS drag pill, TMDB keyboard, wavy timeline, and warm/cold artwork latency) belongs on the POCO X6 Pro.
- **Private release signing & optional TMDB live token:** Require owner-supplied `STILL_KEYSTORE*` variables and an optional TMDB API read token (AniList works as default with no credentials).




## Complete Application Rework & Cloud Handover (`agy/cloud-handover`) — 2026-12-27

Executed the multi-agent rework across Playback/Native Engines (`libmpv` + Media3 + AniKoto), Complete UI & Expressive Motion, and Settings/Theming/Persistence/Performance (`docs/UPSTREAM_RESEARCH.md` records inspected upstream revisions). Stopped at user request (`772ab2c` + handover report commit) after verifying local Rust/JVM/Lint/ARM64 APK builds and inspecting CI `52070311771` / `52073814428` artifacts.

### Key Implemented Changes

- **Primary Playback Provider & Availability (`native/src/anikoto.rs`, `ProviderCatalog.kt`):**
  - Integrated `https://anikotoapi.site/` (`/recent-anime`, `/series/{id}`) behind the Rust/UniFFI boundary with bounded rate-limit/429 cooldowns and memory/disk caching (`Still` matches `ani_id` first, then title/year/format).
  - Decoupled Watch/Episode availability from AniList's nullable `episodes` count across Home, Details, and Continue Watching (`Available`, `Loading`, `RetryableError`, `NotYetAired`, `Unavailable`, `EmbedOnlyBlocked`), handling movies/OVAs/specials/airing series without fabricating streams.
  - Preserved strict boundary: `anikotoapi.site` currently exposes catalog/episode metadata and HTML `embed_url`s (`megaplay.buzz`), not direct native streams; Rust supports direct `.m3u8`/`.mp4` resolution where an authorized native contract provides them and surfaces `EmbedOnlyBlocked` honestly otherwise.
- **Native LGPL `libmpv` + Media3 Dual-Engine Playback (`scripts/build-mpv.sh`, `native/mpv/`, `MpvFallback.kt`, `Playback.kt`, `PlayerTransport.kt`):**
  - Built reproducible LGPLv3-compatible ARM64 (`arm64-v8a`) and `x86_64` `libmpv.so` (`v0.42.0`), FFmpeg `n7.1.6` (`--enable-version3 --disable-gpl --disable-nonfree`), `libplacebo`, `libass`, `dav1d`, `mbedtls`, `curl`, `lua`, `freetype2`, `harfbuzz`, `fribidi`, `libunibreak`, `fontconfig`, `libxml2`, and C++ JNI bridge `libmpv_still.so` (`native/mpv/still_mpv_jni.cpp`, `native/mpv/LICENSES_NATIVE.md`).
  - Implemented `MpvPlayerTransport` + `MpvVideoSurface` sharing `PlayerTransport` with `Media3PlayerTransport`: Auto/Media3/libmpv selection, single-fallback guard, position-preserving engine switch, surface attach/detach lifecycle (`vo="null"` -> `wid` + `force-window="yes"` + `vo="gpu"`), hardware-to-software decode fallback, subtitle styling, aspect ratio/fit modes, speed, audio focus, noisy/headphone pause, and asset-to-cache extraction for smoke fixtures.
- **Complete UI, Icons, Hero, Details, Episode Browser & Player (`StillIcons.kt`, `Catalog.kt`, `EpisodeBrowser.kt`, `PlayerControls.kt`, `AlphaChrome.kt`, `AlphaSheet.kt`, `AlphaBackdrop.kt`, `MainActivity.kt`):**
  - Replaced custom `AlphaGlyph` paths with unified official Material Symbols Rounded (`StillIcon` / `AlphaIcon`, including proper gear Settings icon) while preserving `StillBrandIcon` and `still.`.
  - Fixed Home Hero (`HomeHeroShowcase`): single-active-artwork crossfade + subtle scale, top scrim, stationary `still.` logo, vertical scroll priority, and Watch/Details buttons + indicators placed cleanly below the artwork.
  - Redesigned `DetailsScreen` (landscape header + poster/title metadata bar, Watch/Watchlist/Trailer action dock, segmented Overview/Episodes/Related navigation, compact relation-badged cards) and shared `EpisodeBrowser` (16:9 optional thumbnails, number+title fallback, sub/dub badges, range selector, sort toggle, Jump to Current, long-press actions sheet).
  - Fixed `SearchScreen` whitespace/debounce handling and Haze 2.3.0 backdrop blur under the header and horizontal capsule navigation (`AlphaNavigation`).
  - Added AndroidX `core-splashscreen:1.2.0`, `SharedTransitionLayout` Poster-to-Details shared bounds, `PredictiveBackHandler`, spring `AlphaSheet` drag-to-dismiss, animated wavy `PlayerTimeline`, shape-morphing Play/Pause, double-tap seek pills, and vertical brightness/volume HUDs.
- **Global Theme System, Redesigned Settings & Persistence (`StillDesignSystem.kt`, `StillPreferences.kt`, `AlphaSettings.kt`, `StillDatabase.kt`, `StillApplication.kt`):**
  - Added global reactive `StillTheme` supporting 4 modes (`StillDark`, `Amoled`, `Light`, `System`), 4 accent sources (`StillMint`, `MaterialYou`, 6 presets, custom hex), blur toggle/intensity, ambient glow, expressive motion, haptic toggle, and reset-to-defaults.
  - Redesigned `AlphaSettings.kt` into 7 compact categories with `StillSettingsIndex` deep search, TMDB IME keyboard visibility (`BringIntoViewRequester`, `imePadding()`), live AniKoto health, Coil + Rust disk cache inspection/clearing without deleting progress, and About/Licenses.
  - Upgraded `StillDatabase` (`v1 -> v2`) with local `watchlist` table + history/watched CRUD and kept synthetic `fixture-%` / `.smoke` badges hidden from owner UI.

### Verified Checks (Up to Handover)

- **Rust (`native/`):** `cargo fmt --all --check`, `cargo clippy --locked --all-targets --all-features -- -D warnings`, and `cargo test --locked` — **PASS (`23/23` unit tests)**.
- **JVM Unit Tests (`:app:testDebugUnitTest`):** **PASS (`23/23`: `FunctionalityRegressionTest` 10, `PlaybackAndProviderTest` 5, `StillLogicTest` 8)**.
- **Android Lint (`:app:lintSmoke`):** **PASS (`0` errors)** (`316a4de` local build; also passed in CI `Minified ARM64 APK` on `fe0d37a`).
- **ARM64 R8 Smoke APK & 16 KiB ELF/DT_NEEDED Verification (`scripts/verify-apk.sh`):**
  - Local build (`316a4de`, `app/build/outputs/apk/smoke/app-smoke.apk`, `40 MiB`): **PASS** — valid APK signature, `zipalign -c -P 16`, 16 KiB ELF alignment + resolved `NEEDED` deps across all 13 `.so` libraries (`libandroidx.graphics.path.so`, `libavcodec.so`, `libavdevice.so`, `libavfilter.so`, `libavformat.so`, `libavutil.so`, `libc++_shared.so`, `libjnidispatch.so`, `libmpv.so`, `libmpv_still.so`, `libnative_anime_core.so`, `libswresample.so`, `libswscale.so`). SHA-256: `0a003d3503ba6fbc51c75b93d59942714384d48064b95ecc5bc8968941f0d811`.
  - CI `Minified ARM64 APK` (`fe0d37a`, run `52073814428` artifact `phase-3-arm64/still-phase-3-arm64.apk`, `40 MiB`): **PASS** (`17m14s`). SHA-256: `f9c1715787f827b94ca535f5afcc1f6ef34b557aca116a286536639a1d7396aa`.
- **CI Emulator Evidence (`52070311771` & `52073814428`):**
  - `52070311771` booted Android API 36 `google_apis_ps16k` on 16 KiB page size, passed `nativeSmoke` Protocol 1, loaded live AniList Home + artwork, and captured `home.png` and `home-hero-swiped.png` before `screenrecord` / `lowmemorykiller` aborted the script at `2048 MB` RAM.
  - `52073814428` (`4096 MB`, `pixel_6`) hit a post-boot `System UI isn't responding` dialog blocking UIAutomator; `772ab2c` added `-cores 4` + automatic `aerr_wait` Wait dismissal in `scripts/smoke-android.sh` and started CI run `52077174988` (left running remotely on GitHub Actions when stopped per user request).

### Honest Acceptance Gate Status & Remaining Items

- **Gate A (Playback):**
  - Media3 playback code, lifecycle, retries, and focus handling implemented and unit-tested; native LGPL `libmpv` + `libmpv_still.so` compiled and packaged cleanly for ARM64 & `x86_64`.
  - **Pending / Blocked:** Live AniKoto direct stream playback remains **externally blocked** (`anikotoapi.site` serves embed-only URLs without a documented native stream contract). End-to-end emulator playback verification for Media3 + `libmpv` on `772ab2c` is pending CI run `52077174988` completion and physical POCO X6 Pro testing.
- **Gate B (Visual Quality) & Gate C (Motion) & Gate D (Theming):**
  - Home hero (`home.png`, `home-hero-swiped.png`) visually verified on emulator; Details, Episode Browser, Search, Settings, TMDB keyboard IME, Theme switching, Player Controls, and motion recordings await inspection of CI run `52077174988` artifacts (or physical device testing).
- **Gate E (Reliability):**
  - Rust (`23/23`), JVM (`23/23`), Android Lint (`0` errors), and 16 KiB ARM64 APK verification all passed cleanly; SQLite `v1 -> v2` migration + instrumented emulator UI suite remain to be confirmed after CI `52077174988`.

## Native playback completion on codex/native-playback

The player now resolves the selected AniKoto provider episode through Rust and UniFFI at startup, on episode changes, and on manual retry. It passes the resolved transport type, origin-scoped request headers and supported external subtitles to the engine. Explicit Japanese and English preferences require the corresponding provider variant. Episode browsing and session requests carry source availability and stable episode references. Resume and Continue Watching use the exact saved key and show an unavailable state if it no longer resolves. Native source URLs remain in the active engine load only. AniKoto requests use Media3 until the MPV path can enforce the authorized remote transport contract. MPV remains available for local QA playback.

The public AniKoto API documentation URL returned HTTP 403 from this cloud runner. Existing API documentation and the owner research in [UPSTREAM_RESEARCH.md](docs/UPSTREAM_RESEARCH.md) identify embed payloads. Live native playback still requires the operator-approved Android media contract and a playable fixture, including authentication and expiry rules and permitted media and subtitle origins. No live playback was demonstrated.

MPV now reports output readiness separately from verified first-frame evidence and ignores native stop events as completion. The smoke workflow requires engine-specific evidence and moving video pixels. Appearance offers three title-artwork modes, using verified cached artwork where available and immediate text fallback.

Base CI run [52070311771](https://github.com/frmewtwo/Native-Anime-Android/actions/runs/52070311771) passed ARM64 assembly, signing and 16 KiB verification and failed the emulator step. The branch's final APK and engine runtime gates require fresh CI evidence.

MPV caption evidence now comes from subtitle text emitted during playback. Engine stop clears the retired media state, and auto-next stops at gaps in verified episode numbers. Rust formatting, Clippy and 24 host tests passed.

The owner confirmed that an operator-approved native Android contract and authorized test episode are currently unavailable. The owner adapter and Zangetsu remain architectural references. Zangetsu's source repository separates episodes from source resolution and can refresh full playback requests. Neither reference establishes authorized Android playback through the published AniKoto API. Unlabeled native media is eligible only for automatic audio selection.

Local validation passed 25 Rust tests, Rust formatting and Clippy, and 26 Android JVM tests. The Android tests ran on the corrected Kotlin source with the pinned SDK and JDK. CI caches the verified native prefix as soon as compilation succeeds, so later Android failures can reuse it.

Smoke lint completed with zero errors, 34 warnings and two hints. The UniFFI bindings used by the Kotlin run match the bindings generated from the APK source. [Final verification run](https://github.com/frmewtwo/Native-Anime-Android/actions/runs/52075610777) uses source commit `e9c86863b404633048f49a5d260f8c3a52e668df`.

Review the [native license inventory](native/mpv/LICENSES_NATIVE.md) before distribution. FFmpeg is built with `--enable-version3`, which selects LGPL-3.0-or-later for the configured build.

## Combined AGY and Codex development baseline — 2026-12-27

Merged Codex `821b523` and AGY `2376a57` with both histories retained. Keep the approved UI and all Codex provider, artwork and playback changes. Adopt AGY's navigation spacing, hero scrim, four-core emulator profile and lightweight screenshot-burst evidence, with recovery limited to a visible System UI ANR dialog rather than suppressing application ANRs. Codex's engine-specific frame-motion, cue, seek, and episode checks and diagnostic workflow remain intact. Screenshot-burst videos are low-rate visual evidence, not frame-pacing measurements.

Prior ARM64 jobs passed in runs [52075610777](https://github.com/frmewtwo/Native-Anime-Android/actions/runs/52075610777) (Codex) and [52077174988](https://github.com/frmewtwo/Native-Anime-Android/actions/runs/52077174988) (AGY); both emulator jobs failed. Those results apply to their source revisions, not this combined tree. Fresh merged-commit CI and physical verification are pending. Live AniKoto playback remains unverified and blocked on supported authorized native media access. Keep the original branches as recovery points.

## High-Performance Native Extension System (`agy/extension-system`) — 2026-12-27

Implemented Phase 1 of the integrated, independently updateable JavaScript extension system in Rust (`QuickJS-NG` via `rquickjs = 0.15.0`) + UniFFI + Kotlin/Compose, branching strictly from `main` @ `59c8e23` without modifying `main`.

- **Architecture & SDK docs:** [`docs/EXTENSION_ARCHITECTURE.md`](docs/EXTENSION_ARCHITECTURE.md) (with all 5 pinned upstream reference revisions: Zangetsu `90a942c`, NuvioMobile `cmp-rewrite` `c607973`, Aniyomi `9741444`, CloudStream `dce18a3`, `mewtwo-repo` `5b77183`) and [`docs/EXTENSION_SDK.md`](docs/EXTENSION_SDK.md).
- **Reference extension & repository manifest:** [`extensions/example-repo/index.json`](extensions/example-repo/index.json) and [`extensions/example-repo/providers/still-demo.js`](extensions/example-repo/providers/still-demo.js) (verified SHA-256 `e6af1e38411972774b023f965c326e7b7655b7f21be0fbd381d0755ec903f63d`).
- **Rust core (`native/src/extensions/`):** `types.rs`, `security.rs` (SHA-256, Ed25519 signature pinning, SDK semver check, domain allowlist, SSRF guard, header sanitization, log redaction), `cache.rs` (isolated namespaces, version/settings invalidation, memory-only expiring stream URLs), `network_bridge.rs` (extends `network.rs` with isolated semaphores, per-provider budget/cooldown, manual redirect validation on every hop, conditional ETag caching, GET coalescing), `scheduler.rs` (device-adaptive 1/2/3 workers, 4 priority lanes with fairness, active-playback throttling, memory/thermal hooks, cancellation), `runtime.rs` (dedicated single-threaded QuickJS-NG ES module worker, memory/stack limits, interrupt deadline, non-blocking async fetch bridge, warm context reuse, idle eviction), `manifest.rs` (schema validation, downgrade/key-swap rejection, atomic install/rollback), `discovery.rs` (progressive source discovery, strict Sub/Dub filtering, native-only HTTPS validation), `manager.rs`, and UniFFI exports (`mod.rs`). Enabled target-scoped `rquickjs-sys/bindgen` on Android targets and `LIBCLANG_PATH` in `scripts/build-native.sh`.
- **Kotlin / Compose (`app/src/main/java/dev/nativeanime/alpha/`):** `ExtensionManager.kt` (lazy, zero-startup-cost UniFFI controller + JVM-testable `ExtensionSourcePolicy`), `ExtensionsSettings.kt` (integrated into `SettingsPage.Extensions` with `StillSettingsIndex` search entries), `SourceSelectorSheet.kt`, `onTrimMemory` pressure hook in `StillApplication.kt`, active-playback throttling + validated HTTPS `libmpv` playback handoff in `Playback.kt`, and `QuickJS-NG & rquickjs` MIT notice in `AlphaSettings.kt`.

### Verified Results (AGY Cloud, x86_64 Linux)

- **Rust (`native/`):** `cargo fmt --all --check` PASS · `cargo clippy --all-targets -- -D warnings` PASS (0 warnings) · `cargo test --locked` **PASS (40/40 unit + 4/4 QuickJS-NG integration tests; baseline on `main`: 25/25)**.
- **Extension runtime microbenchmark (host VM, not physical device):** `warm_call = 604µs`, `cached_episode = 143µs` (well under 50 ms target).
- **Android Kotlin & Lint:** `:app:testDebugUnitTest` **PASS (30/30: `ExtensionPolicyTest` 4, `FunctionalityRegressionTest` 11, `PlaybackAndProviderTest` 7, `StillLogicTest` 8)** · `:app:lintDebug` & `:app:lintSmoke` **PASS (0 errors, 37 warnings, 2 hints)**.
- **ARM64 Minified Smoke APK:** Built in AGY Cloud (`app/build/outputs/apk/smoke/app-smoke.apk`, **40 MiB**), combining freshly cross-compiled QuickJS-NG `libnative_anime_core.so` (7.4 MiB, `DT_NEEDED`: `libdl.so`, `libm.so`, `libc.so`) with verified ARM64 `libmpv`/FFmpeg libraries reused from `main` run `52080050122`. `apksigner verify`, `zipalign -c -P 16`, and 16 KiB ELF + `DT_NEEDED` checks passed for all **13/13** `.so` libraries.
- **APK SHA-256:** `0f15d19f30ef9362338fd404b1bc1a8edca47cb5535af5c81b10dfabcd33beff`

### Remaining Limitations & Follow-Ups

- **AniKoto:** Public `anikotoapi.site` remains embed-only (`EmbedOnlyBlocked`) unless a permitted direct native stream contract is supplied; preserved as a compatibility catalog adapter in `native/src/anikoto.rs`.
- **Android emulator / physical device:** Host VM benchmarks and unit/APK checks do not substitute for physical 120 Hz FrameTimeline, Perfetto, or live playback verification. Physical POCO testing and an Android emulator run (e.g. GitHub Actions x86_64 16 KiB KVM emulator) remain next.
- **Isolated-process execution:** QuickJS contexts are not a complete OS sandbox against engine exploits; `android:isolatedProcess="true"` evaluation is recommended before enabling untrusted third-party extensions by default.
- **Phase 2 compatibility adapters:** Zangetsu-compatible and Nuvio-compatible JS adapters are intentionally deferred until Phase 1 stabilizes on device.

