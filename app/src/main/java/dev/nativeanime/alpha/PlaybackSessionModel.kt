package dev.nativeanime.alpha

import android.app.Activity
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.media3.common.util.UnstableApi

internal fun resolveActivityOrientationForDefault(orientation: DefaultPlayerOrientation): Int =
    when (orientation) {
        DefaultPlayerOrientation.Portrait -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        DefaultPlayerOrientation.Landscape -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }

@OptIn(UnstableApi::class)
internal class PlaybackSessionModel(private val state: SavedStateHandle) : ViewModel() {
    var session by mutableStateOf<PlaybackSession?>(null)
        private set

    val miniPlayer = MiniPlayerController()

    fun restore(activity: Activity) {
        if (session == null) {
            state.get<Bundle>("request")?.readRequest()?.let { request ->
                create(activity, request)
            }
        }
        val active = session
        if (active != null && miniPlayer.destination.isExpanded) {
            active.orientationOverride?.let { orientation ->
                if (activity.requestedOrientation != orientation) activity.requestedOrientation = orientation
            }
        }
    }

    fun open(activity: Activity, request: PlaybackSessionRequest) {
        if (request.episodes.isEmpty()) return
        val existing = session
        if (existing != null) {
            val sameAnime = existing.request.animeId == request.animeId && request.animeId > 0L
            val sameEpisode = sameAnime &&
                existing.request.episodes.getOrNull(existing.index)?.key ==
                request.episodes.getOrNull(request.initialIndex)?.key
            if (sameEpisode) {
                expandToPortraitOrientation(activity)
                return
            }
            existing.close()
            session = null
            state.remove<Bundle>("request")
            state.remove<Bundle>("options")
            state.remove<Int>("orientation")
        }
        state["orientation"] = existing?.initialOrientation ?: activity.requestedOrientation
        state.remove<Bundle>("options")
        state["request"] = request.saveRequest()
        create(activity, request)
        val isPhone = activity.resources.configuration.smallestScreenWidthDp < 600
        if (isPhone && !activity.isInMultiWindowMode) {
            val defaultOrientation = StillPreferencesStore.get(activity.applicationContext)
                .playbackPreferences.value.defaultOrientation
            val target = resolveActivityOrientationForDefault(defaultOrientation)
            activity.requestedOrientation = target
            session?.let { active ->
                active.orientationOverride = target
                active.persist()
            }
        }
    }

    fun initialDestinationFor(activity: Activity): PlayerDestination {
        val active = session ?: return PlayerDestination.ExpandedPortrait
        val override = active.orientationOverride
        if (override == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE ||
            override == ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE ||
            override == ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
        ) {
            return PlayerDestination.ExpandedLandscape
        }
        val isLandscapeNow = activity.resources.configuration.orientation ==
            android.content.res.Configuration.ORIENTATION_LANDSCAPE
        return if (isLandscapeNow) PlayerDestination.ExpandedLandscape else PlayerDestination.ExpandedPortrait
    }

    fun minimizeOrientation(activity: Activity) {
        val active = session ?: return
        val isPhone = activity.resources.configuration.smallestScreenWidthDp < 600
        if (!isPhone || activity.isInMultiWindowMode) return
        val target = ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        if (activity.requestedOrientation != target && active.initialOrientation != ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE) {
            activity.requestedOrientation = target
        }
    }

    /**
     * Expanding from the mini-player ALWAYS targets dedicated portrait playback.
     * Fullscreen landscape is only entered when the user explicitly selects fullscreen.
     */
    fun expandToPortraitOrientation(activity: Activity) {
        val active = session ?: return
        val isPhone = activity.resources.configuration.smallestScreenWidthDp < 600
        if (!isPhone || activity.isInMultiWindowMode) return
        val target = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        active.orientationOverride = target
        active.persist()
        if (activity.requestedOrientation != target) {
            activity.requestedOrientation = target
        }
    }

    private fun create(activity: Activity, request: PlaybackSessionRequest) {
        session = PlaybackSession(
            request = request,
            context = activity.applicationContext,
            restored = state["options"],
            saveState = { state["options"] = it },
            initialOrientation = state["orientation"] ?: activity.requestedOrientation,
        )
    }

    fun close(activity: Activity) {
        val active = session ?: return
        active.close()
        session = null
        state.remove<Bundle>("request")
        state.remove<Bundle>("options")
        state.remove<Int>("orientation")
        activity.requestedOrientation = active.initialOrientation
    }

    override fun onCleared() {
        session?.close()
    }
}

// Store catalog identities and display metadata. Resolved URLs, headers, and subtitle
// resources stay in memory and are resolved again if the process dies.
private fun PlaybackSessionRequest.saveRequest(): Bundle? {
    if (episodes.all { it.key.startsWith("fixture-") }) {
        return Bundle().apply {
            putBoolean("fixture", true)
            putString("fixtureTransport", episodes.first().key.split('-').getOrNull(1))
        }
    }
    if (episodes.any { it.animeId == null || !it.requiresExtensionResolution }) return null
    return Bundle().apply {
        putLong("animeId", animeId)
        putString("animeTitle", animeTitle)
        putStringArrayList("titleHints", ArrayList(titleHints))
        putString("format", format)
        releaseYear?.let { putInt("year", it.toInt()) }
        putInt("index", initialIndex)
        putString("preference", enginePreference.name)
        putBoolean("beginning", startAtBeginning)
        putParcelableArrayList("episodes", ArrayList(episodes.map { episode ->
            Bundle().apply {
                putString("key", episode.key)
                putString("title", episode.title)
                putInt("number", episode.number)
                putString("jpTitle", episode.jpTitle)
                putString("thumbnail", episode.thumbnailUrl)
                episode.durationMs?.let { putLong("duration", it) }
                putString("release", episode.releaseLabel)
                putBoolean("sub", episode.hasSub)
                putBoolean("dub", episode.hasDub)
                putString("extension", episode.extensionProviderId)
                putString("episodeVariant", episode.requiredExtensionEpisodeId)
            }
        }))
    }
}

@Suppress("DEPRECATION")
private fun Bundle.readRequest(): PlaybackSessionRequest? {
    if (getBoolean("fixture")) return smokePlaybackRequest(getString("fixtureTransport"))
    val animeId = getLong("animeId").takeIf { it > 0 } ?: return null
    val title = getString("animeTitle") ?: return null
    val savedEpisodes = getParcelableArrayList<Bundle>("episodes") ?: return null
    val selectedKey = savedEpisodes.getOrNull(getInt("index"))?.getString("key") ?: return null
    val episodes = savedEpisodes.mapNotNull { episode ->
        val key = episode.getString("key") ?: return@mapNotNull null
        val number = episode.getInt("number")
        val provider = episode.getString("extension")?.takeIf { it.isNotBlank() }
        if (provider == null && !canResolveLegacyEpisode(animeId, number, key)) return@mapNotNull null
        PlayableEpisode(
            animeId = animeId,
            key = key,
            title = episode.getString("title") ?: return@mapNotNull null,
            number = number,
            uri = Uri.EMPTY,
            jpTitle = episode.getString("jpTitle"),
            thumbnailUrl = episode.getString("thumbnail"),
            durationMs = episode.takeIf { it.containsKey("duration") }?.getLong("duration"),
            releaseLabel = episode.getString("release"),
            hasSub = episode.getBoolean("sub"),
            hasDub = episode.getBoolean("dub"),
            extensionProviderId = provider,
            requiredExtensionEpisodeId = provider?.let { episode.getString("episodeVariant") },
        )
    }
    val initialIndex = ProviderCatalog.episodeIndex(episodes.map(PlayableEpisode::key), selectedKey)
        ?: return null
    return PlaybackSessionRequest(
        animeId = animeId,
        animeTitle = title,
        episodes = episodes,
        initialIndex = initialIndex,
        enginePreference = PlayerEnginePreference.entries.find { it.name == getString("preference") }
            ?: PlayerEnginePreference.Auto,
        startAtBeginning = getBoolean("beginning"),
        titleHints = getStringArrayList("titleHints").orEmpty(),
        format = getString("format"),
        releaseYear = getInt("year").takeIf { it > 0 }?.toUShort(),
    )
}

// Legacy saved requests have portable AniList episode keys only for unambiguous episodes.
internal fun canResolveLegacyEpisode(animeId: Long, number: Int, key: String): Boolean =
    animeId in 1L..UInt.MAX_VALUE.toLong() &&
        number > 0 &&
        uniffi.native_anime_core.isLegacyCanonicalEpisodeKey(animeId.toUInt(), number.toUInt(), key)
