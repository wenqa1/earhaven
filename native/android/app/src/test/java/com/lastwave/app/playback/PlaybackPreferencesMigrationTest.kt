package com.lastwave.app.playback

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class PlaybackPreferencesMigrationTest {
    private val application = RuntimeEnvironment.getApplication()

    @Test
    fun legacyPlaybackSessionIsCopiedIntoTheNewFile() {
        application.getSharedPreferences("lastwave_playback_session", Context.MODE_PRIVATE)
            .edit()
            .putString("queue", "saved")
            .putLong("position", 42L)
            .commit()
        val target = application.getSharedPreferences("earhaven_playback_session", Context.MODE_PRIVATE)

        MusicPlayer.migrateLegacyPlaybackPreferences(application, target)

        assertEquals("saved", target.getString("queue", null))
        assertEquals(42L, target.getLong("position", 0L))
    }

    @Test
    fun anExistingNewFileIsNotOverwrittenByLegacyData() {
        val target = application.getSharedPreferences("earhaven_playback_session", Context.MODE_PRIVATE)
        target.edit().putString("queue", "new").commit()
        application.getSharedPreferences("lastwave_playback_session", Context.MODE_PRIVATE)
            .edit().putString("queue", "old").commit()

        MusicPlayer.migrateLegacyPlaybackPreferences(application, target)

        assertEquals("new", target.getString("queue", null))
    }

    @Test
    fun clearingTheSessionDoesNotResurrectTheLegacyOne() {
        application.getSharedPreferences("lastwave_playback_session", Context.MODE_PRIVATE)
            .edit().putString(PLAYBACK_SESSION_KEY, "old-session").commit()
        val target = application.getSharedPreferences("earhaven_playback_session", Context.MODE_PRIVATE)

        MusicPlayer.migrateLegacyPlaybackPreferences(application, target)
        assertEquals("old-session", target.getString(PLAYBACK_SESSION_KEY, null))

        target.edit().remove(PLAYBACK_SESSION_KEY).apply()
        MusicPlayer.migrateLegacyPlaybackPreferences(application, target)

        assertNull(target.getString(PLAYBACK_SESSION_KEY, null))
    }
}
