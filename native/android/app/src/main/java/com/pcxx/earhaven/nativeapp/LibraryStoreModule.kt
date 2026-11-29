package com.pcxx.earhaven.nativeapp

import android.app.Application
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.components.ViewModelComponent

@Module
@InstallIn(ViewModelComponent::class)
internal object LibraryStoreModule {
    @Provides
    fun libraryStore(application: Application): LibraryStore = LibraryStore(application.applicationContext)
}
