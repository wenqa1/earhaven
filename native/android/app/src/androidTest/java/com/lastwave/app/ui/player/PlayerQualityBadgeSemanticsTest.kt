package com.lastwave.app.ui.player

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lastwave.app.R
import com.lastwave.app.playback.MusicPlayerState
import com.lastwave.app.playback.PlayableTrack
import com.lastwave.app.playback.SignalPathReport
import com.lastwave.app.playback.automix.api.DeckBlendTelemetry
import com.lastwave.app.ui.player.automix.AutoMixPopupState
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #82 P2-6: the quality badge reads "Audio" visually; TalkBack must also hear
 * that tapping it opens the audio quality options.
 */
@RunWith(AndroidJUnit4::class)
class PlayerQualityBadgeSemanticsTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun qualityBadgeAnnouncesThatItOpensOptions() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val clickLabel = context.getString(R.string.earhaven_player_quality_open)
        var clicked = false

        compose.setContent {
            MaterialTheme {
                AppleMusicQualityBadge(
                    state = MusicPlayerState(
                        current = PlayableTrack(title = "Tone", artist = "Test"),
                        isPlaying = false,
                    ),
                    signalPath = SignalPathReport.initial(),
                    autoMixUi = AutoMixPopupState(),
                    progressState = null,
                    onClick = { clicked = true },
                )
            }
        }

        compose.onNodeWithText(context.getString(R.string.earhaven_player_quality_audio))
            .assertExists()
        compose.onNodeWithContentDescription(clickLabel).assertDoesNotExist()
        // The label surfaces as the click action's label on the merged node.
        compose.onNode(hasClickActionLabel(clickLabel), useUnmergedTree = false)
            .assertExists()
            .assertHasClickAction()
            .performClick()
        compose.runOnIdle { assertTrue(clicked) }
    }

    private fun hasClickActionLabel(label: String) = SemanticsMatcher("has click action labelled $label") {
        it.config.getOrElseNullable(SemanticsActions.OnClick) { null }?.label == label
    }
}