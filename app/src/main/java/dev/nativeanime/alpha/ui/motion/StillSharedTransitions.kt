package dev.nativeanime.alpha.ui.motion

/**
 * Stable shared-element and shared-bounds keys for coordinated transitions between
 * Home / Search / Library cards and the Anime Details screen.
 */
internal object StillSharedTransitionKeys {
    fun poster(animeId: Long): String = "still_poster_$animeId"
    fun backdrop(animeId: Long): String = "still_backdrop_$animeId"
    fun title(animeId: Long): String = "still_title_$animeId"
    fun miniPlayerArt(animeId: Long): String = "still_mini_art_$animeId"
}
