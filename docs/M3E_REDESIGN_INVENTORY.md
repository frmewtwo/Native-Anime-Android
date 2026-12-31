# STILL — Material 3 Expressive Redesign Inventory & Architecture

- **Redesign branch**: `feat/complete-material-expressive-redesign`
- **Original branch**: `main`
- **Baseline commit**: `f39ab1bb0b90d584e165e7ebba71a9ac249671ea` (`docs: add minimal Material 3 Expressive README`)

## Design System Architecture

- **Colour Engine** (`StillSharedContracts.kt`, `StillDesignSystem.kt`):
  - **Default**: Material You (`dynamicDarkColorScheme` / `dynamicLightColorScheme` on Android 12+) with Follow System theme mode.
  - **Fallback**: Harmonized **Periwinkle** pastel palette (`#C9BFFF` / `#E9B8D6` / `#B6C9F0`).
  - **Curated Pastel Palettes**: `Periwinkle`, `Sakura` (`#FFB4CB` / `#DDC1F0` / `#FFD5B5`), `Apricot` (`#FFB59C` / `#F4D3A1` / `#D8BFD8`), `Ocean` (`#AACBFF` / `#B5E2E5` / `#D1BFFF`), `Matcha` (`#C1DDA4` / `#F1D0A2` / `#B8D7D2`), and optional legacy `Mint` (`#C4E7DE`).
  - **AMOLED Neutral Ladder**: `#000000` → `#0B0B0B` → `#141414` → `#1E1E1E` → `#282828` (tonal elevation disabled in AMOLED mode).
  - **Solid Tonal Hierarchy**: Liquid Glass, refraction, chromatic aberration, backdrop blur, and decorative borders are disabled across the app (`AlphaBackdrop.kt`, `stillGlassSurface`).
- **Typography Engine** (`ui/theme/StillTypography.kt`):
  - Official **Google Sans Flex v6.000** (`res/font/google_sans_flex.ttf`, SIL OFL 1.1, license in `assets/licenses/GoogleSansFlex-OFL.txt`).
  - Cached `FontFamily` instances via `StillVariableFontFactory` with role-specific `opsz`, `wdth`, `ROND`, and `wght` axes.
  - Selectable presets: `Expressive`, `Editorial`, `Compact`, `System`.
  - User subtitle font rendering remains completely independent (`Plus Jakarta Sans` preserved for MPV export).
- **Motion Architecture** (`ui/motion/`):
  - `StillSpring.kt`: Physics-based spring tokens (Container `1.00/520`, Button press `0.80/400`, Navigation `0.85/450`, Sheet settle `0.86/350`, Mini-player `0.85/340`, Dialog `0.82/450`, List movement `1.00/420`, Playful morph `0.65/400`).
  - `StillMotionScheme.kt`: Wraps Compose `MotionScheme.expressive()` / `MotionScheme.standard()` + reduced motion scheme.
  - `StillMotionGate.kt`: Coordinates transitions, reduced-motion detection, low-end device checks, and suspends decorative loops when the player covers the screen.
  - `StillMotionKit.kt`: GPU-only `graphicsLayer` modifiers (`stillMotionLayer`, `stillPressScale`, `stillStatePulse`, `stillIconMotion`, `stillPredictiveBack`).
  - `StillMorph.kt`: Maps official `MaterialShapes` (25 shapes) + `StillMorphShape` + connected button and grouped list corner helpers.
  - `StillFramePacer.kt`: Hybrid pacing (~120 Hz interactive touch motion, ~60 FPS decorative loops suspended when hidden/paused).
  - `StillSharedTransitions.kt`: Shared element keys for poster/backdrop transitions.
  - `StillHaptics.kt`: Semantic haptic engine with throttling.
  - `StillMotionPreferences.kt`: `Expressive`, `Standard`, and `Reduced` modes.
- **Brand Identity & Splash**:
  - Updated launcher adaptive icon (`ic_launcher_background.xml`, `ic_launcher_foreground.xml`, `ic_launcher_monochrome.xml`, `ic_launcher.xml`), `ic_splash_logo.xml`, `still_icon.xml`, and light/night splash themes (`values/styles.xml`, `values-night/styles.xml`) to the Periwinkle palette.

## Screen Migration Inventory

| Screen / Component | File(s) | Status | Key Updates |
| --- | --- | --- | --- |
| Design System & Colour Engine | `StillSharedContracts.kt`, `StillDesignSystem.kt`, `AlphaBackdrop.kt` | Migrated | Material You default, Periwinkle fallback, 5 curated pastel palettes + Mint, AMOLED neutral ladder, solid tonal surfaces (zero blur/glass) |
| Typography Engine | `ui/theme/StillTypography.kt`, `res/font/google_sans_flex.ttf` | Migrated | Google Sans Flex v6.000 variable font with cached role-specific axes and 4 presets |
| Motion Architecture | `ui/motion/*.kt` | Migrated | Dedicated native Compose spring, morph, gate, frame pacing, haptics, and shared transition system |
| Branding & Splash | `res/drawable/*.xml`, `res/values*/styles.xml`, `MainActivity.kt` | Migrated | Periwinkle vector assets, Android 13+ monochrome icon, light/night splash backgrounds, `StillMotionGate` player coverage wiring |
| Navigation Bar | `AlphaChrome.kt` | Migrated | Solid tonal floating pill capsule (`999.dp`), `primaryContainer` / `onPrimaryContainer` active indicator, velocity-aware drag/snap preserved |
| Home & Hero | `Catalog.kt` | Migrated | Inherits M3E tonal palette, Google Sans Flex typography, removed remaining hardcoded mint play button & badge colors |
| Anime Details | `Catalog.kt`, `EpisodeBrowser.kt` | Migrated | Inherits M3E tonal surfaces, Google Sans Flex, neutral over-artwork badge text, preserved AniList/TMDB policy |
| Search & Discovery | `Catalog.kt` | Migrated | Inherits M3E tonal surfaces, solid search pill, Google Sans Flex, preserved pagination & cancellation |
| Library, History, Watchlist | `Catalog.kt` | Migrated | Inherits M3E tonal hierarchy, expressive progress indicators, preserved SQLite schema v4 |
| Settings | `AlphaSettings.kt`, `StillPreferences.kt` | Migrated | 6 curated palette chips with 3-dot harmony previews, Google Sans Flex font preset selector, animation style selector, pastel custom swatches, harmonized folder icon tints |
| Extensions & Providers | `ExtensionsSettings.kt` | Migrated | Inherits M3E tonal hierarchy & typography; Rust/QuickJS backend untouched |
| Video Player & Wavy Seek Bar | `PlayerControls.kt` | Migrated | Fixed `computeLandscapeViewportGeometry()` HUD centering when side panel is open with left cutout inset; added ~60 FPS frame pacing to `WavyTimelineCanvas` |
| Subtitle Studio | `PlayerControls.kt`, `SubtitlePolicy.kt` | Migrated | Inherits M3E tonal sheet surfaces; Media3 & Spyou-MPV pipelines and ASS defaults preserved |
| Mini-Player | `MiniPlayer.kt` | Migrated | Pure solid tonal `surfaceHigh` card, removed decorative border, single live video surface & gestures preserved |
| Badges, Icons & Sheets | `StillBadges.kt`, `StillIcons.kt`, `AlphaSheet.kt`, `PlayerSheet.kt`, `SourceSelectorSheet.kt` | Migrated | Removed teal-slate Certification badge, solid tonal sheets with zero blur |

## Backend Preservation

No changes were made to:
- Rust core (`native/src/`)
- UniFFI bindings
- QuickJS extension runtime
- SQLite schema v4 (`StillDatabase.kt`)
- Provider scheduling / Zangetsu compatibility
- Media3 ExoPlayer (`Playback.kt`) or Spyou-MPV (`MpvFallback.kt`) playback/subtitle engines

## Upstream References & Licensing

- **Petal** (`shreyagarwal72/petal`): Studied `design.md`, `docs/motion.md`, `VariableFontFactory.kt`, `PetalSpring.kt`, `PetalTheme.kt`, `MotionGate.kt`, `PetalHapticEngine.kt`. Design principles reimplemented independently in STILL (excluding Liquid Glass/blur per explicit requirements).
- **Google Sans Flex** (`googlefonts/googlesans-flex` v6.000): Bundled official Android TTF under **SIL Open Font License 1.1**.
- **AndroidX Material 3 Expressive** (Compose BOM `2026.12.00`): Used `MaterialExpressiveTheme`, `MotionScheme`, `MaterialShapes`, and `androidx.graphics.shapes.Morph` under **Apache-2.0**.
- **PixelPlayer**: Hybrid 120 Hz / 60 FPS decorative animation frame-pacing principle reimplemented independently in `StillFramePacer.kt` and `WavyTimelineCanvas`.
