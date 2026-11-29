package com.pcxx.earhaven.nativeapp

import android.app.Application
import com.pcxx.earhaven.nativeapp.data.RoomRepositories
import com.pcxx.earhaven.nativeapp.data.db.LibraryDatabase
import com.pcxx.earhaven.nativeapp.domain.AudioRepository
import com.pcxx.earhaven.nativeapp.domain.CoverRepository
import com.pcxx.earhaven.nativeapp.domain.CreatorRepository
import com.pcxx.earhaven.nativeapp.domain.ImportJobRepository
import com.pcxx.earhaven.nativeapp.domain.MediaSourceRepository
import com.pcxx.earhaven.nativeapp.domain.PlaybackProgressRepository
import com.pcxx.earhaven.nativeapp.domain.PlaylistRepository
import com.pcxx.earhaven.nativeapp.domain.SettingsRepository
import com.pcxx.earhaven.nativeapp.domain.TagRepository
import com.pcxx.earhaven.nativeapp.domain.ThemeRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
internal object RepositoryModule {
    @Provides
    @Singleton
    fun repositories(application: Application, database: LibraryDatabase): RoomRepositories =
        RoomRepositories(database, File(application.filesDir, "audio_artwork"))

    @Provides
    @Singleton
    fun audioRepository(repositories: RoomRepositories): AudioRepository = repositories.audio

    @Provides
    @Singleton
    fun creatorRepository(repositories: RoomRepositories): CreatorRepository = repositories.creators

    @Provides
    @Singleton
    fun tagRepository(repositories: RoomRepositories): TagRepository = repositories.tags

    @Provides
    @Singleton
    fun playlistRepository(repositories: RoomRepositories): PlaylistRepository = repositories.playlists

    @Provides
    @Singleton
    fun playbackProgressRepository(repositories: RoomRepositories): PlaybackProgressRepository = repositories.progress

    @Provides
    @Singleton
    fun coverRepository(repositories: RoomRepositories): CoverRepository = repositories.covers

    @Provides
    @Singleton
    fun importJobRepository(repositories: RoomRepositories): ImportJobRepository = repositories.importJobs

    @Provides
    @Singleton
    fun mediaSourceRepository(repositories: RoomRepositories): MediaSourceRepository = repositories.mediaSources

    @Provides
    @Singleton
    fun settingsRepository(repositories: RoomRepositories): SettingsRepository = repositories.settings

    @Provides
    @Singleton
    fun themeRepository(repositories: RoomRepositories): ThemeRepository = repositories.themes
}
