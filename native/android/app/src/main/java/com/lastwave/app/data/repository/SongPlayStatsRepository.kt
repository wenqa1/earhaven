package com.lastwave.app.data.repository

import com.lastwave.app.data.local.db.SongPlayStatsDao
import com.lastwave.app.data.local.db.SongPlayStatsEntity
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private fun trackKeyOf(title: String, artist: String) = "${title.trim()}|${artist.trim()}".lowercase()

/** Device-local listening time, completed plays, and skips. */
@Singleton
class SongPlayStatsRepository @Inject constructor(
    private val dao: SongPlayStatsDao,
) {
    private val writes = Mutex()
    @Volatile internal var writeGeneration = 0L
        private set

    suspend fun recordListenedMs(
        title: String,
        artist: String,
        videoId: String?,
        artworkUrl: String?,
        listenedMs: Long,
        completed: Boolean,
        skipped: Boolean = false,
        generation: Long = writeGeneration,
        currentTitle: suspend () -> String? = { null },
    ) {
        if (title.isBlank() || artist.isBlank() || listenedMs <= 0L) return
        if (artist.equals("Podcast", ignoreCase = true)) return
        writes.withLock {
            if (generation != writeGeneration) return@withLock
            val resolvedTitle = currentTitle()?.takeIf(String::isNotBlank) ?: title
            val key = trackKeyOf(resolvedTitle, artist)
            val existing = dao.find(key)
            dao.upsert(
                (existing ?: SongPlayStatsEntity(trackKey = key, artist = artist)).copy(
                    title = resolvedTitle,
                    videoId = videoId ?: existing?.videoId,
                    artworkUrl = artworkUrl ?: existing?.artworkUrl,
                    totalPlayTimeMs = (existing?.totalPlayTimeMs ?: 0L) + listenedMs,
                    playCount = (existing?.playCount ?: 0) + if (completed) 1 else 0,
                    skipCount = (existing?.skipCount ?: 0) + if (skipped) 1 else 0,
                    lastPlayedAtMillis = System.currentTimeMillis(),
                ),
            )
        }
    }

    suspend fun mostPlayedSince(days: Int = 30, limit: Int = 100): List<SongPlayStatsEntity> =
        dao.mostPlayedSince(System.currentTimeMillis() - days * 86_400_000L, limit)

    suspend fun recentlyPlayed(limit: Int = 20): List<SongPlayStatsEntity> = dao.recentlyPlayed(limit)

    suspend fun clearAll() = writes.withLock {
        dao.clearAll()
        writeGeneration++
        Unit
    }

    suspend fun renameTrack(oldTitle: String, newTitle: String, artist: String) {
        if (oldTitle.isBlank() || newTitle.isBlank() || artist.isBlank()) return
        if (artist.equals("Podcast", ignoreCase = true)) return
        writes.withLock {
            dao.renameTrack(
                oldKey = trackKeyOf(oldTitle, artist),
                newKey = trackKeyOf(newTitle, artist),
                title = newTitle,
                artist = artist,
            )
        }
    }

    suspend fun skipCountFor(title: String, artist: String): Int =
        dao.find(trackKeyOf(title, artist))?.skipCount ?: 0
}
