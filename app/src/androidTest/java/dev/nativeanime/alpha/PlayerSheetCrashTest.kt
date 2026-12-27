package dev.nativeanime.alpha

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlayerSheetCrashTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun playerEngineSheetRendersAndSelectsBothEnginesWithoutNestedScrollCrash() {
        var selectedEngine: PlayerEngineKind? = null
        composeRule.setContent {
            StillTheme {
                PlayerEngineSheet(
                    activeEngine = PlayerEngineKind.Media3,
                    decoderName = "c2.android.avc.decoder",
                    mpvAvailable = true,
                    blur = false,
                    onSelectEngine = { selectedEngine = it },
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithText("Playback engine").assertIsDisplayed()
        composeRule.onNodeWithText(PlayerEngineKind.Media3.label).assertIsDisplayed()
        composeRule.onNodeWithText(PlayerEngineKind.LibMpv.label).assertIsDisplayed().performClick()
        assertEquals(PlayerEngineKind.LibMpv, selectedEngine)
    }

    @Test
    fun playerTracksSheetRendersAndHandlesSubtitleAndOffSelectionWithoutCrash() {
        var disabled = false
        var selectedTrackId: String? = null
        val snapshot = PlayerPlaybackSnapshot(
            tracks = listOf(
                PlayerTrackOption(id = "t1", kind = PlayerTrackKind.Text, label = "English", language = "en", selected = true),
                PlayerTrackOption(id = "t2", kind = PlayerTrackKind.Text, label = "English [CC]", language = "en", selected = false),
                PlayerTrackOption(id = "a1", kind = PlayerTrackKind.Audio, label = "Japanese", language = "ja", selected = true),
            ),
            textDisabled = false,
        )

        composeRule.setContent {
            StillTheme {
                PlayerTracksSheet(
                    activeKind = PlayerTrackKind.Text,
                    snapshot = snapshot,
                    blur = false,
                    onSelectKind = {},
                    onSelectTrack = { selectedTrackId = it.id },
                    onDisableText = { disabled = true },
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithText("Audio and subtitles").assertIsDisplayed()
        composeRule.onNodeWithText("English [CC]").assertIsDisplayed().performClick()
        assertEquals("t2", selectedTrackId)
        composeRule.onNodeWithText("Off").assertIsDisplayed().performClick()
        assertEquals(true, disabled)
    }

    @Test
    fun playerEpisodesSheetRendersLazyListAndHandlesSelectionWithoutCrash() {
        var chosenIndex = -1
        val episodes = (1..30).map { num ->
            BrowserEpisodeItem(
                key = "ep-$num",
                number = num,
                title = "Episode $num",
                isCurrent = num == 1,
            )
        }

        composeRule.setContent {
            StillTheme {
                PlayerEpisodesSheet(
                    episodes = episodes,
                    currentIndex = 0,
                    blur = false,
                    onSelectEpisode = { chosenIndex = it },
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithText("Episodes").assertIsDisplayed()
        composeRule.onNodeWithText("Episode 1").assertIsDisplayed().performClick()
        assertEquals(0, chosenIndex)
    }
}
