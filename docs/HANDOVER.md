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

