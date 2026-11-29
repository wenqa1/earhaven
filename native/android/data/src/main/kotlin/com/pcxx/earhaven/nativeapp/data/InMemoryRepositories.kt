package com.pcxx.earhaven.nativeapp.data

import com.pcxx.earhaven.nativeapp.domain.AudioItem
import com.pcxx.earhaven.nativeapp.domain.AudioLocation
import com.pcxx.earhaven.nativeapp.domain.AudioRepository
import com.pcxx.earhaven.nativeapp.domain.AudioTag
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
import com.pcxx.earhaven.nativeapp.domain.PlaylistEntry
import com.pcxx.earhaven.nativeapp.domain.PlaylistRepository
import com.pcxx.earhaven.nativeapp.domain.Repository
import com.pcxx.earhaven.nativeapp.domain.Settings
import com.pcxx.earhaven.nativeapp.domain.SettingsRepository
import com.pcxx.earhaven.nativeapp.domain.Tag
import com.pcxx.earhaven.nativeapp.domain.TagRepository
import com.pcxx.earhaven.nativeapp.domain.Theme
import com.pcxx.earhaven.nativeapp.domain.ThemeRepository

class InMemoryAudioRepository private constructor(private val audio: InMemoryRepository<AudioItem>) :
    AudioRepository, Repository<AudioItem> by audio {
    constructor() : this(InMemoryRepository(AudioItem::id))

    private val locations = linkedMapOf<String, AudioLocation>()

    override suspend fun locations(audioId: String): List<AudioLocation> = synchronized(locations) {
        locations.values.filter { it.audioId == audioId }
    }

    override suspend fun saveLocation(location: AudioLocation) {
        requireNotNull(audio.get(location.audioId))
        synchronized(locations) { locations[location.id] = location }
    }

    override suspend fun removeLocation(id: String) {
        synchronized(locations) { locations.remove(id) }
    }

    override suspend fun remove(id: String) {
        audio.remove(id)
        synchronized(locations) { locations.values.removeAll { it.audioId == id } }
    }
}

class InMemoryCreatorRepository : CreatorRepository,
    Repository<Creator> by InMemoryRepository(Creator::id)

class InMemoryTagRepository : TagRepository {
    private val tags = linkedMapOf<String, Tag>()
    private val links = linkedMapOf<String, AudioTag>()

    override suspend fun get(id: String): Tag? = synchronized(tags) { tags[id] }

    override suspend fun list(): List<Tag> = synchronized(tags) { tags.values.toList() }

    override suspend fun save(value: Tag) {
        synchronized(tags) { tags[value.id] = value }
    }

    override suspend fun remove(id: String) {
        synchronized(tags) {
            tags.remove(id)
            links.values.removeAll { it.tagId == id }
        }
    }

    override suspend fun linksForAudio(audioId: String): List<AudioTag> = synchronized(tags) {
        links.values.filter { it.audioId == audioId }
    }

    override suspend fun saveLink(link: AudioTag) {
        synchronized(tags) {
            require(link.tagId in tags)
            require(links.values.none { it.id != link.id && it.audioId == link.audioId && it.tagId == link.tagId })
            links[link.id] = link
        }
    }

    override suspend fun removeLink(id: String) {
        synchronized(tags) { links.remove(id) }
    }

    override suspend fun merge(sourceId: String, targetId: String): Boolean = synchronized(tags) {
        if (sourceId == targetId || sourceId !in tags || targetId !in tags) return@synchronized false
        val targetAudio = links.values.filter { it.tagId == targetId }.mapTo(HashSet(), AudioTag::audioId)
        for (link in links.values.filter { it.tagId == sourceId }) {
            if (link.audioId in targetAudio) links.remove(link.id)
            else links[link.id] = link.copy(tagId = targetId)
        }
        tags.remove(sourceId)
        true
    }
}

class InMemoryPlaylistRepository private constructor(private val playlists: InMemoryRepository<Playlist>) :
    PlaylistRepository, Repository<Playlist> by playlists {
    constructor() : this(InMemoryRepository(Playlist::id))

    private val entries = mutableMapOf<String, List<PlaylistEntry>>()

    override suspend fun entries(playlistId: String): List<PlaylistEntry> = synchronized(entries) {
        entries[playlistId].orEmpty()
    }

    override suspend fun replaceEntries(playlistId: String, entries: List<PlaylistEntry>) {
        requireNotNull(playlists.get(playlistId))
        require(entries.all { it.playlistId == playlistId && it.position >= 0 })
        require(entries.map(PlaylistEntry::position).distinct().size == entries.size)
        require(entries.map(PlaylistEntry::id).distinct().size == entries.size)
        synchronized(this.entries) { this.entries[playlistId] = entries.sortedBy(PlaylistEntry::position) }
    }

    override suspend fun remove(id: String) {
        playlists.remove(id)
        synchronized(entries) { entries.remove(id) }
    }
}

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
