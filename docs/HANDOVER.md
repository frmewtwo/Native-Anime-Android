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
