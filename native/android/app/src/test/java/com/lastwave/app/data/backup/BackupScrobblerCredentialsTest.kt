package com.lastwave.app.data.backup

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.google.common.truth.Truth.assertThat
import com.lastwave.app.data.generate.GeneratedTrack
import com.lastwave.app.data.generate.toStored
import com.lastwave.app.data.local.db.RecommendationExclusionDao
import com.lastwave.app.data.local.db.SavedPlaylistDao
import com.lastwave.app.data.local.db.SavedPlaylistEntity
import com.lastwave.app.data.localmusic.LocalCategoryEdit
import com.lastwave.app.data.localmusic.LocalCategoryKind
import com.lastwave.app.data.localmusic.LocalOfflineRepository
import com.lastwave.app.data.music.InnerTubeMusicApi
import com.lastwave.app.data.playlist.LOCAL_SONGS_MODE
import com.lastwave.app.data.playlist.PlaylistExportEvents
import com.lastwave.app.data.playlist.PlaylistPublicMirror
import com.lastwave.app.data.playlist.PlaylistRepository
import com.lastwave.app.data.scrobbler.ExtraScrobblerPreferences
import com.lastwave.app.data.scrobbler.ExtraService
import com.lastwave.app.data.scrobbler.ScrobblerAccount
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.net.URI
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE, application = Application::class)
class BackupScrobblerCredentialsTest {
    private val accounts = mapOf(
        ExtraService.LISTENBRAINZ to ScrobblerAccount("listenbrainz-token", "lb-user", "https://brainz.example/api"),
        ExtraService.LIBREFM to ScrobblerAccount("librefm-session", "libre-user", "https://libre.example"),
    )

    @Test
    fun convertedAudioCleanupSeesReferencesOnlyAfterBackupRestoreCommits() = runBlocking {
        val context: Context = RuntimeEnvironment.getApplication()
        val dataStore = MemoryPreferences()
        val track = GeneratedTrack(
            name = "Converted audio",
            artist = "Artist",
            url = "/local/video-audio/converted.mp3",
        )
        val tracks = Json.encodeToString(listOf(track.toStored()))
        val backup = Json.encodeToString(BackupFile(
            createdAt = 0L,
            appVersion = "test",
            prefs = BackupPrefsSnapshot(),
            playlists = listOf(BackupPlaylistSnapshot(2L, "Restored", "", "custom", tracks, 0L)),
        ))
        val restoring = CompletableDeferred<Unit>()
        val allowRestore = CompletableDeferred<Unit>()
        var storedPlaylists = emptyList<SavedPlaylistEntity>()
        val dao = mockk<SavedPlaylistDao>()
        coEvery { dao.getAll() } answers { storedPlaylists }
        coEvery { dao.replaceAll(any()) } coAnswers {
            restoring.complete(Unit)
            allowRestore.await()
            storedPlaylists = firstArg()
        }
        val publicMirror = mockk<PlaylistPublicMirror>(relaxed = true) {
            coEvery { restoreIfDatabaseEmpty() } returns 0
            coEvery { writeFromDatabase() } returns Result.success(Unit)
        }
        val playlistRepository = PlaylistRepository(
            dao,
            mockk(relaxed = true),
            PlaylistExportEvents(),
            publicMirror,
            mockk<InnerTubeMusicApi>(relaxed = true),
            context,
        )
        val destination = BackupRepository(
            context,
            dataStore,
            dao,
            playlistRepository,
            mockk<RecommendationExclusionDao>(relaxUnitFun = true) {
                coEvery { getAll() } returns emptyList()
            },
            publicMirror,
            LocalOfflineRepository(context),
        )
        val restore = async { destination.restore(backup) }
        val observed = CompletableDeferred<Collection<String>>()
        try {
            withTimeout(10_000) { restoring.await() }
            val cleanup = async(start = CoroutineStart.UNDISPATCHED) {
                playlistRepository.withTrackUrls { observed.complete(it) }
            }
            assertThat(observed.isCompleted).isFalse()
            allowRestore.complete(Unit)
            withTimeout(10_000) {
                assertThat(restore.await()).isEqualTo(RestoreResult.Success(1, 0))
                cleanup.await()
                assertThat(observed.await()).containsExactly(track.url)
            }
        } finally {
            allowRestore.complete(Unit)
        }
        coVerify(exactly = 1) { dao.replaceAll(any()) }
    }

    @Test
    fun backupExportsAndRestoresEveryScrobblerCredential() = runBlocking {
        val source = MemoryPreferences()
        val sourceAccounts = ExtraScrobblerPreferences(source)
        accounts.forEach { (service, account) -> sourceAccounts.save(service, account) }
        val lastFm = mapOf(
            "lw_apikey" to "lastfm-api-key",
            "lw_apisecret" to "lastfm-api-secret",
            "lw_sessionkey" to "lastfm-session",
            "lw_username" to "lastfm-user",
        )
        source.edit { prefs -> lastFm.forEach { (name, value) -> prefs[stringPreferencesKey(name)] = value } }

        val content = repository(source).buildBackup("test")
        val backup = Json.decodeFromString<BackupFile>(content)
        val expectedProviderStrings = mapOf(
            "lw_lb_token" to accounts.getValue(ExtraService.LISTENBRAINZ).credential,
            "lw_lb_user" to accounts.getValue(ExtraService.LISTENBRAINZ).user,
            "lw_lb_server" to accounts.getValue(ExtraService.LISTENBRAINZ).server,
            "lw_librefm_session" to accounts.getValue(ExtraService.LIBREFM).credential,
            "lw_librefm_user" to accounts.getValue(ExtraService.LIBREFM).user,
            "lw_librefm_server" to accounts.getValue(ExtraService.LIBREFM).server,
        )
        assertThat(backup.prefs.strings).containsExactlyEntriesIn(expectedProviderStrings + lastFm)

        for (preserveSignedInSession in listOf(false, true)) {
            val destination = MemoryPreferences()
            destination.edit { it[stringPreferencesKey("lw_sessionkey")] = "current-lastfm-session" }
            assertThat(repository(destination).restore(content, preserveSignedInSession))
                .isEqualTo(RestoreResult.Success(0, 0))
            val restoredAccounts = ExtraScrobblerPreferences(destination)
            accounts.forEach { (service, account) -> assertThat(restoredAccounts.current(service)).isEqualTo(account) }
            assertThat(destination.data.first()[stringPreferencesKey("lw_sessionkey")])
                .isEqualTo(if (preserveSignedInSession) "current-lastfm-session" else "lastfm-session")
        }
    }

    @Test
    fun backupLeavesCopiesWithAmbiguousSourceMetadataUnlinked() = runBlocking<Unit> {
        val source = offlineRepository("duplicate-source")
        val first = GeneratedTrack("Shared title", "Shared artist", url = "content://media/external/audio/media/1", durationMs = 80_000L)
        val second = first.copy(url = "content://media/external/audio/media/2")
        source.createPlaylist("Both copies", listOf(second.url, first.url))
        source.setLiked(first.url, true)
        source.relinkTracks(emptyMap(), listOf(first))
        val index = listOf(second)
        val backup = repository(MemoryPreferences(), source, index).buildBackup("test")
        assertThat(backup).doesNotContain(first.url)
        assertThat(backup).doesNotContain(second.url)

        val target = offlineRepository("duplicate-target")
        val targetTrack = first.copy(url = "content://media/external/audio/media/3")
        val destination = repository(MemoryPreferences(), target, listOf(targetTrack))
        assertThat(destination.restore(backup)).isEqualTo(RestoreResult.Success(1, 0))
        val order = target.playlists.value.single().trackUrls
        assertThat(order).hasSize(2)
        assertThat(order).doesNotContain(targetTrack.url)
        assertThat(target.likedUrls.value).containsExactly(order[1])
    }

    @Test
    fun backupLeavesTwoMatchingTargetCopiesUnlinked() = runBlocking<Unit> {
        val source = offlineRepository("unique-source")
        val track = GeneratedTrack("Shared title", "Shared artist", url = "content://media/external/audio/media/1", durationMs = 80_000L)
        source.createPlaylist("One copy", listOf(track.url))
        val backup = source.backupSnapshot(listOf(track))

        val target = offlineRepository("ambiguous-target")
        val candidates = listOf(track, track.copy(url = "content://media/external/audio/media/2"))
        target.restoreBackup(backup, candidates)

        assertThat(target.playlists.value.single().trackUrls.single()).startsWith("pending-local:")
    }

    @get:Rule val temp = TemporaryFolder()

    @Test
    fun backupRestoresLocalPlaylistsLikesAndCreatorCoverToAnotherInstall() = runBlocking<Unit> {
        val source = offlineRepository("source")
        val first = "content://media/external/audio/media/1"
        val second = "content://com.android.externalstorage.documents/tree/primary%3AMusic/document/primary%3AMusic%2Fsecond.wav"
        val firstTrack = GeneratedTrack("First fixture", "Fixture Artist", url = first, durationMs = 80_000L)
        val secondTrack = GeneratedTrack("Second fixture", "Fixture Artist", url = second, durationMs = 90_000L)
        val targetFirst = "content://media/external/audio/media/4"
        val targetSecond = "content://media/external/audio/media/5"
        val wrongTrack = GeneratedTrack("Different track at same row ID", "Different Artist", url = first, durationMs = 60_000L)
        val wrongDocument = wrongTrack.copy(name = "Different track at the same SAF path", url = second)
        val creator = source.createCategory(LocalCategoryKind.CREATOR, "Fixture Creator")
        val tag = source.createCategory(LocalCategoryKind.TAG, "Fixture Tag")
        source.createPlaylist("Fixture Playlist", listOf(second, first))
        source.setLiked(first, true)
        source.editTrackCategories(listOf(first), LocalCategoryEdit(true, creator, mapOf(tag to true)))
        val imageBytes = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGNQaDgAAAIkAWHdFJqQAAAAAElFTkSuQmCC")
        val image = temp.newFile("fixture.png").apply { writeBytes(imageBytes) }
        source.setCreatorCover(creator, Uri.fromFile(image))
        val originalCover = requireNotNull(source.categories.value.groups.first { it.id == creator }.coverUri)
        val installed = File(URI(originalCover))
        assertThat(installed.parentFile?.canonicalFile).isEqualTo(File(image.parentFile, "source/local_music/creator_covers").canonicalFile)
        assertThat(installed.isFile).isTrue()
        val sourceIndex = listOf(firstTrack, secondTrack)
        assertThat(source.backupSnapshot(sourceIndex).creatorCovers.keys).containsExactly(creator)

        val backup = repository(MemoryPreferences(), source, sourceIndex).buildBackup("test")
        assertThat(backup).doesNotContain(originalCover)
        val target = offlineRepository("target")
        val destination = repository(MemoryPreferences(), target, listOf(wrongTrack, wrongDocument))
        assertThat(destination.checkBackup(backup)).isEqualTo(BackupCheck.Valid(1))
        assertThat(destination.restore(backup)).isEqualTo(RestoreResult.Success(1, 0))
        assertThat(target.likedUrls.value).doesNotContain(first)
        assertThat(target.categories.value.categoriesFor(first)).isNull()
        assertThat(target.playlists.value.single().trackUrls).containsNoneOf(first, second)

        target.setLiked(first, true)
        val repeated = target.backupSnapshot(listOf(wrongTrack, wrongDocument))
        assertThat(repeated.library.likedUrls).hasSize(2)
        assertThat(repeated.library.pendingMedia).hasSize(3)
        target.setLiked(first, false)
        target.resolveRestoredTracks(listOf(wrongTrack, wrongDocument, secondTrack.copy(url = targetSecond), firstTrack.copy(url = targetFirst)))
        assertThat(target.playlists.value.single().trackUrls).containsExactly(targetSecond, targetFirst).inOrder()
        assertThat(target.likedUrls.value).containsExactly(targetFirst)
        assertThat(target.categories.value.categoriesFor(targetFirst)?.creatorId).isEqualTo(creator)
        assertThat(target.categories.value.categoriesFor(targetFirst)?.tagIds).containsExactly(tag)
        val restoredCover = requireNotNull(target.categories.value.groups.first { it.id == creator }.coverUri)
        assertThat(restoredCover).isNotEqualTo(originalCover)
        assertThat(File(URI(restoredCover)).readBytes().contentEquals(image.readBytes())).isTrue()

        val brokenCover = Json.decodeFromString<BackupFile>(backup).let { decoded ->
            decoded.copy(localOffline = requireNotNull(decoded.localOffline).copy(creatorCovers = mapOf(creator to "invalid base64!")))
        }
        assertThat(destination.restore(Json.encodeToString(BackupFile.serializer(), brokenCover))).isInstanceOf(RestoreResult.Failed::class.java)
        assertThat(target.categories.value.groups.first { it.id == creator }.coverUri).isEqualTo(restoredCover)

        val legacy = Json.encodeToString(BackupFile.serializer(), BackupFile(
            schemaVersion = 9, createdAt = 0, appVersion = "test", prefs = BackupPrefsSnapshot(), playlists = emptyList(),
        ))
        assertThat(destination.restore(legacy)).isEqualTo(RestoreResult.Success(0, 0))
        assertThat(target.playlists.value.single().trackUrls).containsExactly(targetSecond, targetFirst).inOrder()
        assertThat(target.categories.value.groups.first { it.id == creator }.coverUri).isEqualTo(restoredCover)

        target.clearSavedData()
        assertThat(target.likedUrls.value).isEmpty()
        assertThat(target.playlists.value).isEmpty()
        assertThat(target.categories.value.categoriesFor(targetFirst)).isNull()
        assertThat(File(URI(restoredCover)).exists()).isFalse()
    }

    private fun offlineRepository(directory: String): LocalOfflineRepository {
        val dataDir = temp.newFolder(directory)
        val application = RuntimeEnvironment.getApplication()
        return LocalOfflineRepository(mockk<Context> {
            every { filesDir } returns dataDir
            every { cacheDir } returns application.cacheDir
            every { contentResolver } returns application.contentResolver
        })
    }

    private fun repository(
        store: DataStore<Preferences>,
        localOffline: LocalOfflineRepository = LocalOfflineRepository(RuntimeEnvironment.getApplication()),
        index: List<GeneratedTrack> = emptyList(),
    ): BackupRepository {
        val playlistDao = mockk<SavedPlaylistDao>(relaxUnitFun = true) {
            coEvery { getAll() } returns if (index.isEmpty()) emptyList() else listOf(SavedPlaylistEntity(
                id = 1L, title = "Local songs", subtitle = "", mode = LOCAL_SONGS_MODE,
                tracksJson = Json.encodeToString(index.map(GeneratedTrack::toStored)), createdAtMillis = 0L,
            ))
        }
        val publicMirror = mockk<PlaylistPublicMirror>(relaxUnitFun = true) {
            coEvery { restoreIfDatabaseEmpty() } returns 0
            coEvery { writeFromDatabase() } returns Result.success(Unit)
        }
        val playlistRepository = PlaylistRepository(
            dao = playlistDao,
            fileExportHelper = mockk(relaxed = true),
            exportEvents = PlaylistExportEvents(),
            publicMirror = publicMirror,
            innerTube = mockk<InnerTubeMusicApi>(relaxed = true),
            context = RuntimeEnvironment.getApplication(),
        )
        return BackupRepository(
            context = RuntimeEnvironment.getApplication(),
            dataStore = store,
            playlistDao = playlistDao,
            playlistRepository = playlistRepository,
            recommendationExclusionDao = mockk<RecommendationExclusionDao>(relaxUnitFun = true) {
                coEvery { getAll() } returns emptyList()
            },
            playlistPublicMirror = publicMirror,
            localOfflineRepository = localOffline,
        )
    }

    private class MemoryPreferences : DataStore<Preferences> {
        private val state = MutableStateFlow<Preferences>(emptyPreferences())
        override val data: Flow<Preferences> = state

        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
            transform(state.value).also { state.value = it }
    }
}
