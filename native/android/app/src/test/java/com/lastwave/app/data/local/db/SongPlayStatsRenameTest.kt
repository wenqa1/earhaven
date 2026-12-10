package com.lastwave.app.data.local.db

import android.app.Application
import androidx.room.Room
import com.google.common.truth.Truth.assertThat
import com.lastwave.app.data.repository.SongPlayStatsRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE, application = Application::class)
class SongPlayStatsRenameTest {
    private lateinit var db: AppDatabase
    private lateinit var repository: SongPlayStatsRepository

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            RuntimeEnvironment.getApplication(),
            AppDatabase::class.java,
        ).allowMainThreadQueries().build()
        repository = SongPlayStatsRepository(db.songPlayStatsDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun renameMergesDisplayTitleIntoExistingStatsWithoutSplittingFuturePlayback(): Unit = runBlocking<Unit> {
        val dao = db.songPlayStatsDao()
        dao.upsert(
            SongPlayStatsEntity(
                trackKey = "original|artist",
                title = "Original",
                artist = "Artist",
                totalPlayTimeMs = 20_000L,
                playCount = 2,
                skipCount = 1,
                lastPlayedAtMillis = 100L,
            ),
        )
        dao.upsert(
            SongPlayStatsEntity(
                trackKey = "renamed|artist",
                title = "Renamed",
                artist = "Artist",
                totalPlayTimeMs = 5_000L,
                playCount = 1,
                skipCount = 2,
                lastPlayedAtMillis = 200L,
            ),
        )

        repository.renameTrack("Original", "Renamed", "Artist")

        val renamed = dao.getAll().single()
        assertThat(renamed.trackKey).isEqualTo("renamed|artist")
        assertThat(renamed.title).isEqualTo("Renamed")
        assertThat(renamed.totalPlayTimeMs).isEqualTo(25_000L)
        assertThat(renamed.playCount).isEqualTo(3)
        assertThat(renamed.skipCount).isEqualTo(3)
        assertThat(renamed.lastPlayedAtMillis).isEqualTo(200L)

        repository.recordListenedMs(
            title = "Original",
            artist = "Artist",
            videoId = null,
            artworkUrl = null,
            listenedMs = 3_000L,
            completed = true,
        ) { "Renamed" }
        assertThat(dao.getAll()).containsExactly(
            renamed.copy(totalPlayTimeMs = 28_000L, playCount = 4, lastPlayedAtMillis = dao.find("renamed|artist")!!.lastPlayedAtMillis),
        )
    }

    @Test
    fun queuedPlaybackDoesNotRepopulateClearedStatistics() = runBlocking {
        val generation = repository.writeGeneration
        repository.clearAll()
        repository.recordListenedMs("Original", "Artist", null, null, 500L, false, generation = generation)
        assertThat(db.songPlayStatsDao().getAll()).isEmpty()
        repository.recordListenedMs("Original", "Artist", null, null, 500L, false)
        assertThat(db.songPlayStatsDao().getAll().single().totalPlayTimeMs).isEqualTo(500L)
    }

    @Test
    fun renameWithNoPriorLocalPlaybackDoesNotCreateSyntheticStats() = runBlocking {
        repository.renameTrack("Original", "Renamed", "Artist")
        assertThat(db.songPlayStatsDao().getAll()).isEmpty()
    }

    @Test
    fun caseOnlyRenameUpdatesDisplayTitleWithoutCreatingAnotherStatsRow() = runBlocking {
        repository.recordListenedMs(
            title = "Original",
            artist = "Artist",
            videoId = null,
            artworkUrl = null,
            listenedMs = 5_000L,
            completed = false,
        )

        repository.renameTrack("Original", "ORIGINAL", "Artist")

        val renamed = db.songPlayStatsDao().getAll().single()
        assertThat(renamed.trackKey).isEqualTo("original|artist")
        assertThat(renamed.title).isEqualTo("ORIGINAL")
        assertThat(renamed.totalPlayTimeMs).isEqualTo(5_000L)
    }
}
