package dev.nativeanime.alpha

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.os.Build
import android.util.Log
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.Slider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.text.CueGroup
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

internal data class PlayableEpisode(
    val key: String,
    val title: String,
    val uri: Uri,
    val subtitle: Uri? = null,
)

internal val TEST_EPISODES = (1..2).map { index ->
    PlayableEpisode(
        key = "fixture-$index",
        title = "Synthetic episode $index",
        uri = Uri.parse("asset:///playback/episode-$index.mp4"),
        subtitle = Uri.parse("asset:///playback/episode-$index.vtt"),
    )
}

@OptIn(UnstableApi::class)
private class PlaybackSurface {
    var view: PlayerView? = null
}

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlaybackScreen(episodes: List<PlayableEpisode>, close: () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val progress = remember(context.applicationContext) {
        context.applicationContext.getSharedPreferences("playback_progress", Context.MODE_PRIVATE)
    }
    var index by rememberSaveable { mutableIntStateOf(0) }
    val episode = episodes[index]
    var player by remember { mutableStateOf<ExoPlayer?>(null) }
    val surface = remember { PlaybackSurface() }
    var playing by remember { mutableStateOf(false) }
    var state by remember { mutableIntStateOf(Player.STATE_IDLE) }
    var firstFrame by remember { mutableStateOf(false) }
    var captionReceived by remember { mutableStateOf(false) }
    var decoder by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var tracks by remember { mutableStateOf(Tracks.EMPTY) }
    val position = remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var seekable by remember { mutableStateOf(false) }
    var panel by remember { mutableIntStateOf(C.TRACK_TYPE_UNKNOWN) }
    var playIntent by rememberSaveable { mutableStateOf(true) }
    var options by rememberSaveable { mutableStateOf(false) }
    var speed by rememberSaveable { mutableStateOf(1f) }
    var resizeMode by rememberSaveable { mutableIntStateOf(AspectRatioFrameLayout.RESIZE_MODE_FIT) }
    var preferAudio by rememberSaveable { mutableStateOf<String?>(null) }
    var preferText by rememberSaveable { mutableStateOf<String?>(null) }
    var textDisabled by rememberSaveable { mutableStateOf(false) }

    BackHandler {
        when {
            options -> options = false
            panel != C.TRACK_TYPE_UNKNOWN -> panel = C.TRACK_TYPE_UNKNOWN
            else -> close()
        }
    }

    DisposableEffect(lifecycle, episode) {
        position.longValue = progress.getLong(episode.key, 0)
        duration = 0
        playing = false
        error = null
        firstFrame = false
        captionReceived = false
        decoder = null
        tracks = Tracks.EMPTY
        seekable = false

        fun open() {
            if (player != null) return
            val renderers = DefaultRenderersFactory(context.applicationContext)
                .setEnableDecoderFallback(true)
            if (Build.HARDWARE == "ranchu" && Build.SUPPORTED_ABIS.firstOrNull() == "x86_64") {
                renderers.setMediaCodecSelector { mime, secure, tunneling ->
                    val decoders = MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling)
                    decoders.filter { it.softwareOnly }.ifEmpty { decoders }
                }
            }
            val sourceFactory = DefaultMediaSourceFactory(context.applicationContext)
                .setLoadErrorHandlingPolicy(object : DefaultLoadErrorHandlingPolicy(1) {
                    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorInfo): Long =
                        if (loadErrorInfo.errorCount > 1) C.TIME_UNSET
                        else super.getRetryDelayMsFor(loadErrorInfo)
                })
            val engine = ExoPlayer.Builder(context.applicationContext, renderers)
                .setMediaSourceFactory(sourceFactory)
                .build()
            player = engine
            state = Player.STATE_BUFFERING
            engine.setAudioAttributes(AudioAttributes.DEFAULT, true)
            engine.setHandleAudioBecomingNoisy(true)
            engine.setPlaybackSpeed(speed)
            engine.trackSelectionParameters = engine.trackSelectionParameters.buildUpon()
                .setPreferredAudioLanguage(preferAudio)
                .setPreferredTextLanguage(preferText)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, textDisabled)
                .build()
            engine.addAnalyticsListener(object : AnalyticsListener {
                override fun onVideoDecoderInitialized(
                    eventTime: AnalyticsListener.EventTime,
                    decoderName: String,
                    initializedTimestampMs: Long,
                    initializationDurationMs: Long,
                ) {
                    if (player === engine) decoder = decoderName
                }
            })
            engine.addListener(object : Player.Listener {
                override fun onEvents(active: Player, events: Player.Events) {
                    if (player !== active) return
                    if (events.containsAny(
                            Player.EVENT_TIMELINE_CHANGED,
                            Player.EVENT_AVAILABLE_COMMANDS_CHANGED,
                            Player.EVENT_PLAYBACK_STATE_CHANGED,
                        )
                    ) {
                        duration = active.duration.coerceAtLeast(0)
                        seekable = active.isCurrentMediaItemSeekable
                    }
                    if (events.containsAny(
                            Player.EVENT_POSITION_DISCONTINUITY,
                            Player.EVENT_IS_PLAYING_CHANGED,
                            Player.EVENT_PLAYBACK_STATE_CHANGED,
                        )
                    ) {
                        position.longValue = active.currentPosition.coerceAtLeast(0)
                    }
                }

                override fun onCues(cueGroup: CueGroup) {
                    if (player === engine && cueGroup.cues.isNotEmpty()) captionReceived = true
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (player !== engine) return
                    state = playbackState
                    if (playbackState == Player.STATE_ENDED) {
                        progress.edit().remove(episode.key).apply()
                    }
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (player === engine) playing = isPlaying
                }

                override fun onRenderedFirstFrame() {
                    if (player === engine) firstFrame = true
                }

                override fun onTracksChanged(currentTracks: Tracks) {
                    if (player === engine) tracks = currentTracks
                }

                override fun onPlayerError(failure: PlaybackException) {
                    if (player !== engine) return
                    Log.w("StillPlayback", failure.errorCodeName)
                    error = when (failure.errorCode) {
                        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
                            "Connection interrupted. Retry playback."
                        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ->
                            "This device could not decode the video."
                        else -> "Playback failed. Retry playback."
                    }
                }
            })
            val item = MediaItem.Builder().setMediaId(episode.key).setUri(episode.uri)
            episode.subtitle?.let {
                item.setSubtitleConfigurations(
                    listOf(
                        MediaItem.SubtitleConfiguration.Builder(it)
                            .setMimeType(MimeTypes.TEXT_VTT)
                            .setLanguage("en")
                            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                            .build(),
                    ),
                )
            }
            engine.setMediaItem(item.build(), position.longValue)
            engine.playWhenReady = playIntent
            engine.prepare()
        }

        fun release() {
            val engine = player ?: return
            position.longValue = engine.currentPosition.coerceAtLeast(0)
            if (engine.playbackState != Player.STATE_ENDED && engine.isCurrentMediaItemSeekable) {
                progress.edit().putLong(episode.key, position.longValue).apply()
            }
            playIntent = engine.playWhenReady
            player = null
            surface.view?.let { if (it.player === engine) it.player = null }
            engine.release()
        }

        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> open()
                Lifecycle.Event.ON_STOP -> release()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            release()
        }
    }

    DisposableEffect(context) {
        val window = (context as? Activity)?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        val previous = controller?.systemBarsBehavior
        controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            controller?.show(WindowInsetsCompat.Type.systemBars())
            if (previous != null) controller?.systemBarsBehavior = previous
        }
    }

    DisposableEffect(context, playing) {
        val window = (context as? Activity)?.window
        if (playing) window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    LaunchedEffect(player, playing) {
        val engine = player ?: return@LaunchedEffect
        if (!playing) return@LaunchedEffect
        var ticks = 0
        while (isActive) {
            delay(250)
            position.longValue = engine.currentPosition.coerceAtLeast(0)
            if (++ticks % 60 == 0 && seekable) {
                progress.edit().putLong(episode.key, position.longValue).apply()
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = { viewContext ->
                PlayerView(viewContext).apply {
                    useController = false
                    this.player = player
                    surface.view = this
                }
            },
            modifier = Modifier.fillMaxSize(),
            update = {
                if (it.player !== player) it.player = player
                if (it.resizeMode != resizeMode) it.resizeMode = resizeMode
            },
            onRelease = {
                it.player = null
                if (surface.view === it) surface.view = null
            },
        )
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp)) {
            Row(Modifier.fillMaxWidth().background(Color(0xCC151719)), verticalAlignment = Alignment.CenterVertically) {
                PlaybackButton("Back", close)
                PlaybackLabel(episode.title, Modifier.weight(1f))
                if (episode.key.startsWith("fixture-")) PlaybackLabel("Test media")
                PlaybackButton("Options") { options = true }
            }
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (!firstFrame || error != null) {
                    val message = error ?: if (state == Player.STATE_ENDED) "Episode ended" else "Loading video…"
                    Column(
                        Modifier.background(Color(0xCC151719)).padding(12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        PlaybackLabel(message)
                        if (error != null) PlaybackButton("Retry") {
                            error = null
                            firstFrame = false
                            player?.prepare()
                        }
                    }
                }
            }
            Column(Modifier.fillMaxWidth().background(Color(0xDA151719)).padding(horizontal = 10.dp)) {
                if (firstFrame) PlaybackLabel("Video ready")
                if (captionReceived) PlaybackLabel("Caption received")
                decoder?.let { PlaybackLabel(it) }
                key(episode.key, player) {
                    PlaybackTimeline(position, duration, seekable) { target -> player?.seekTo(target) }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                    if (index > 0) PlaybackButton("Previous") { index-- }
                    PlaybackButton("Back 10s") {
                        player?.let {
                            if (seekable) it.seekTo((it.currentPosition - 10_000).coerceAtLeast(0))
                        }
                    }
                    PlaybackButton(if (playing) "Pause" else "Play") {
                        player?.let {
                            if (it.isPlaying) it.pause() else {
                                if (it.playbackState == Player.STATE_ENDED) it.seekTo(0L)
                                it.play()
                            }
                        }
                    }
                    PlaybackButton("Ahead 10s") {
                        player?.let {
                            if (seekable) it.seekTo((it.currentPosition + 10_000).coerceAtMost(duration))
                        }
                    }
                    if (index < episodes.lastIndex) PlaybackButton("Next") { index++ }
                }
                Row {
                    PlaybackButton("Audio") { panel = C.TRACK_TYPE_AUDIO }
                    PlaybackButton("Subtitles") { panel = C.TRACK_TYPE_TEXT }
                    if (panel != C.TRACK_TYPE_UNKNOWN) PlaybackButton("Close tracks") { panel = C.TRACK_TYPE_UNKNOWN }
                }
                if (panel != C.TRACK_TYPE_UNKNOWN) {
                    val trackType = panel
                    if (trackType == C.TRACK_TYPE_TEXT) PlaybackButton("Off") {
                        textDisabled = true
                        player?.let { engine ->
                            engine.trackSelectionParameters = engine.trackSelectionParameters.buildUpon()
                                .setTrackTypeDisabled(trackType, true).build()
                        }
                        panel = C.TRACK_TYPE_UNKNOWN
                    }
                    tracks.groups.filter { it.type == trackType }.forEach { group ->
                        repeat(group.length) { trackIndex ->
                            if (group.isTrackSupported(trackIndex)) {
                                val format = group.getTrackFormat(trackIndex)
                                PlaybackButton(format.label ?: format.language ?: "Track ${trackIndex + 1}") {
                                    if (trackType == C.TRACK_TYPE_AUDIO) preferAudio = format.language
                                    if (trackType == C.TRACK_TYPE_TEXT) {
                                        preferText = format.language
                                        textDisabled = false
                                    }
                                    player?.let { engine ->
                                        engine.trackSelectionParameters = engine.trackSelectionParameters.buildUpon()
                                            .setTrackTypeDisabled(trackType, false)
                                            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, trackIndex))
                                            .build()
                                    }
                                    panel = C.TRACK_TYPE_UNKNOWN
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (options) {
        AlphaSheet(onDismiss = { options = false }, blur = false) {
            PlaybackLabel("Playback options")
            PlaybackLabel("Speed")
            FlowRow {
                listOf(.5f, .75f, 1f, 1.25f, 1.5f, 2f).forEach { rate ->
                    PlaybackButton("${rate}×" + if (speed == rate) " ·" else "") {
                        speed = rate
                        player?.setPlaybackSpeed(rate)
                    }
                }
            }
            PlaybackLabel("Screen fit")
            FlowRow {
                listOf(
                    "Fit" to AspectRatioFrameLayout.RESIZE_MODE_FIT,
                    "Crop" to AspectRatioFrameLayout.RESIZE_MODE_ZOOM,
                    "Stretch" to AspectRatioFrameLayout.RESIZE_MODE_FILL,
                ).forEach { (label, mode) ->
                    PlaybackButton(label + if (resizeMode == mode) " ·" else "") { resizeMode = mode }
                }
            }
        }
    }

}

@Composable
private fun PlaybackTimeline(
    position: MutableLongState,
    duration: Long,
    seekable: Boolean,
    seekTo: (Long) -> Unit,
) {
    var scrubbing by remember { mutableStateOf<Float?>(null) }
    val range = maxOf(1L, duration).toFloat()
    val displayed = (scrubbing ?: position.longValue.toFloat()).coerceIn(0f, range)
    Slider(
        value = displayed,
        onValueChange = { scrubbing = it },
        onValueChangeFinished = {
            scrubbing?.let { seekTo(it.toLong()) }
            scrubbing = null
        },
        valueRange = 0f..range,
        enabled = seekable && duration > 0,
    )
    PlaybackLabel("${displayed.toLong() / 1000}s / ${duration / 1000}s")
}

@Composable
private fun PlaybackButton(text: String, action: () -> Unit) {
    PlaybackLabel(
        text,
        Modifier.clickable(role = Role.Button, onClick = action).padding(10.dp),
    )
}

@Composable
private fun PlaybackLabel(text: String, modifier: Modifier = Modifier) {
    BasicText(text, modifier, style = TextStyle(color = Color(0xFFEDF1F1), fontSize = 14.sp))
}
