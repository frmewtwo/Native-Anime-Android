# Historical AniKoto audit

Archived from commit `d1ab6e55e898e9c5f6cd89ed10c5b833b4cbdd03` during branch consolidation on 2026-12-29. The observations and test results below refer to the original December 27 baseline, not the current extension implementation. The immersive-dialog smoke-test behavior is already present in the latest development branch.

## `agy/anikoto-native` audit & verification — 2026-12-27

Branched directly from `main` at `59c8e239362baabff28d46f4f4ddd78b43374be6`. No subagents were used and no unrelated UI/catalog/artwork files were modified.

### Authorized Native Interface Audit

1. **Live public AniKoto API (`https://anikotoapi.site/`):**
   - `GET /` and `GET /recent-anime?page=1&per_page=2` returned HTTP 200; `GET /series/8853` returned HTTP 200.
   - Documentation explicitly states *"Intended for server-side use"* (rate limit `60 req / 120s` per IP; warns of `429`/`403` on direct client calls).
   - Episode payloads expose only `episode_embed_id` and `embed_url.{sub,dub}` pointing to `https://megaplay.buzz/stream/s-2/<id>/<sub|dub>` HTML embed pages. No direct `.m3u8`, `.mpd`, or `.mp4` streams, external subtitle descriptors, or authorized mobile contract are provided.
2. **Owner reference repo (`frmewtwo/mewtwo-repo/providers/anikoto.js`, read-only):**
   - Scrapes `anikototv.to` HTML/AJAX endpoints (`/filter?keyword=`, `/watch/<slug>`, `/ajax/episode/list/<id>`, `/ajax/server/list`, `/ajax/server?get=`), calls `https://mapper.nekostream.site/api/mal/...`, fetches embed HTML (`megaplay.buzz` / `vidwish` / `vidtube`), calls `/stream/getSourcesNew`, and decrypts `enc` payloads using hardcoded AES-256-CBC key/IV (`MEGA_AES_KEY` / `MEGA_AES_IV`) extracted from `newclient.min.js`.
   - Per `PLAN.md` §6 and project security requirements, unauthorized embed extraction and hardcoded-key decryption are prohibited and were **not** implemented.
3. **Zangetsu reference repo (`Spyou/Zangetsu`, read-only):**
   - Contains no built-in AniKoto provider or MegaPlay/VidWish/VidTube extractor (`providers/` contains `allanime.js`, `example.js`, `netmirror.js`; `extractors/` contains `doodstream.js`, `mp4upload.js`, `okru.js`, `streamlare.js`).
   - Provides only generic JS-extension scheduling/caching patterns (`lib/core/zmode/playback_resolver.dart`, `lib/core/repository/source_repository.dart`).

### Exact Dependencies Required to Unblock Live AniKoto Native Playback

Live AniKoto native playback remains **blocked** (not claimed as complete). Unblocking requires an operator-authorized direct mobile API contract providing:
- Permission for direct Android client access (or an owner-operated authorized backend).
- Stable AniList-to-provider series/episode identity lookup covering older titles beyond the recent-anime feed.
- Direct playable HTTPS `.m3u8`, `.mpd`, or `.mp4` URLs (without HTML embed scraping or key decryption).
- Explicit audio variant labels (`sub`/`dub`), external subtitle tracks/formats, origin-scoped header rules, allowed redirect/segment/subtitle origins, expiry/refresh semantics, and rate limits.
- At least one authorized playable test episode for live runtime verification.

### Changes on `agy/anikoto-native`

- `scripts/smoke-android.sh`: Extended `dismiss_system_anr` (and `ensure_controls`) to dismiss the Android 16 System UI first-run immersive cling dialog (`com.android.systemui:id/immersive_cling_title` / `com.android.systemui:id/ok` / `"Got it"`). On `main` CI run [52080050122](https://github.com/frmewtwo/Native-Anime-Android/actions/runs/52080050122), `Minified ARM64 APK` passed and Media3 rendered moving video (`1294 saturated pixels changed in the video crop`) with captions before failing solely because that System UI dialog obscured `text="Audio"`.

### Verification Executed

- **Cloud VM (AGY Cloud):** `cargo fmt --all --check`, `cargo clippy --locked --all-targets --all-features -- -D warnings`, and `cargo test --locked` — **PASS (`25/25`)**.
- **Cloud VM limitations:** No `/dev/kvm`, and `ndk;28.2.13676358`, `platforms;android-37.1`, `build-tools;36.0.0`, `meson`/`ninja`/`ffmpeg`, `cargo-ndk`, and cached `libmpv` prefixes are not preinstalled on this VM; ARM64 APK assembly and 16 KiB emulator smoke verification run on GitHub Actions where those toolchains and KVM are available.
