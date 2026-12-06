package com.lastwave.app.ui.player

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lastwave.app.R
import com.lastwave.app.data.generate.GeneratedTrack
import com.lastwave.app.data.playlist.SavedPlaylist
import com.lastwave.app.playback.PlayableTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AddToPlaylistDialogTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun sameVideoWithDifferentMetadataRequiresConfirmationWhenUsingExistingName() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val videoId = "QaTone12345"
        val playlist = SavedPlaylist(
            id = 42L,
            title = "Road Trip",
            subtitle = "",
            mode = "custom",
            tracks = listOf(GeneratedTrack("Original title", "Old artist", url = videoId)),
            createdAtMillis = 100L,
            customCoverUri = "android.resource://${context.packageName}/mipmap/ic_launcher",
        )
        val track = PlayableTrack("New title", "New artist", videoId = videoId)
        val writes = mutableListOf<Triple<String, Long?, Boolean>>()

        compose.setContent {
            MaterialTheme {
                AddToPlaylistDialog(
                    track = track,
                    playlists = listOf(playlist),
                    onDismiss = {},
                    onAdd = { _, _ -> },
                    onFindDuplicates = { emptySet() },
                    onFindCachedDuplicates = { emptySet() },
                    onCreate = { name, id, allowed -> writes += Triple(name, id, allowed) },
                )
            }
        }

        compose.onNodeWithContentDescription(context.getString(R.string.player_create_cd)).performClick()
        compose.onNode(hasSetTextAction()).performTextInput(playlist.title)
        compose.onNodeWithText(context.getString(R.string.add_create_and_add)).performScrollTo().performClick()

        compose.runOnIdle { assertTrue("The form submitted before duplicate confirmation", writes.isEmpty()) }

        val confirm = compose.onNodeWithText(context.getString(R.string.earhaven_playlist_add_copy))
        confirm.assertExists()
        confirm.performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf(Triple(playlist.title, playlist.id, true)), writes) }
    }
}
