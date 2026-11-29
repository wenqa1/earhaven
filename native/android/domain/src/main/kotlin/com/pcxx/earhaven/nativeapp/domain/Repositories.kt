package com.pcxx.earhaven.nativeapp.domain

data class Creator(val id: String, val name: String)
data class Tag(val id: String, val name: String)
data class Playlist(val id: String, val name: String)
data class PlaybackProgress(val audioLocationId: String, val positionMs: Long)
data class Cover(val id: String, val audioId: String)
data class ImportJob(val id: String, val displayName: String)
data class MediaSource(val id: String, val name: String, val credentialRef: String? = null)
data class Settings(val defaultSleepMinutes: Int? = null)
data class Theme(val id: String, val name: String)

interface Repository<T> {
    suspend fun get(id: String): T?
    suspend fun list(): List<T>
    suspend fun save(value: T)
    suspend fun remove(id: String)
}

interface AudioRepository : Repository<AudioItem>
interface CreatorRepository : Repository<Creator>
interface TagRepository : Repository<Tag>
interface PlaylistRepository : Repository<Playlist>
interface PlaybackProgressRepository : Repository<PlaybackProgress>
interface CoverRepository : Repository<Cover>
interface ImportJobRepository : Repository<ImportJob>
interface MediaSourceRepository : Repository<MediaSource>
interface ThemeRepository : Repository<Theme>

interface SettingsRepository {
    suspend fun get(): Settings
    suspend fun save(settings: Settings)
}
