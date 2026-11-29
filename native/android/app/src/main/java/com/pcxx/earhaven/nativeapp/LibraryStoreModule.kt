package com.pcxx.earhaven.nativeapp

import android.app.Application
import com.pcxx.earhaven.nativeapp.data.db.LibraryDatabase
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
internal object LibraryStoreModule {
    @Provides
    @Singleton
    fun database(application: Application): LibraryDatabase = LibraryDatabase.create(application)

    @Provides
    @Singleton
    fun libraryStore(application: Application, database: LibraryDatabase): LibraryStore =
        LibraryStore(application, database)
}
