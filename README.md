<div align="center">

# still.

**A native Android anime client with Material 3 Expressive.**

<p>
  <a href="https://developer.android.com/"><img src="https://raw.githubusercontent.com/ziadOUA/m3-Markdown-Badges/master/badges/Android/android2.svg" alt="Android" height="28"></a>
  <a href="https://kotlinlang.org/"><img src="https://raw.githubusercontent.com/shreyagarwal72/petal/main/docs/readme/m3-badges/kotlin.svg" alt="Kotlin" height="28"></a>
  <a href="https://www.rust-lang.org/"><img src="https://raw.githubusercontent.com/ziadOUA/m3-Markdown-Badges/master/badges/Rust/rust2.svg" alt="Rust" height="28"></a>
  <a href="https://m3.material.io/"><img src="https://raw.githubusercontent.com/shreyagarwal72/petal/main/docs/readme/m3-badges/m3e.svg" alt="Material 3 Expressive" height="28"></a>
</p>

Android 9+ · In active development

[Extensions](https://github.com/frmewtwo/still-extensions) · [Development](docs/HANDOVER.md)

</div>

## Experience

- **Expressive design** — Jetpack Compose, Material You theming and AMOLED dark mode.
- **Anime discovery** — AniList metadata, search and optional TMDB artwork.
- **Dual playback** — Media3 ExoPlayer and Spyou-MPV, with customizable subtitles and playback controls.
- **Your library** — Watchlist, watch history and Continue Watching.
- **Extensible sources** — JavaScript extensions running in a QuickJS sandbox, with support for compatible Zangetsu anime extensions.

## Under the hood

Still combines a native Kotlin and Jetpack Compose interface with a Rust-first core through UniFFI. Rust handles core extension scheduling and playback policies, while Android integrates the playback engines and manages the interface. SQLite stores local data.

## Development

Still is a personal, experimental project. Features and compatibility may change between builds. The app does not host anime content; playback sources are provided through extensions.

<sub>README design inspired by <a href="https://github.com/shreyagarwal72/petal">Petal</a>. Material badges by <a href="https://github.com/ziadOUA/m3-Markdown-Badges">m3-Markdown-Badges</a> and Petal.</sub>
