# STILL Extension SDK v1.0.0

Extensions are self-contained JavaScript ES modules (`.js` or `.mjs`) executed inside a sandboxed QuickJS-NG worker runtime embedded in STILL's Rust core.

## Module Contract

Export an object as `export default { ... }`:

### Required Methods
- `initialize(context)` — called once per cold runtime initialization. `context` contains `{ sdkVersion, extensionId, extensionVersion, settings }`.
- `searchAnime(query)` — returns `AnimeMatch[]`.
- `resolveAnime(metadata)` — receives `{ anilist_id, title, title_hints, season, format, release_year }`; returns `AnimeMatch | null`. **Never** fabricate AniList IDs or silently mismatch season/year/format.
- `getEpisodes(anime)` — receives `AnimeMatch`; returns `ExtensionEpisode[]`.
- `getStreams(episode, preferences)` — receives `ExtensionEpisode` and `{ audio, preferred_quality, server_id }`; returns `PlaybackSource[]`.

### Optional Methods
- `getServers(episode)` — returns `ServerOption[]`.
- `getSubtitles(stream)` — returns `SubtitleTrack[]`.
- `refreshStream(stream)` — refreshes an expired `PlaybackSource` and returns a new validated `PlaybackSource`.
- `getSettings()` — returns setting descriptor array (`text`, `bool`, `enum`, `multiEnum`).
- `dispose()` — cleanup hook before eviction.

## Host API (`globalThis.__still`)

- `fetch(url, { method, headers, body, timeoutMs })` — async HTTP via Rust `reqwest`. Enforces HTTPS-only, declared `network_permissions.domains` on every request **and every redirect hop**, private IP blocking, 2 MiB response limit, and per-provider rate limits.
- `__still.crypto.sha256(str)` — lowercase hex SHA-256.
- `__still.crypto.base64Encode(str)` / `base64Decode(str)`.
- `__still.storage.{get,set,remove}` — isolated per-extension key-value store (256 KiB cap).
- `__still.settings` — read-only JSON object of user settings.
- `console.{log,warn,error}` — redacted structured logging sink.
- `setTimeout(fn, ms)` / `clearTimeout(id)` — bounded timers cancelled on deadline.

**Not exposed:** filesystem, OS, shell, process, JNI, native modules, credentials, app databases, or WebView.

## Pure Native Playback Rules

`PlaybackSource.url` must be an HTTPS direct native stream:
- `transport: "hls"` (`.m3u8`)
- `transport: "dash"` (`.mpd`)
- `transport: "mp4"` (`.mp4`)

HTML embeds, iframe players, `javascript:`, and `data:` URLs are rejected automatically. Scoped headers must omit transport headers (`Host`, `Connection`, `Range`, `Cookie`, etc.).

## Manifest & Integrity

Every extension entry in a repository `index.json` must declare:
- `schema_version: 1`
- `id`, `name`, `version` (semver), `sdk_version` (`"1.0.0"`)
- `entry_point` (safe relative `.js`/`.mjs` path on the same origin as the repo)
- `sha256` (64-char hex digest of the entry script)
- `network_permissions.domains` (exact hosts or `*.example.com` wildcards)
- Optional `signature`: `{ algorithm: "ed25519", public_key_hex, signature_hex }` over the canonical payload:
  ```
  still-ext-v1\n<id>\n<version>\n<sdk_version>\n<entry_point>\n<sha256_lower>\n
  ```

See [`extensions/example-repo/index.json`](../extensions/example-repo/index.json) and [`extensions/example-repo/providers/still-demo.js`](../extensions/example-repo/providers/still-demo.js).

## Compatibility Roadmap

- **Phase 1 (implemented):** Native STILL SDK v1.0.0 + repository trust/atomic install/rollback + Media3 & libmpv native playback.
- **Phase 2 (planned):** Optional Zangetsu-compatible and Nuvio-compatible JS adapters on top of the stabilized Phase 1 runtime.
- **Out of scope:** Aniyomi APK loading and CloudStream DEX loading.
