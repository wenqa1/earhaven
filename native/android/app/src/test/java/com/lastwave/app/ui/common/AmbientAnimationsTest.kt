package com.lastwave.app.ui.common

import androidx.compose.ui.Modifier
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * #82 P2-9: a paused title must keep its own modifier chain (maxLines + Ellipsis);
 * the endless marquee is only attached while playing.
 */
class AmbientAnimationsTest {

    @Test
    fun pausedTitleKeepsItsPlainModifier() {
        val base = Modifier
        assertSame(base, base.playingMarquee(isPlaying = false))
    }

    @Test
    fun playingTitleGetsTheMarquee() {
        val base = Modifier
        assertNotSame(base, base.playingMarquee(isPlaying = true))
    }
}