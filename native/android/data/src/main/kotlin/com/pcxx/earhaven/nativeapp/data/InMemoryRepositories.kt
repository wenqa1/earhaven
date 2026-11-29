package com.pcxx.earhaven.nativeapp.data

import com.pcxx.earhaven.nativeapp.domain.AudioItem
import com.pcxx.earhaven.nativeapp.domain.AudioRepository
import com.pcxx.earhaven.nativeapp.domain.Cover
import com.pcxx.earhaven.nativeapp.domain.CoverRepository
import com.pcxx.earhaven.nativeapp.domain.Creator
import com.pcxx.earhaven.nativeapp.domain.CreatorRepository
import com.pcxx.earhaven.nativeapp.domain.ImportJob
import com.pcxx.earhaven.nativeapp.domain.ImportJobRepository
import com.pcxx.earhaven.nativeapp.domain.MediaSource
import com.pcxx.earhaven.nativeapp.domain.MediaSourceRepository
import com.pcxx.earhaven.nativeapp.domain.PlaybackProgress
import com.pcxx.earhaven.nativeapp.domain.PlaybackProgressRepository
import com.pcxx.earhaven.nativeapp.domain.Playlist
import com.pcxx.earhaven.nativeapp.domain.PlaylistRepository
import com.pcxx.earhaven.nativeapp.domain.Repository
import com.pcxx.earhaven.nativeapp.domain.Settings
import com.pcxx.earhaven.nativeapp.domain.SettingsRepository
import com.pcxx.earhaven.nativeapp.domain.Tag
import com.pcxx.earhaven.nativeapp.domain.TagRepository
import com.pcxx.earhaven.nativeapp.domain.Theme
import com.pcxx.earhaven.nativeapp.domain.ThemeRepository

class InMemoryAudioRepository : AudioRepository,
    Repository<AudioItem> by InMemoryRepository(AudioItem::id)

class InMemoryCreatorRepository : CreatorRepository,
    Repository<Creator> by InMemoryRepository(Creator::id)

class InMemoryTagRepository : TagRepository,
    Repository<Tag> by InMemoryRepository(Tag::id)

class InMemoryPlaylistRepository : PlaylistRepository,
    Repository<Playlist> by InMemoryRepository(Playlist::id)

class InMemoryPlaybackProgressRepository : PlaybackProgressRepository,
    Repository<PlaybackProgress> by InMemoryRepository(PlaybackProgress::audioLocationId)

class InMemoryCoverRepository : CoverRepository,
    Repository<Cover> by InMemoryRepository(Cover::id)

class InMemoryImportJobRepository : ImportJobRepository,
    Repository<ImportJob> by InMemoryRepository(ImportJob::id)

class InMemoryMediaSourceRepository : MediaSourceRepository,
    Repository<MediaSource> by InMemoryRepository(MediaSource::id)

class InMemoryThemeRepository : ThemeRepository,
    Repository<Theme> by InMemoryRepository(Theme::id)

class InMemorySettingsRepository : SettingsRepository {
    @Volatile
    private var settings = Settings()

    override suspend fun get(): Settings = settings

    override suspend fun save(settings: Settings) {
        this.settings = settings
    }
}

private class InMemoryRepository<T>(private val idOf: (T) -> String) : Repository<T> {
    private val values = linkedMapOf<String, T>()

    override suspend fun get(id: String): T? = synchronized(values) { values[id] }

    override suspend fun list(): List<T> = synchronized(values) { values.values.toList() }

    override suspend fun save(value: T) {
        synchronized(values) { values[idOf(value)] = value }
    }

    override suspend fun remove(id: String) {
        synchronized(values) { values.remove(id) }
    }
}
