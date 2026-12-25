# Implementation progress

## Phase 0 — Native Foundation

The independent project has a Kotlin/Compose shell, a Rust library, UniFFI Kotlin binding generation, and a minified ARM64 smoke build workflow. The shell displays the result of a real native call. The instrumentation test checks that Kotlin coroutine cancellation drops the Rust future. This is a foundation check for the future provider path.

| Gate | Status |
| --- | --- |
| Approved plan and phase order | Updated in PLAN.md |
| Gradle wrapper verification | Wrapper JAR matched the published Gradle SHA-256 |
| Rust host checks | Formatting, Clippy, and locked Cargo test command passed on the retried run |
| Gradle configuration | Gradle 9.6.0 offline help passed from Android |
| Kotlin compilation and Android lint | CI pending |
| ARM64, signing, ELF/ZIP 16 KiB checks | First CI run pending |
| Runtime native round trip and cancellation | Emulator run pending |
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
