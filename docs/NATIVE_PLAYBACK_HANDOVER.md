# Native playback handover

Base `1d0bd98` on `codex/native-playback` adds MPV build dependencies after AGY's redesign at `316a4de`. Preserve the Compose design and interactions. Work in the existing checkout and coordinate edits by file.

AniList identifies anime and provides default artwork. Rust extensions handle provider catalog discovery and stream resolution through UniFFI. Kotlin `ProviderCatalog.kt` connects provider data to playback, with Media3 and MPV under `Playback.kt`, `PlayerTransport.kt`, `MpvFallback.kt` and `native/mpv/`. Prior research in `UPSTREAM_RESEARCH.md` describes exact AniList ID matching and the public API's embed-only responses. Operator-approved native media and a playable fixture are needed to verify live playback. Preserve exact episode and variant identity, headers and subtitles. Never open an embed in the native player or substitute another episode.

Title artwork should reuse optional TMDB mapping and cache infrastructure while retaining immediate accessible text and AniList posters. Preserve preferences and history. Existing Kotlin regression tests are in `app/src/test`.

The owner reports a baseline of 23 passing Rust tests. The latest local run passed 25 Rust and 26 Kotlin tests with zero smoke lint errors. Acceptance requires current tests, lint, signed ARM64 smoke APK, 16 KiB checks and engine runtime verification. Keep synthetic engine evidence separate from live provider evidence.

Base CI run [52070311771](https://github.com/frmewtwo/Native-Anime-Android/actions/runs/52070311771) passed ARM64 assembly and artifact verification. Its emulator step failed. See the latest branch entries in [PROGRESS.md](../PROGRESS.md) for subsequent evidence.
