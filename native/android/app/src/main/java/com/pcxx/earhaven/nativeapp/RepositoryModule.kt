package com.pcxx.earhaven.nativeapp

import com.pcxx.earhaven.nativeapp.data.InMemoryAudioRepository
import com.pcxx.earhaven.nativeapp.data.InMemoryCoverRepository
import com.pcxx.earhaven.nativeapp.data.InMemoryCreatorRepository
import com.pcxx.earhaven.nativeapp.data.InMemoryImportJobRepository
import com.pcxx.earhaven.nativeapp.data.InMemoryMediaSourceRepository
import com.pcxx.earhaven.nativeapp.data.InMemoryPlaybackProgressRepository
import com.pcxx.earhaven.nativeapp.data.InMemoryPlaylistRepository
import com.pcxx.earhaven.nativeapp.data.InMemorySettingsRepository
import com.pcxx.earhaven.nativeapp.data.InMemoryTagRepository
import com.pcxx.earhaven.nativeapp.data.InMemoryThemeRepository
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
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
internal object RepositoryModule {
    @Provides
    @Singleton
    fun audioRepository(): AudioRepository = InMemoryAudioRepository()

    @Provides
    @Singleton
    fun creatorRepository(): CreatorRepository = InMemoryCreatorRepository()

    @Provides
    @Singleton
    fun tagRepository(): TagRepository = InMemoryTagRepository()

    @Provides
    @Singleton
    fun playlistRepository(): PlaylistRepository = InMemoryPlaylistRepository()

    @Provides
    @Singleton
    fun playbackProgressRepository(): PlaybackProgressRepository = InMemoryPlaybackProgressRepository()

    @Provides
    @Singleton
    fun coverRepository(): CoverRepository = InMemoryCoverRepository()

    @Provides
    @Singleton
    fun importJobRepository(): ImportJobRepository = InMemoryImportJobRepository()

    @Provides
    @Singleton
    fun mediaSourceRepository(): MediaSourceRepository = InMemoryMediaSourceRepository()

    @Provides
    @Singleton
    fun settingsRepository(): SettingsRepository = InMemorySettingsRepository()

    @Provides
    @Singleton
    fun themeRepository(): ThemeRepository = InMemoryThemeRepository()
}
