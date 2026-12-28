package dev.nativeanime.alpha

internal enum class TitleArtworkMode(val key: String, val label: String) {
    TextOnly("text", "Text only"),
    WhereverAppropriate("wherever_appropriate", "Title artwork wherever appropriate"),
    HomeAndDetails("home_details", "Home and Details only");

    fun logoFor(surface: TitleArtworkSurface, verifiedLogo: String?): String? {
        val visible = when (this) {
            TextOnly -> false
            WhereverAppropriate -> surface != TitleArtworkSurface.Compact
            HomeAndDetails -> surface == TitleArtworkSurface.Hero
        }
        return verifiedLogo?.takeIf { visible && it.isNotBlank() }
    }
}

internal enum class TitleArtworkSurface { Hero, Featured, Compact }

internal enum class HeroArtworkKind { TmdbBackdrop, AniListBanner, TmdbPoster, AniListCover }

internal data class HeroArtworkCandidate(val kind: HeroArtworkKind, val url: String)

internal fun heroArtworkCandidates(
    backdrop: String?, banner: String?, poster: String?, cover: String?,
): List<HeroArtworkCandidate> = listOf(
    HeroArtworkKind.TmdbBackdrop to backdrop,
    HeroArtworkKind.AniListBanner to banner,
    HeroArtworkKind.TmdbPoster to poster,
    HeroArtworkKind.AniListCover to cover,
).mapNotNull { (kind, url) ->
    url?.takeIf { it.startsWith("https://") }?.let { HeroArtworkCandidate(kind, it) }
}.distinctBy(HeroArtworkCandidate::url)
