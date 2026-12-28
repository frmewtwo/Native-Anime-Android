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

    fun restore(activity: Activity) {
        if (session == null) {
            state.get<Bundle>("request")?.readRequest()?.let { request ->
                create(activity, request)
            }
        }
        session?.orientationOverride?.let { orientation ->
            if (activity.requestedOrientation != orientation) activity.requestedOrientation = orientation
        }
    }

    fun open(activity: Activity, request: PlaybackSessionRequest) {
        if (request.episodes.isEmpty() || session != null) return
        state["orientation"] = activity.requestedOrientation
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
    if (episodes.any { it.animeId == null || (it.providerEpisode == null && it.extensionProviderId == null) }) return null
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
                episode.providerEpisode?.let {
                    putLong("series", it.seriesId.toLong())
                    putLong("legacyEpisode", it.episodeId.toLong())
                }
            }
        }))
    }
}

@Suppress("DEPRECATION")
private fun Bundle.readRequest(): PlaybackSessionRequest? {
    if (getBoolean("fixture")) return smokePlaybackRequest(getString("fixtureTransport"))
    val animeId = getLong("animeId").takeIf { it > 0 } ?: return null
    val title = getString("animeTitle") ?: return null
    val episodes = getParcelableArrayList<Bundle>("episodes")?.map { episode ->
        PlayableEpisode(
            animeId = animeId,
            key = episode.getString("key") ?: return null,
            title = episode.getString("title") ?: return null,
            number = episode.getInt("number"),
            uri = Uri.EMPTY,
            jpTitle = episode.getString("jpTitle"),
            thumbnailUrl = episode.getString("thumbnail"),
            durationMs = episode.takeIf { it.containsKey("duration") }?.getLong("duration"),
            releaseLabel = episode.getString("release"),
            hasSub = episode.getBoolean("sub"),
            hasDub = episode.getBoolean("dub"),
            extensionProviderId = episode.getString("extension"),
            requiredExtensionEpisodeId = episode.getString("episodeVariant"),
            providerEpisode = episode.takeIf { it.containsKey("series") }?.let {
                AniKotoEpisodeRef(it.getLong("series").toUInt(), it.getLong("legacyEpisode").toUInt())
            },
        )
    }?.takeIf(List<PlayableEpisode>::isNotEmpty) ?: return null
    return PlaybackSessionRequest(
        animeId = animeId,
        animeTitle = title,
        episodes = episodes,
        initialIndex = getInt("index"),
        enginePreference = PlayerEnginePreference.entries.find { it.name == getString("preference") }
            ?: PlayerEnginePreference.Auto,
        startAtBeginning = getBoolean("beginning"),
        titleHints = getStringArrayList("titleHints").orEmpty(),
        format = getString("format"),
        releaseYear = getInt("year").takeIf { it > 0 }?.toUShort(),
    )
}
