# STILL Phase 3 architecture and verification

## Scope and baseline

Phase 3 starts at `57e245c3a3c9075367c3cec245f314606229414f` on `fix/phase-2.1-rust-backend-reliability`. The Phase 2.1 implementation commit is `870f5e3fb2a42baa3ab7a890f77636bb483db39d`. The delivery branch is `refactor/phase-3-final-rust-core`.

Implementation identity and verification results are recorded at the end of this report. The target is POCO X6 Pro, Dimensity 8300 Ultra, Android 16, ARM64, 8 GB RAM and 120 Hz. The app continues to support API 28.

## Confirmed findings

| Severity | Finding and evidence | Phase 3 change |
| --- | --- | --- |
| High | Auto-next ran in the expanded player composition. The session could finish in the mini-player without that composition. Media3 wrote completion from its end listener, while Spyou-MPV depended on the EOF property notification even when it received a separate EOF event. | Both engines report completion through the session. Rust accepts completion once per load, selects the next consecutive episode, and rejects callbacks from retired or released loads. |
| High | Main-thread MPV initialization waited up to five seconds on its worker future. A timed-out worker could construct an engine without publishing it to a live adapter or closing it. | Run the wait off the main thread, publish the engine under the same lock used by disposal, and close unpublished instances on the worker. Keep the bounded synchronous surface detach required by the Android surface lifecycle. |
| High | A manual engine availability probe could finish after the user changed episodes or sources. Automatic stream retries cleared their own counters when re-entering the user-facing retry method. | Bind probe results to the requesting load. Keep Rust recovery budgets across automatic transitions and reset them for explicit actions or episode changes. Preserve a manually chosen engine. |
| High | The playback session and provider adapter repeated preferred source selection. A failed startup bridge returned the same source error as an empty registry and an earlier confirmed provider miss could shadow a later temporary error. | Use Rust candidate selection for domain choices and pass one result list to the application adapter. Map startup and transient failures to retryable playback errors. |
| Medium | The Continue Watching query limited the candidate set before distinguishing completed rows. A span of recent completions could hide older eligible entries. | Select the latest valid activity per anime before limiting the shelf. Rust validates ordering, eligibility and delayed checkpoint rules. Host SQLite verification exercised production SQL with more recent completions than the prior candidate limit. |
| Medium | MPV ASS `force` could retain authored styling. The MPV end-file log also included unsanitized diagnostic detail. | Use `strip` for the override setting and `no` for authored styling. Preserve ASS tracks and subtitle decoding. Keep raw engine details out of the Android log. [mpv reference manual](https://mpv.io/manual/master/#options-sub-ass-override) |

## Ownership and boundaries

| Concern | Rust | Kotlin and Android |
| --- | --- | --- |
| Playback lifecycle | Session identity, revision, restored episode selection, legal load events, one completion per load, and consecutive episode decision. | Compose navigation and gestures, Android lifecycle, engine callbacks, platform resource ownership, engine event mapping, and saved-state Bundles. |
| Source and engine policy | Source eligibility and preferences, source expiry filtering, bounded automatic recovery, MPV fallback gating, and Phase 2.1 extension services. | Progressive result delivery and UI source labels, source preparation, Android capability inputs, and effects executed on the Android player. |
| Tracks | Preferred, exact-role and secondary subtitle ranking from normalized records. | Media3 track handles, MPV track IDs, track metadata normalization, playback speed, manual track commands, audio engine parameters, font and style rendering. |
| User data | Resume clamping, Continue Watching and history ranking, watchlist ordering, and checkpoint validation. | One SQLite store and writer, schema migrations inherited from Phase 2.1, legacy SharedPreferences import, and SQL queries. Secure storage and theme settings remain platform owned. |
| Metadata and extensions | Existing AniList services, provider registry, discovery, scheduling, and caches. | Existing artwork UI and platform caching, extension presentation and start-up lifecycle adapter. |

The UniFFI playback contract is version 1. Kotlin submits typed records using a session ID and load revision. Rust transitions and completion decisions run under a short mutex without I/O. A new load invalidates earlier tickets. Kotlin also checks platform player identity before executing effects and keeps per-frame positioning, surface geometry and compositing local. The contract uses record handles and enums compatible with API 28.

Physical data ownership stays with Android SQLite. Schema version 4, the watchlist and episode keys are unchanged. Keeping the existing database avoids a second writer or an on-disk copy of valuable user data. A matching application signature is still required to install an update over an existing app and keep access to that data.

## Remaining migration and verification

- Kotlin still owns much of the execution sequence in `PlaybackSession.kt`, including coroutine wiring for source jobs, prefetch and two-engine preparation. The Rust lifecycle covers load transitions, recovery and completion. Kotlin still publishes UI snapshots, applies seek commands and handles foreground/background orchestration.
- Track adapters still hold manual choices and construct engine-specific audio and subtitle parameters. Cross-engine manual track transfer is still language- and role-based. Device verification of equivalent tracks across engines remains open.
- Artwork UI caching and some metadata orchestration stay in Kotlin. AniZip remains out of this migration.
- The exact corrected extension commit `fb59105c192ebb7a2141bb56a07a07ac804c4fc2` was absent from the available checkouts and GitHub. The official extension index advertised both packages at 1.0.2. A separate published Miruro 1.0.3 branch advertised a different checksum and left AniKoto at 1.0.2. Public 1.0.2 contract checks are tracked separately from corrected-extension acceptance.
- Phase 1 and Phase 2.1 handovers contain host and packaging data. They have no comparable POCO X6 Pro trace for startup, TTFS, TTFF, heap, frame pacing, battery or thermals. The comparison covers test counts and packaged sizes. Device performance remains unmeasured.

### Extension publication

| Provider | Official index and verified script | Exact Phase 2.1 script expected for acceptance |
| --- | --- | --- |
| Miruro | 1.0.2, `757c6dca429f6d2279f3fcc94b101b0ef641ab0fa363ea868f823739a0c003bb` | 1.0.3, `023190573d3703aee0eb2d3b352fbe97244559dd61e890c01ee1956230e632d1` |
| AniKoto | 1.0.2, `9fa4db79a6dbe6cf8341ab84f7c6f2f1166530327bdaad6b8d293dc7a7d00b34` | 1.0.3, `cd8df958b6ed8e4a479faffc143a74de26af44b8195307c6752339e4d55b11c6` |

The Miruro-only optimization branch published Miruro 1.0.3 with verified checksum `8e992a9c0da50681f5e3ca25934d23342c98edada2664c31ae48277c842319bf`. Release acceptance requires both exact scripts from the Phase 2.1 commit.

## Physical device acceptance

| Scenario | Evidence to capture |
| --- | --- |
| Force-stop and immediately launch | Install the exact corrected Miruro and AniKoto 1.0.3 scripts, confirm the manifests and checksums, and open an anime immediately. Repeat with fresh installs, each provider alone, both together, Wi-Fi, mobile data and temporary failure. Record registry readiness, first catalog, TTFS and TTFF. |
| Playback and recovery | Run rapid episode and source switches, an expiring URL, background/foreground, seeking, Media3 failure with MPV still probing, explicit engine selection, and automatic fallback. Check resume, speed and that a late failure has no effect on the current video. |
| Subtitles | Verify embedded and external ASS/SSA, WebVTT and SRT. Check default stripped ASS and authored styling with the switch off. Verify manual choice, subtitle disabling, two tracks, audio preference and both engines. |
| Player UI | Exercise portrait, landscape, rotation, dock placement, blur, mini-player dismissal and expansion, and auto-next from the mini-player. Collect a 120 Hz trace on the target device. |
| User data and packaging | Update using a matching signing certificate and verify old watchlist, history, episode keys and progress. Verify playback after process recreation and API 28 loading of generated Kotlin bindings. |

## Verification results

The app implementation was built from local commit `3ec2aa25349a6a2910607b019d3d783ad676ba02` and published through the GitHub connector as commit `33f62468516cbf33c3f9b2948088c2ae464c381a`. Both have the same Git tree `83509528b48cf3d0f35ddb36876a5cae84c8339c`.

| Host check | Result |
| --- | --- |
| `cargo test --manifest-path native/Cargo.toml --locked` | 70 unit and 22 integration tests passed. |
| `cargo clippy --manifest-path native/Cargo.toml --locked --all-targets --all-features -- -D warnings` | Passed. |
| `:app:testDebugUnitTest` | 113 Kotlin/JVM tests passed, including the generated UniFFI bridge lifecycle test. |
| `:app:lintDebug` | Passed on a serial retry with 0 errors, 55 warnings and 2 hints. The first Gradle daemon exited during analysis. |
| Continue Watching SQL fixture | Passed against the production query, including a completed-row flood, equal timestamps and excluded fixture keys. |
| Public extensions checkout | Validator passed. The 17/17 tests used the published 1.0.2 scripts. |
| Corrected extensions | Blocked on publication or recovery of the exact 1.0.3 pair. |
| Emulator and POCO X6 Pro | No emulator or physical-device playback was measured. |

The Android checks used the repository-pinned Gradle 9.6.0 distribution and a temporary Maven relay for the existing repositories.

### Package and historical comparison

[Buzzheavier download](https://buzzheavier.com/jzblh0ihzixg) for `STILL-Final-Phase3-ARM64-Minified.apk`. The upload returned HTTP 201 with the same byte count and SHA-256 as the verified local APK. The host reports expiry at `2027-01-03T11:42:51.219522Z`.

`STILL-Final-Phase3-ARM64-Minified.apk` is a minified ARM64 release build of `dev.nativeanime.alpha`, version code 1 and version name 0.0.1. The package declares minSdk 28 and targetSdk 36.

| Package check | Result |
| --- | --- |
| SHA-256 | `5b190714b00091c208e3ab7b60db22fb05684334d41013a7601d0f10b1890b38` |
| Test certificate SHA-256 | `24e7504712aa7902fb6b87279de1f64c0b24fe62dc594660697e1e865b945128` |
| Phase 2.1 certificate SHA-256 | `ef15dc3ff0ce8d114e265246bb5a947a2f36457dad0655b3ecb8cf09b7b801b2` |
| APK and ELF alignment | APK Signature Scheme v2 verification, 16 KiB ZIP alignment and ELF load alignment passed. All 13 packaged ARM64 libraries have resolved native dependencies. |
| R8 and resource shrinking | 525,958 mapping lines, 71,716 usage lines and 882 resource shrinking report lines. `classes.dex` is 5,646,144 bytes. Release Lint Vital passed. |
| Rust release profile | `opt-level = "s"`, fat LTO, 1 codegen unit and unwinding. Stripped library is 5,768,632 bytes. The retained symbol file is 35,095,256 bytes. |
| MPV and license assets | MPV font and TLS CA bundle, Apache 2.0 and GPLv3 licenses, notices, and the font license were verified in the APK. |

The authorized Phase 2.1 keystore was unavailable in this environment. The Phase 3 APK uses a separate test certificate and requires a fresh install on a test device. Keep the existing Phase 2.1 installation to preserve access to its local watch data. An in-place update needs a build signed with the Phase 2.1 certificate.

| Recorded metric | Phase 1 | Phase 2.1 | Phase 3 |
| --- | ---: | ---: | ---: |
| APK bytes | 55,161,183 | 54,556,961 | 54,720,801 |
| Stripped Rust library bytes | Unrecorded | 5,671,328 | 5,768,632 |
| Rust unit and integration tests passed | 66 | 81 | 92 |
| Kotlin/JVM tests passed | 109 | 112 | 113 |

The Phase 1 APK is the pre-merge `5d0265f` artifact recorded in its handover. The Phase 1 test counts describe the post-merge review on `d5855dd`. Phase 3 is 163,840 bytes larger than Phase 2.1. The stripped Rust library grew by 97,304 bytes.

## Phase 3 final completion update (`refactor/phase-3-completion`)

- Base: `4c8b7c258c4997a812067131fe8895b53970c1f1` (`feat/zangetsu-extension-compatibility`).
- `frmewtwo/still-extensions` `main` (`fa0904092d6dab06d31d4c1dee9ad5d0d5fb79ba`) merged PR #1 after the initial report: Miruro is now `1.0.3` (`023190573d3703aee0eb2d3b352fbe97244559dd61e890c01ee1956230e632d1`) and AniKoto is `1.0.5` (`8a9409aa31a21c7de49fc3eeafeaedf536f213c76e7ff19b5f0b27b5151f0b8e`).

| Metric | Phase 3 | Zangetsu Compat | Phase 3 Final (`refactor/phase-3-completion`) |
| --- | ---: | ---: | ---: |
| APK bytes | 54,720,801 | 54,776,096 | 54,956,314 |
| Stripped `libnative_anime_core.so` bytes | 5,768,632 | Unrecorded | 5,919,824 |
| Rust unit + integration tests passed | 92 | 98 | 108 (83 + 22 + 3) |
| Kotlin/JVM tests passed | 113 | Unrecorded | 114 |

- `STILL-Phase3-Final-ARM64-MPV.apk` SHA-256: `a5fb72ab46436e82d30c8a6138983139e33476032d9215f58e7e2c51121b27a0`
- Test certificate SHA-256: `87b433c2fbf6dea66c2bf2441e82bfd2ac25b2ce1926796799d9505c4d396e6d`
- Buzzheavier: [STILL-Phase3-Final-ARM64-MPV.apk](https://buzzheavier.com/r47rj67yje8z) (expires `2027-01-03T13:35:00.479956Z`)
- Physical-device acceptance (POCO X6 Pro, Android 16 / API 36, 120 Hz OLED) and in-place upgrade signing with `STILL_KEYSTORE` remain open.

