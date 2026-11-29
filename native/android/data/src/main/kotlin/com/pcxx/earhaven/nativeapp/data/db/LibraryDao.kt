package com.pcxx.earhaven.nativeapp.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert

@Dao
abstract class LibraryDao {
    @Query("SELECT * FROM audio WHERE id = :id")
    abstract fun audio(id: String): AudioEntity?

    @Query("SELECT * FROM audio WHERE dedupeKey = :dedupeKey")
    abstract fun audioByDedupeKey(dedupeKey: String): AudioEntity?

    @Query("SELECT * FROM audio ORDER BY createdAt DESC, COALESCE(dedupeKey, id), id")
    abstract fun listAudio(): List<AudioEntity>

    @Upsert
    abstract fun upsertAudio(audio: AudioEntity)

    @Query("UPDATE audio SET durationMs = :durationMs WHERE id = :audioId")
    abstract fun updateDuration(audioId: String, durationMs: Long)

    @Query("UPDATE audio SET coverMode = :mode WHERE id = :audioId")
    abstract fun updateCoverMode(audioId: String, mode: String)

    @Query("DELETE FROM audio WHERE id = :id")
    abstract fun deleteAudio(id: String)

    @Query("SELECT * FROM audio_location WHERE id = :id")
    abstract fun location(id: String): AudioLocationEntity?

    @Query("SELECT * FROM audio_location WHERE audioId = :audioId ORDER BY createdAt, id")
    abstract fun listLocations(audioId: String): List<AudioLocationEntity>

    @Query("SELECT * FROM audio_location WHERE audioId = :audioId AND localPath IS NOT NULL ORDER BY isAvailable DESC, createdAt, id LIMIT 1")
    abstract fun localLocation(audioId: String): AudioLocationEntity?

    @Query("SELECT * FROM audio_location WHERE audioId = :audioId AND localPath = :path LIMIT 1")
    abstract fun localLocationAt(audioId: String, path: String): AudioLocationEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM audio_location WHERE localPath = :path)")
    abstract fun hasLocalPath(path: String): Boolean

    @Query("SELECT localPath FROM audio_location WHERE localPath IS NOT NULL")
    abstract fun localPaths(): List<String>

    @Upsert
    abstract fun upsertLocation(location: AudioLocationEntity)

    @Query("DELETE FROM audio_location WHERE id = :id")
    abstract fun deleteLocation(id: String)

    @Query("SELECT * FROM creator WHERE id = :id")
    abstract fun creator(id: String): CreatorEntity?

    @Query("SELECT * FROM creator ORDER BY name, id")
    abstract fun listCreators(): List<CreatorEntity>

    @Upsert
    abstract fun upsertCreator(creator: CreatorEntity)

    @Query("DELETE FROM creator WHERE id = :id")
    abstract fun deleteCreator(id: String)

    @Query("SELECT * FROM tag WHERE id = :id")
    abstract fun tag(id: String): TagEntity?

    @Query("SELECT * FROM tag ORDER BY name, id")
    abstract fun listTags(): List<TagEntity>

    @Upsert
    abstract fun upsertTag(tag: TagEntity)

    @Query("DELETE FROM tag WHERE id = :id")
    abstract fun deleteTag(id: String)

    @Query("SELECT * FROM audio_tag WHERE audioId = :audioId ORDER BY createdAt, id")
    abstract fun listAudioTags(audioId: String): List<AudioTagEntity>

    @Upsert
    abstract fun upsertAudioTag(link: AudioTagEntity)

    @Query("DELETE FROM audio_tag WHERE id = :id")
    abstract fun deleteAudioTag(id: String)

    @Transaction
    open fun mergeTags(sourceId: String, targetId: String): Boolean {
        if (sourceId == targetId || tag(sourceId) == null || tag(targetId) == null) return false
        moveUniqueTagLinks(sourceId, targetId)
        deleteTag(sourceId)
        return true
    }

    @Query("""
        UPDATE audio_tag SET tagId = :targetId
        WHERE tagId = :sourceId AND audioId NOT IN (
            SELECT audioId FROM audio_tag WHERE tagId = :targetId
        )
    """)
    protected abstract fun moveUniqueTagLinks(sourceId: String, targetId: String)

    @Query("SELECT * FROM playlist WHERE id = :id")
    abstract fun playlist(id: String): PlaylistEntity?

    @Query("SELECT * FROM playlist ORDER BY name, id")
    abstract fun listPlaylists(): List<PlaylistEntity>

    @Upsert
    abstract fun upsertPlaylist(playlist: PlaylistEntity)

    @Query("DELETE FROM playlist WHERE id = :id")
    abstract fun deletePlaylist(id: String)

    @Query("SELECT * FROM playlist_entry WHERE playlistId = :playlistId ORDER BY position, id")
    abstract fun listPlaylistEntries(playlistId: String): List<PlaylistEntryEntity>

    @Insert
    abstract fun insertPlaylistEntries(entries: List<PlaylistEntryEntity>)

    @Query("DELETE FROM playlist_entry WHERE id = :id")
    abstract fun deletePlaylistEntry(id: String)

    @Query("DELETE FROM playlist_entry WHERE playlistId = :playlistId")
    abstract fun deletePlaylistEntries(playlistId: String)

    @Query("SELECT * FROM playback_progress WHERE audioLocationId = :audioLocationId")
    abstract fun readProgress(audioLocationId: String): PlaybackProgressEntity?

    @Query("SELECT * FROM playback_progress ORDER BY updatedAt DESC, audioLocationId")
    abstract fun listProgress(): List<PlaybackProgressEntity>

    @Upsert
    abstract fun upsertProgress(progress: PlaybackProgressEntity)

    @Query("DELETE FROM playback_progress WHERE audioLocationId = :audioLocationId")
    abstract fun deleteProgress(audioLocationId: String)

    @Query("SELECT * FROM cover WHERE id = :id")
    abstract fun cover(id: String): CoverEntity?

    @Query("SELECT * FROM cover ORDER BY createdAt, id")
    abstract fun listCovers(): List<CoverEntity>

    @Query("SELECT * FROM cover WHERE audioId = :audioId AND isSelected = 1 ORDER BY createdAt DESC, id LIMIT 1")
    abstract fun selectedCover(audioId: String): CoverEntity?

    @Query("""
        SELECT * FROM cover AS selected
        WHERE selected.id = (
            SELECT id FROM cover WHERE audioId = selected.audioId AND isSelected = 1
            ORDER BY createdAt DESC, id LIMIT 1
        )
    """)
    abstract fun selectedCovers(): List<CoverEntity>

    @Query("SELECT EXISTS(SELECT 1 FROM cover WHERE path = :path)")
    abstract fun hasArtworkPath(path: String): Boolean

    @Query("SELECT path FROM cover")
    abstract fun artworkPaths(): List<String>

    @Query("UPDATE cover SET isSelected = 0 WHERE audioId = :audioId AND isSelected = 1")
    abstract fun clearSelectedCovers(audioId: String)

    @Upsert
    abstract fun upsertCover(cover: CoverEntity)

    @Query("DELETE FROM cover WHERE id = :id")
    abstract fun deleteCover(id: String)

    @Query("SELECT * FROM import_job WHERE id = :id")
    abstract fun importJob(id: String): ImportJobEntity?

    @Query("SELECT * FROM import_job ORDER BY createdAt DESC, id")
    abstract fun listImportJobs(): List<ImportJobEntity>

    @Upsert
    abstract fun upsertImportJob(job: ImportJobEntity)

    @Query("DELETE FROM import_job WHERE id = :id")
    abstract fun deleteImportJob(id: String)

    @Query("SELECT * FROM sleep_settings WHERE id = :id")
    abstract fun sleepSettings(id: String): SleepSettingsEntity?

    @Query("SELECT * FROM sleep_settings ORDER BY id")
    abstract fun listSleepSettings(): List<SleepSettingsEntity>

    @Upsert
    abstract fun upsertSleepSettings(settings: SleepSettingsEntity)

    @Query("DELETE FROM sleep_settings WHERE id = :id")
    abstract fun deleteSleepSettings(id: String)

    @Query("SELECT * FROM theme_definition WHERE id = :id")
    abstract fun theme(id: String): ThemeDefinitionEntity?

    @Query("SELECT * FROM theme_definition ORDER BY name, id")
    abstract fun listThemes(): List<ThemeDefinitionEntity>

    @Upsert
    abstract fun upsertTheme(theme: ThemeDefinitionEntity)

    @Query("DELETE FROM theme_definition WHERE id = :id")
    abstract fun deleteTheme(id: String)

    @Query("SELECT * FROM media_source WHERE id = :id")
    abstract fun mediaSource(id: String): MediaSourceEntity?

    @Query("SELECT * FROM media_source ORDER BY name, id")
    abstract fun listMediaSources(): List<MediaSourceEntity>

    @Upsert
    abstract fun upsertMediaSource(source: MediaSourceEntity)

    @Query("DELETE FROM media_source WHERE id = :id")
    abstract fun deleteMediaSource(id: String)

    @Query("SELECT * FROM player_state WHERE singleton = 1")
    abstract fun readPlayerState(): PlayerStateEntity?

    @Upsert
    abstract fun upsertPlayerState(state: PlayerStateEntity)

    @Query("SELECT audioId FROM play_queue ORDER BY position")
    abstract fun readQueue(): List<String>

    @Transaction
    open fun replaceQueue(audioIds: List<String>) {
        clearQueue()
        audioIds.distinct().forEachIndexed { position, audioId -> insertQueueAudio(position, audioId) }
    }

    @Query("DELETE FROM play_queue")
    protected abstract fun clearQueue()

    @Query("INSERT INTO play_queue(position, audioId) SELECT :position, id FROM audio WHERE id = :audioId")
    protected abstract fun insertQueueAudio(position: Int, audioId: String)
}
