# Implementation progress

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
