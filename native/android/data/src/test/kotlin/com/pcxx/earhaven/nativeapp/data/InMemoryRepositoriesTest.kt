package com.pcxx.earhaven.nativeapp.data

import com.pcxx.earhaven.nativeapp.domain.AudioItem
import com.pcxx.earhaven.nativeapp.domain.Cover
import com.pcxx.earhaven.nativeapp.domain.Creator
import com.pcxx.earhaven.nativeapp.domain.ImportJob
import com.pcxx.earhaven.nativeapp.domain.MediaSource
import com.pcxx.earhaven.nativeapp.domain.PlaybackProgress
import com.pcxx.earhaven.nativeapp.domain.Playlist
import com.pcxx.earhaven.nativeapp.domain.Repository
import com.pcxx.earhaven.nativeapp.domain.Settings
import com.pcxx.earhaven.nativeapp.domain.SettingsRepository
import com.pcxx.earhaven.nativeapp.domain.Tag
import com.pcxx.earhaven.nativeapp.domain.Theme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InMemoryRepositoriesTest {
    @Test
    fun audio() {
        val track = AudioItem("audio", "Rain", "Creator", 10_000L)
        assertRepository(::InMemoryAudioRepository, track.id, track, track.copy(title = "Soft rain"))
    }

    @Test
    fun creator() {
        val creator = Creator("creator", "Creator")
        assertRepository(::InMemoryCreatorRepository, creator.id, creator, creator.copy(name = "New name"))
    }

    @Test
    fun tag() {
        val tag = Tag("tag", "Quiet")
        assertRepository(::InMemoryTagRepository, tag.id, tag, tag.copy(name = "Sleep"))
    }

    @Test
    fun playlist() {
        val playlist = Playlist("playlist", "Evening")
        assertRepository(::InMemoryPlaylistRepository, playlist.id, playlist, playlist.copy(name = "Rain"))
    }

    @Test
    fun progressByLocation() {
        val saved = PlaybackProgress("location", 100L)
        assertRepository(::InMemoryPlaybackProgressRepository, saved.audioLocationId, saved, saved.copy(positionMs = 200L))
    }

    @Test
    fun cover() {
        val cover = Cover("cover", "audio")
        assertRepository(::InMemoryCoverRepository, cover.id, cover, cover.copy(audioId = "replacement"))
    }

    @Test
    fun importJob() {
        val job = ImportJob("import", "Rain")
        assertRepository(::InMemoryImportJobRepository, job.id, job, job.copy(displayName = "Soft rain"))
    }

    @Test
    fun mediaSource() {
        val source = MediaSource("source", "Remote library")
        assertRepository(::InMemoryMediaSourceRepository, source.id, source, source.copy(name = "Archive"))
    }

    @Test
    fun settings() = runBlocking {
        val repository: SettingsRepository = InMemorySettingsRepository()
        assertEquals(Settings(), repository.get())
        repository.save(Settings(defaultSleepMinutes = 30))
        assertEquals(Settings(defaultSleepMinutes = 30), repository.get())
        assertEquals(Settings(), InMemorySettingsRepository().get())
    }

    @Test
    fun theme() {
        val theme = Theme("theme", "Dark")
        assertRepository(::InMemoryThemeRepository, theme.id, theme, theme.copy(name = "Midnight"))
    }

    private fun <T> assertRepository(create: () -> Repository<T>, id: String, first: T, replacement: T) = runBlocking {
        val repository = create()
        assertNull(repository.get(id))
        repository.save(first)
        val snapshot = repository.list()
        assertEquals(first, repository.get(id))
        assertNull(create().get(id))
        repository.save(replacement)
        assertEquals(listOf(first), snapshot)
        assertEquals(listOf(replacement), repository.list())
        assertEquals(replacement, repository.get(id))
        repository.remove(id)
        assertNull(repository.get(id))
        assertEquals(emptyList<T>(), repository.list())
    }
}
