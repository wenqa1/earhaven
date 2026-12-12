package com.lastwave.app.ui.player

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lastwave.app.R
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #82: Compose semantics for the play/pause icon (P1-1, P2-1) and the seek bar
 * (P2-7). The state mapping itself is covered by PlayerAccessibilityTest.
 */
@RunWith(AndroidJUnit4::class)
class PlayerSemanticsTest {
    @get:Rule val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val seekLabel = context.getString(R.string.player_seek_cd)

    @Test
    fun playPauseIconCarriesTheStateLabel() {
        compose.setContent {
            MaterialTheme {
                AnimatedPlayPauseIcon(isPlaying = true, contentDescription = "Pause", modifier = Modifier.size(24.dp))
            }
        }
        compose.onNodeWithContentDescription("Pause").assertExists()
    }

    @Test
    fun playPauseIconCanStaySilentWhenTheButtonNamesItself() {
        compose.setContent {
            MaterialTheme {
                AnimatedPlayPauseIcon(isPlaying = false, contentDescription = null, modifier = Modifier.size(24.dp))
            }
        }
        compose.onNodeWithContentDescription("Play or pause").assertDoesNotExist()
        compose.onNodeWithContentDescription("Play").assertDoesNotExist()
    }

    @Test
    fun seekSliderAnnouncesPositionAndDuration() {
        compose.setContent {
            MaterialTheme {
                Box {
                    PlayerProgressSlider(
                        value = 0.35f,
                        onValueChange = {},
                        onValueChangeFinished = {},
                        valueRange = 0f..1f,
                        enabled = true,
                        interactionSource = remember { MutableInteractionSource() },
                        accessibilityState = "0:42 / 3:18",
                    )
                }
            }
        }
        compose.onNodeWithContentDescription(seekLabel)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "0:42 / 3:18"))
    }

    @Test
    fun seekSliderSaysWhenTheDurationIsUnknown() {
        compose.setContent {
            MaterialTheme {
                Box {
                    PlayerProgressSlider(
                        value = 0f,
                        onValueChange = {},
                        onValueChangeFinished = {},
                        valueRange = 0f..1f,
                        enabled = false,
                        interactionSource = remember { MutableInteractionSource() },
                        accessibilityState = "Unknown duration",
                    )
                }
            }
        }
        compose.onNodeWithContentDescription(seekLabel)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Unknown duration"))
    }
}