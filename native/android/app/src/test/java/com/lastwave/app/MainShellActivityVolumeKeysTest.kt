package com.lastwave.app

import android.app.Application
import android.view.KeyEvent
import com.google.common.truth.Truth.assertThat
import com.lastwave.app.playback.MusicPlayer
import com.lastwave.app.playback.MusicPlayerState
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Behavior contract for [MainShellActivity]'s casting volume-key handling.
 *
 * The activity used to override `dispatchKeyEvent`; these tests pin the same
 * behavior through the public [MainShellActivity.onKeyDown]/[MainShellActivity.onKeyUp]
 * overrides: while casting, volume up/down adjust the receiver volume by 0.05 and
 * consume only the key-down event. Everything else falls through to super.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE, application = Application::class)
class MainShellActivityVolumeKeysTest {

    private lateinit var activity: MainShellActivity
    private val player = mockk<MusicPlayer>(relaxed = true)

    @Before
    fun setUp() {
        activity = Robolectric.buildActivity(MainShellActivity::class.java).get()
        activity.musicPlayer = dagger.Lazy { player }
    }

    private fun setCasting(isCasting: Boolean) {
        every { player.state } returns MutableStateFlow(MusicPlayerState(isCasting = isCasting))
    }

    private fun keyDown(keyCode: Int): Boolean =
        activity.onKeyDown(keyCode, KeyEvent(KeyEvent.ACTION_DOWN, keyCode))

    @Test
    fun `casting volume up adjusts receiver volume and consumes the event`() {
        setCasting(true)

        val handled = keyDown(KeyEvent.KEYCODE_VOLUME_UP)

        assertThat(handled).isTrue()
        verify(exactly = 1) { player.adjustReceiverVolume(0.05f) }
    }

    @Test
    fun `casting volume down adjusts receiver volume and consumes the event`() {
        setCasting(true)

        val handled = keyDown(KeyEvent.KEYCODE_VOLUME_DOWN)

        assertThat(handled).isTrue()
        verify(exactly = 1) { player.adjustReceiverVolume(-0.05f) }
    }

    @Test
    fun `volume key while not casting falls through to super`() {
        setCasting(false)

        val handled = keyDown(KeyEvent.KEYCODE_VOLUME_UP)

        assertThat(handled).isFalse()
        verify(exactly = 0) { player.adjustReceiverVolume(any()) }
    }

    @Test
    fun `unrelated key while casting falls through to super`() {
        setCasting(true)

        val handled = keyDown(KeyEvent.KEYCODE_A)

        assertThat(handled).isFalse()
        verify(exactly = 0) { player.adjustReceiverVolume(any()) }
    }

    @Test
    fun `key up while casting falls through to super`() {
        setCasting(true)

        val handled = activity.onKeyUp(
            KeyEvent.KEYCODE_VOLUME_UP,
            KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_UP),
        )

        assertThat(handled).isFalse()
        verify(exactly = 0) { player.adjustReceiverVolume(any()) }
    }
}
