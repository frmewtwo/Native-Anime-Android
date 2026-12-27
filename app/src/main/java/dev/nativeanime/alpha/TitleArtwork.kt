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
