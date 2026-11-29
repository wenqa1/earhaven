package com.pcxx.earhaven.nativeapp.data

import com.pcxx.earhaven.nativeapp.data.db.AudioEntity
import com.pcxx.earhaven.nativeapp.data.db.AudioLocationEntity
import com.pcxx.earhaven.nativeapp.data.db.AudioTagEntity
import com.pcxx.earhaven.nativeapp.data.db.CoverEntity
import com.pcxx.earhaven.nativeapp.data.db.CreatorEntity
import com.pcxx.earhaven.nativeapp.data.db.ImportJobEntity
import com.pcxx.earhaven.nativeapp.data.db.LibraryDatabase
import com.pcxx.earhaven.nativeapp.data.db.MediaSourceEntity
import com.pcxx.earhaven.nativeapp.data.db.PlaybackProgressEntity
import com.pcxx.earhaven.nativeapp.data.db.PlaylistEntity
import com.pcxx.earhaven.nativeapp.data.db.PlaylistEntryEntity
import com.pcxx.earhaven.nativeapp.data.db.SleepSettingsEntity
import com.pcxx.earhaven.nativeapp.data.db.TagEntity
import com.pcxx.earhaven.nativeapp.data.db.ThemeDefinitionEntity
import com.pcxx.earhaven.nativeapp.domain.AudioItem
import com.pcxx.earhaven.nativeapp.domain.AudioLocation
import com.pcxx.earhaven.nativeapp.domain.AudioOrigin
import com.pcxx.earhaven.nativeapp.domain.AudioRepository
import com.pcxx.earhaven.nativeapp.domain.AudioTag
import com.pcxx.earhaven.nativeapp.domain.Cover
import com.pcxx.earhaven.nativeapp.domain.CoverMode
import com.pcxx.earhaven.nativeapp.domain.CoverRepository
import com.pcxx.earhaven.nativeapp.domain.Creator
import com.pcxx.earhaven.nativeapp.domain.CreatorRepository
import com.pcxx.earhaven.nativeapp.domain.ImportJob
import com.pcxx.earhaven.nativeapp.domain.ImportJobRepository
import com.pcxx.earhaven.nativeapp.domain.ImportStage
import com.pcxx.earhaven.nativeapp.domain.MediaSource
import com.pcxx.earhaven.nativeapp.domain.MediaSourceRepository
import com.pcxx.earhaven.nativeapp.domain.PlaybackProgress
import com.pcxx.earhaven.nativeapp.domain.PlaybackProgressRepository
import com.pcxx.earhaven.nativeapp.domain.Playlist
import com.pcxx.earhaven.nativeapp.domain.PlaylistEntry
import com.pcxx.earhaven.nativeapp.domain.PlaylistRepository
import com.pcxx.earhaven.nativeapp.domain.Repository
import com.pcxx.earhaven.nativeapp.domain.Settings
import com.pcxx.earhaven.nativeapp.domain.SettingsRepository
import com.pcxx.earhaven.nativeapp.domain.Tag
import com.pcxx.earhaven.nativeapp.domain.TagRepository
import com.pcxx.earhaven.nativeapp.domain.Theme
import com.pcxx.earhaven.nativeapp.domain.ThemeRepository
import java.io.File
import java.net.URI
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class RoomRepositories(private val database: LibraryDatabase, private val artworkDirectory: File) {
    private val dao = database.libraryDao()
    private val audioRecords = RoomRepository(
        dao::audio, dao::listAudio, ::saveAudio, dao::deleteAudio, ::readAudio, AudioItem::toEntity,
    )

    val audio: AudioRepository = object : AudioRepository, Repository<AudioItem> by audioRecords {
        override suspend fun locations(audioId: String): List<AudioLocation> = withContext(Dispatchers.IO) {
            dao.listLocations(audioId).map(AudioLocationEntity::toDomain)
        }

        override suspend fun saveLocation(location: AudioLocation) = withContext(Dispatchers.IO) {
            val row = location.toEntity()
            database.runInTransaction {
                val previous = dao.location(row.id)
                require(previous == null || previous.audioId == row.audioId)
                row.localPath?.let { path ->
                    val match = dao.localLocationAt(row.audioId, path)
                    require(match == null || match.id == row.id) { "Local audio location is already registered" }
                }
                dao.upsertLocation(row)
            }
        }

        override suspend fun removeLocation(id: String) = withContext(Dispatchers.IO) {
            dao.deleteLocation(id)
        }
    }

    val creators: CreatorRepository = object : CreatorRepository, Repository<Creator> by RoomRepository(
        dao::creator, dao::listCreators, dao::upsertCreator, dao::deleteCreator,
        { Creator(it.id, it.name, it.createdAt) }, { CreatorEntity(uuid(it.id), it.name, time(it.createdAt)) },
    ) {}

    val tags: TagRepository = object : TagRepository, Repository<Tag> by RoomRepository(
        dao::tag, dao::listTags, dao::upsertTag, dao::deleteTag,
        { Tag(it.id, it.name, it.createdAt) }, { TagEntity(uuid(it.id), it.name, time(it.createdAt)) },
    ) {
        override suspend fun linksForAudio(audioId: String): List<AudioTag> = withContext(Dispatchers.IO) {
            dao.listAudioTags(audioId).map { AudioTag(it.id, it.audioId, it.tagId, it.createdAt) }
        }

        override suspend fun saveLink(link: AudioTag) = withContext(Dispatchers.IO) {
            val row = AudioTagEntity(uuid(link.id), uuid(link.audioId), uuid(link.tagId), time(link.createdAt))
            database.runInTransaction {
                require(dao.listAudioTags(row.audioId).none { it.id != row.id && it.tagId == row.tagId })
                dao.upsertAudioTag(row)
            }
        }

        override suspend fun removeLink(id: String) = withContext(Dispatchers.IO) { dao.deleteAudioTag(id) }

        override suspend fun merge(sourceId: String, targetId: String): Boolean = withContext(Dispatchers.IO) {
            dao.mergeTags(sourceId, targetId)
        }
    }

    val playlists: PlaylistRepository = object : PlaylistRepository, Repository<Playlist> by RoomRepository(
        dao::playlist, dao::listPlaylists, dao::upsertPlaylist, dao::deletePlaylist,
        { Playlist(it.id, it.name, it.createdAt) }, { PlaylistEntity(uuid(it.id), it.name, time(it.createdAt)) },
    ) {
        override suspend fun entries(playlistId: String): List<PlaylistEntry> = withContext(Dispatchers.IO) {
            dao.listPlaylistEntries(playlistId).map {
                PlaylistEntry(it.id, it.playlistId, it.audioId, it.position, it.createdAt)
            }
        }

        override suspend fun replaceEntries(playlistId: String, entries: List<PlaylistEntry>) = withContext(Dispatchers.IO) {
            require(entries.all { it.playlistId == playlistId && it.position >= 0 })
            require(entries.map(PlaylistEntry::position).distinct().size == entries.size)
            val rows = entries.map {
                PlaylistEntryEntity(uuid(it.id), uuid(it.playlistId), uuid(it.audioId), it.position, time(it.createdAt))
            }
            database.runInTransaction {
                requireNotNull(dao.playlist(playlistId))
                dao.deletePlaylistEntries(playlistId)
                dao.insertPlaylistEntries(rows)
            }
        }
    }

    val progress: PlaybackProgressRepository = object : PlaybackProgressRepository,
        Repository<PlaybackProgress> by RoomRepository(
            dao::readProgress, dao::listProgress, dao::upsertProgress, dao::deleteProgress,
            { PlaybackProgress(it.audioLocationId, it.positionMs, it.updatedAt) },
            {
                require(it.positionMs >= 0)
                PlaybackProgressEntity(uuid(it.audioLocationId), it.positionMs, time(it.updatedAt))
            },
        ) {}

    val covers: CoverRepository = object : CoverRepository, Repository<Cover> by RoomRepository(
        dao::cover, dao::listCovers, ::saveCover, ::removeCover,
        { Cover(it.id, it.audioId, CoverMode.valueOf(it.kind.uppercase()), it.path, it.framePositionMs, it.isSelected, it.createdAt) },
        Cover::toEntity,
    ) {}

    val importJobs: ImportJobRepository = object : ImportJobRepository, Repository<ImportJob> by RoomRepository(
        dao::importJob, dao::listImportJobs, dao::upsertImportJob, dao::deleteImportJob,
        ImportJobEntity::toDomain, ImportJob::toEntity,
    ) {}

    val mediaSources: MediaSourceRepository = object : MediaSourceRepository,
        Repository<MediaSource> by RoomRepository(
            dao::mediaSource, dao::listMediaSources, dao::upsertMediaSource, dao::deleteMediaSource,
            { MediaSource(it.id, it.name, it.credentialRef, it.createdAt) },
            { MediaSourceEntity(uuid(it.id), it.name, it.credentialRef, time(it.createdAt)) },
        ) {}

    val settings: SettingsRepository = object : SettingsRepository {
        override suspend fun get(): Settings = withContext(Dispatchers.IO) {
            dao.sleepSettings(SLEEP_SETTINGS_ID)?.let { Settings(it.defaultSleepMinutes, it.updatedAt) } ?: Settings()
        }

        override suspend fun save(settings: Settings) = withContext(Dispatchers.IO) {
            val minutes = settings.defaultSleepMinutes
            require(minutes == null || minutes > 0)
            dao.upsertSleepSettings(SleepSettingsEntity(SLEEP_SETTINGS_ID, minutes, time(settings.updatedAt)))
        }
    }

    val themes: ThemeRepository = object : ThemeRepository, Repository<Theme> by RoomRepository(
        dao::theme, dao::listThemes, dao::upsertTheme, dao::deleteTheme,
        { Theme(it.id, it.name, it.material, it.base, it.accent, it.homeWallpaperPath, it.playerWallpaperPath, it.playerSkin, it.createdAt) },
        { ThemeDefinitionEntity(uuid(it.id), it.name, it.material, it.base, it.accent, it.homeWallpaperPath, it.playerWallpaperPath, it.playerSkin, time(it.createdAt)) },
    ) {}

    private fun readAudio(row: AudioEntity): AudioItem {
        val artwork = dao.selectedCover(row.id)?.path?.takeIf(::isFileName)
            ?.let { File(artworkDirectory, it).takeIf(File::isFile)?.absolutePath }
        return row.toAudioItem(artwork)
    }

    private fun saveAudio(row: AudioEntity) = database.runInTransaction {
        row.dedupeKey?.let { key ->
            val existing = dao.audioByDedupeKey(key)
            require(existing == null || existing.id == row.id) { "Audio content is already registered" }
        }
        val selectedCover = dao.selectedCover(row.id)
        dao.upsertAudio(if (selectedCover == null) row else row.copy(coverMode = selectedCover.kind))
    }

    private fun saveCover(row: CoverEntity) = database.runInTransaction {
        val previous = dao.cover(row.id)
        require(previous == null || previous.audioId == row.audioId)
        if (row.isSelected) dao.clearSelectedCovers(row.audioId)
        dao.upsertCover(row)
        if (row.isSelected) dao.updateCoverMode(row.audioId, row.kind)
        else if (previous?.isSelected == true) dao.updateCoverMode(row.audioId, "auto")
    }

    private fun removeCover(id: String) = database.runInTransaction {
        val row = dao.cover(id)
        dao.deleteCover(id)
        if (row?.isSelected == true) dao.updateCoverMode(row.audioId, "auto")
    }

    private companion object {
        const val SLEEP_SETTINGS_ID = "00000000-0000-0000-0000-000000000000"
    }
}

private class RoomRepository<T, Row>(
    private val getRow: (String) -> Row?,
    private val listRows: () -> List<Row>,
    private val saveRow: (Row) -> Unit,
    private val removeRow: (String) -> Unit,
    private val toDomain: (Row) -> T,
    private val toRow: (T) -> Row,
) : Repository<T> {
    override suspend fun get(id: String): T? = withContext(Dispatchers.IO) { getRow(id)?.let(toDomain) }
    override suspend fun list(): List<T> = withContext(Dispatchers.IO) { listRows().map(toDomain) }
    override suspend fun save(value: T) = withContext(Dispatchers.IO) { saveRow(toRow(value)) }
    override suspend fun remove(id: String) = withContext(Dispatchers.IO) { removeRow(id) }
}

fun AudioEntity.toAudioItem(artworkPath: String? = null) = AudioItem(
    id, title, artist, durationMs, artworkPath, AudioOrigin.valueOf(origin.uppercase()),
    dedupeKey, CoverMode.valueOf(coverMode.uppercase()), creatorId, createdAt,
)

private fun AudioItem.toEntity(): AudioEntity {
    require(durationMs >= 0)
    return AudioEntity(uuid(id), title, artist, durationMs, origin.name.lowercase(), dedupeKey,
        coverMode.name.lowercase(), creatorId?.let(::uuid), time(createdAt))
}

private fun AudioLocationEntity.toDomain() = AudioLocation(id, audioId, localPath, webDavUrl, sourceId, isAvailable, createdAt)

private fun AudioLocation.toEntity(): AudioLocationEntity {
    val path = localPath
    val url = webDavUrl
    if (path != null) {
        val contentUri = path.startsWith("content://") && runCatching {
            val address = URI(path)
            !address.rawAuthority.isNullOrBlank() && address.rawUserInfo == null
        }.getOrDefault(false)
        require((isFileName(path) || contentUri) && url == null && sourceId == null)
    } else {
        require(url != null && sourceId != null)
        val address = runCatching { URI(url) }.getOrNull()
        require(address?.scheme?.lowercase() in setOf("http", "https") && address?.host != null && address.rawUserInfo == null) {
            "Invalid WebDAV audio location"
        }
    }
    return AudioLocationEntity(uuid(id), uuid(audioId), path, url, sourceId?.let(::uuid), isAvailable, time(createdAt))
}

private fun Cover.toEntity(): CoverEntity {
    require(isFileName(path))
    val position = framePositionMs
    require(if (kind == CoverMode.FRAME) position != null && position >= 0 else position == null)
    return CoverEntity(uuid(id), uuid(audioId), kind.name.lowercase(), path, position, isSelected, time(createdAt))
}

private fun ImportJobEntity.toDomain() = ImportJob(
    id, displayName, ImportStage.valueOf(stage.uppercase()), progress,
    if (candidateFramePositions.isEmpty()) emptyList() else candidateFramePositions.split(',').map(String::toLong),
    createdAt,
)

private fun ImportJob.toEntity(): ImportJobEntity {
    require(progress in 0.0..1.0 && candidateFramePositionsMs.all { it >= 0 })
    return ImportJobEntity(uuid(id), displayName, stage.name.lowercase(), progress,
        candidateFramePositionsMs.joinToString(","), time(createdAt))
}

private fun isFileName(name: String): Boolean =
    name.isNotEmpty() && name != "." && name != ".." && '/' !in name && '\\' !in name

private fun uuid(id: String): String {
    require(runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)) { "Expected a UUID" }
    return id
}

private fun time(value: Long): Long = if (value == 0L) System.currentTimeMillis() else value
