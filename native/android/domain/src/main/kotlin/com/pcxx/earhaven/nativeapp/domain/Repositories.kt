package com.pcxx.earhaven.nativeapp.domain

enum class AudioOrigin { LOCAL_AUDIO, VIDEO, WEBDAV }
enum class CoverMode { AUTO, FRAME, CUSTOM }
enum class ImportStage { QUEUED, PROBING, EXTRACTING, COVERING, CONFIRMING, DONE, FAILED, CANCELED }

// Timestamps are UTC milliseconds since the Unix epoch.
data class Creator(val id: String, val name: String, val createdAt: Long = 0L)
data class Tag(val id: String, val name: String, val createdAt: Long = 0L)
data class Playlist(val id: String, val name: String, val createdAt: Long = 0L)

data class AudioLocation(
    val id: String,
    val audioId: String,
    val localPath: String? = null,
    val webDavUrl: String? = null,
    val sourceId: String? = null,
    val isAvailable: Boolean = true,
    val createdAt: Long = 0L,
)

data class AudioTag(val id: String, val audioId: String, val tagId: String, val createdAt: Long = 0L)

data class PlaylistEntry(
    val id: String,
    val playlistId: String,
    val audioId: String,
    val position: Int,
    val createdAt: Long = 0L,
)

data class PlaybackProgress(val audioLocationId: String, val positionMs: Long, val updatedAt: Long = 0L)

data class Cover(
    val id: String,
    val audioId: String,
    val kind: CoverMode = CoverMode.AUTO,
    val path: String = "",
    val framePositionMs: Long? = null,
    val isSelected: Boolean = false,
    val createdAt: Long = 0L,
)

data class ImportJob(
    val id: String,
    val displayName: String,
    val stage: ImportStage = ImportStage.QUEUED,
    val progress: Double = 0.0,
    val candidateFramePositionsMs: List<Long> = emptyList(),
    val createdAt: Long = 0L,
)

data class MediaSource(val id: String, val name: String, val credentialRef: String? = null, val createdAt: Long = 0L)
data class Settings(val defaultSleepMinutes: Int? = null, val updatedAt: Long = 0L)

data class Theme(
    val id: String,
    val name: String,
    val material: String = "solid",
    val base: String = "system",
    val accent: String = "system",
    val homeWallpaperPath: String? = null,
    val playerWallpaperPath: String? = null,
    val playerSkin: String = "default",
    val createdAt: Long = 0L,
)

interface Repository<T> {
    suspend fun get(id: String): T?
    suspend fun list(): List<T>
    suspend fun save(value: T)
    suspend fun remove(id: String)
}

interface AudioRepository : Repository<AudioItem> {
    suspend fun locations(audioId: String): List<AudioLocation>
    suspend fun saveLocation(location: AudioLocation)
    suspend fun removeLocation(id: String)
}
interface CreatorRepository : Repository<Creator>
interface TagRepository : Repository<Tag> {
    suspend fun linksForAudio(audioId: String): List<AudioTag>
    suspend fun saveLink(link: AudioTag)
    suspend fun removeLink(id: String)
    suspend fun merge(sourceId: String, targetId: String): Boolean
}
interface PlaylistRepository : Repository<Playlist> {
    suspend fun entries(playlistId: String): List<PlaylistEntry>
    suspend fun replaceEntries(playlistId: String, entries: List<PlaylistEntry>)
}
interface PlaybackProgressRepository : Repository<PlaybackProgress>
interface CoverRepository : Repository<Cover>
interface ImportJobRepository : Repository<ImportJob>
interface MediaSourceRepository : Repository<MediaSource>
interface ThemeRepository : Repository<Theme>

interface SettingsRepository {
    suspend fun get(): Settings
    suspend fun save(settings: Settings)
}
