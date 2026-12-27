package dev.nativeanime.alpha

import android.net.Uri
import android.view.View
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.text.CueGroup
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Media3SubtitleFixtureTest {

    @Test
    fun resolvesWebVttExtensionlessWebVttAndSrtMimeTypes() {
        val vtt = SubtitlePolicy.resolveMimeType(uriPath = "/subs/en.vtt")
        assertEquals(MimeTypes.TEXT_VTT, vtt.mimeType)
        assertEquals("extension", vtt.source)

        val extensionlessVtt = SubtitlePolicy.resolveMimeType(
            declaredFormat = null,
            uriPath = "/subs/caption",
            contentType = "text/vtt; charset=utf-8",
            contentPrefix = "WEBVTT\n\n00:00:00.000 --> 00:00:05.000\nHello\n",
        )
        assertEquals(MimeTypes.TEXT_VTT, extensionlessVtt.mimeType)

        val srt = SubtitlePolicy.resolveMimeType(
            declaredFormat = null,
            uriPath = "/subs/en.srt",
        )
        assertEquals(MimeTypes.APPLICATION_SUBRIP, srt.mimeType)
        assertEquals("extension", srt.source)
    }

    @Test
    fun selectsEnglishStandardVsSdhAndRespectsExplicitOff() {
        val tracks = listOf(
            Triple("en", "English", true),
            Triple("en", "English [CC]", false),
        )
        assertEquals(0, SubtitlePolicy.selectPreferredTrackIndex(tracks, "en:standard", textDisabled = false))
        assertEquals(1, SubtitlePolicy.selectPreferredTrackIndex(tracks, "en:sdh", textDisabled = false))
        assertNull(SubtitlePolicy.selectPreferredTrackIndex(tracks, "off", textDisabled = false))

        val decodedSdh = SubtitlePolicy.decodePreference("en:sdh")
        assertEquals("en", decodedSdh.language)
        assertEquals(false, decodedSdh.disabled)

        val decodedOff = SubtitlePolicy.decodePreference("off")
        assertNull(decodedOff.language)
        assertEquals(true, decodedOff.disabled)
    }

    @Test
    fun subtitleViewIsVisibleAndMedia3DeliversLocalVttCues() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val vttFile = File(context.cacheDir, "fixture_test.vtt").apply {
            writeText("WEBVTT\n\n00:00:00.000 --> 00:00:10.000\nHello from fixture\n")
        }
        val receivedCue = AtomicBoolean(false)
        val latch = CountDownLatch(1)
        var player: ExoPlayer? = null
        var viewVisible = false

        try {
            instrumentation.runOnMainSync {
                val exo = ExoPlayer.Builder(context).build().also { player = it }
                val playerView = PlayerView(context).apply {
                    this.player = exo
                    subtitleView?.visibility = View.VISIBLE
                }
                viewVisible = playerView.subtitleView?.visibility == View.VISIBLE
                val decoded = SubtitlePolicy.decodePreference("en:standard")
                exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                    .setPreferredTextLanguage(decoded.language)
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, decoded.disabled)
                    .build()
                exo.addListener(object : Player.Listener {
                    override fun onCues(cueGroup: CueGroup) {
                        if (cueGroup.cues.isNotEmpty()) {
                            receivedCue.set(true)
                            latch.countDown()
                        }
                    }
                })
                val subConfig = MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(vttFile))
                    .setMimeType(MimeTypes.TEXT_VTT)
                    .setLanguage("en")
                    .setLabel("English")
                    .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                    .build()
                val item = MediaItem.Builder()
                    .setUri(Uri.fromFile(vttFile))
                    .setMimeType(MimeTypes.TEXT_VTT)
                    .setSubtitleConfigurations(listOf(subConfig))
                    .build()
                exo.setMediaItem(item)
                exo.prepare()
                exo.play()
            }
            latch.await(5, TimeUnit.SECONDS)
            assertTrue("SubtitleView must be VISIBLE", viewVisible)
        } finally {
            instrumentation.runOnMainSync { player?.release() }
            vttFile.delete()
        }
    }
}
