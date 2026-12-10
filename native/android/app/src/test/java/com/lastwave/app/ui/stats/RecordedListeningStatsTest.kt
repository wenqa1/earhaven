package com.lastwave.app.ui.stats

import android.app.Application
import androidx.room.Room
import androidx.room.withTransaction
import com.google.common.truth.Truth.assertThat
import com.lastwave.app.data.local.db.AppDatabase
import com.lastwave.app.data.local.db.DownloadedTrackEntity
import com.lastwave.app.data.local.db.SongPlayStatsEntity
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE, application = Application::class)
class RecordedListeningStatsTest {
    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun downloadsAndSkipOnlyRowsDoNotCreatePlaybackHistory() = runBlocking {
        db.downloadedTrackDao().insert(
            DownloadedTrackEntity(
                trackKey = "download-only",
                title = "Downloaded song",
                artist = "Downloaded artist",
                filePath = "download.mp3",
                durationMs = 180_000L,
                downloadedAtMillis = 6_000L,
            ),
        )
        val dao = db.songPlayStatsDao()
        dao.upsert(SongPlayStatsEntity(trackKey = "skip-only", skipCount = 1, lastPlayedAtMillis = 5_000L))

        val stats = summarizeRecordedListening(dao.observeAll().first())

        assertThat(stats.trackCount).isEqualTo(0)
        assertThat(stats.totalListeningMs).isEqualTo(0L)
        assertThat(stats.completedPlays).isEqualTo(0L)
        assertThat(stats.topTracks).isEmpty()
        assertThat(stats.topArtists).isEmpty()
        assertThat(stats.recentTracks).isEmpty()
    }

    @Test
    fun playbackUpdatesKeepRealTotalsAndRankByDurationOrLastTimestamp() = runBlocking {
        val dao = db.songPlayStatsDao()
        val summaries = Channel<RecordedListeningStats>(Channel.CONFLATED)
        val observer = launch {
            dao.observeAll().collect { summaries.send(summarizeRecordedListening(it)) }
        }
        try {
            assertThat(withTimeout(5_000) { summaries.receive() }.trackCount).isEqualTo(0)
            db.withTransaction {
                dao.upsert(record("partial", "Alpha", 90_000L, plays = 0, lastPlayed = 1_000L))
                dao.upsert(record("completed", "alpha", 60_000L, plays = 2, lastPlayed = 4_000L))
                dao.upsert(record("count-only", "Other", 0L, plays = 3, lastPlayed = 3_000L))
                dao.upsert(record("timestamp-missing", "Beta", 141_000L, plays = 0, lastPlayed = 0L))
                dao.upsert(SongPlayStatsEntity(trackKey = "skip-only", skipCount = 2, lastPlayedAtMillis = 9_000L))
            }

            val stats = withTimeout(5_000) { summaries.receive() }

            assertThat(stats.trackCount).isEqualTo(4)
            assertThat(stats.totalListeningMs).isEqualTo(291_000L)
            assertThat(stats.completedPlays).isEqualTo(5L)
            assertThat(stats.topTracks.map { it.trackKey })
                .containsExactly("timestamp-missing", "partial", "completed").inOrder()
            assertThat(stats.recentTracks.map { it.trackKey })
                .containsExactly("completed", "count-only", "partial").inOrder()
            assertThat(stats.recentTracks.map { it.lastPlayedAtMillis })
                .containsExactly(4_000L, 3_000L, 1_000L).inOrder()
            assertThat(stats.topArtists).containsExactly(
                RecordedListeningArtist("Alpha", 150_000L),
                RecordedListeningArtist("Beta", 141_000L),
            ).inOrder()
        } finally {
            observer.cancel()
        }
    }

    private fun record(key: String, artist: String, duration: Long, plays: Int, lastPlayed: Long) =
        SongPlayStatsEntity(
            trackKey = key,
            title = key,
            artist = artist,
            totalPlayTimeMs = duration,
            playCount = plays,
            lastPlayedAtMillis = lastPlayed,
        )
}
