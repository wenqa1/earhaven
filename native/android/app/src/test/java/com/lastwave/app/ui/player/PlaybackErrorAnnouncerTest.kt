package com.lastwave.app.ui.player

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * #126: playback errors are announced from one host-level collector, so the
 * announcement count must not depend on how many player surfaces are composed
 * (mini player while collapsed, full player when open, both during the morph).
 */
class PlaybackErrorAnnouncerTest {

    @Test
    fun `an error is spoken exactly once`() {
        val announcer = PlaybackErrorAnnouncer()

        assertThat(announcer.consume("This track can’t be played right now."))
            .isEqualTo("This track can’t be played right now.")
        assertThat(announcer.consume("This track can’t be played right now.")).isNull()
    }

    @Test
    fun `player surface changes during one error add no announcement`() {
        val announcer = PlaybackErrorAnnouncer()
        val spoken = mutableListOf<String>()

        // Same state emission seen while the mini player is visible, while the
        // full player is mounted during the open morph, and again while closing.
        for (surfacesInTree in listOf(1, 2, 2, 1)) {
            announcer.consume("Playback interrupted. Tap play to retry.")?.let {
                spoken += "$it ($surfacesInTree surface(s))"
            }
        }

        assertThat(spoken).containsExactly("Playback interrupted. Tap play to retry. (1 surface(s))")
    }

    @Test
    fun `a different error replaces the message once`() {
        val announcer = PlaybackErrorAnnouncer()

        assertThat(announcer.consume("No internet connection. Tap play to retry.")).isNotNull()
        assertThat(announcer.consume("This track can’t be played right now."))
            .isEqualTo("This track can’t be played right now.")
        assertThat(announcer.consume("This track can’t be played right now.")).isNull()
    }

    @Test
    fun `clearing an error re-arms the same message`() {
        val announcer = PlaybackErrorAnnouncer()

        assertThat(announcer.consume("This track can’t be played right now.")).isNotNull()
        assertThat(announcer.consume(null)).isNull()
        assertThat(announcer.consume("This track can’t be played right now.")).isNotNull()
    }

    @Test
    fun `a cleared state is never announced`() {
        val announcer = PlaybackErrorAnnouncer()

        assertThat(announcer.consume(null)).isNull()
        assertThat(announcer.consume(null)).isNull()
    }
}
