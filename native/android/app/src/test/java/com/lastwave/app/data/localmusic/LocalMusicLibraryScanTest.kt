package com.lastwave.app.data.localmusic

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.UriPermission
import android.content.pm.PackageManager
import android.content.res.AssetFileDescriptor
import android.database.MatrixCursor
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.google.common.truth.Truth.assertThat
import com.lastwave.app.data.generate.GeneratedTrack
import com.lastwave.app.data.playlist.PlaylistRepository
import com.lastwave.app.data.playlist.SavedPlaylist
import com.lastwave.app.data.repository.SongPlayStatsRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.Runs
import io.mockk.verify
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaMetadataRetriever
import org.robolectric.shadows.util.DataSource

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE, application = android.app.Application::class)
class LocalMusicLibraryScanTest {
    private val music = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3AMusic")
    private val other = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3AAlbums")
    private val resolver = mockk<ContentResolver>()
    private val context = mockk<Context>()
    private val repository = mockk<PlaylistRepository>()
    private val offline = mockk<LocalOfflineRepository>(relaxed = true)
    private var playlist = SavedPlaylist(1L, "Local songs", "", "local", emptyList(), 0L)
    private val files = mutableMapOf<String, List<Pair<String, String>>>()
    private val sizes = mutableMapOf<String, Long?>()

    @Before
    fun setUp() {
        val application = RuntimeEnvironment.getApplication()
        application.getSharedPreferences("local_music", Context.MODE_PRIVATE).edit()
            .clear().putBoolean("auto_scan_enabled", false).commit()
        every { context.filesDir } returns application.filesDir
        every { offline.pendingTrackCount } returns MutableStateFlow(0)
        every { context.contentResolver } returns resolver
        every { context.getSharedPreferences(any(), any()) } answers {
            application.getSharedPreferences(firstArg(), secondArg())
        }
        every { context.checkPermission(any(), any(), any()) } returns PackageManager.PERMISSION_DENIED
        every { resolver.takePersistableUriPermission(any(), any()) } just Runs
        every { resolver.releasePersistableUriPermission(any(), any()) } just Runs
        every { resolver.query(any(), any(), any(), any(), any()) } answers {
            val uri = firstArg<Uri>()
            val children = files[DocumentsContract.getDocumentId(uri)] ?: throw SecurityException("Unavailable folder")
            MatrixCursor(arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
            )).apply {
                children.forEach { (id, name) ->
                    addRow(arrayOf<Any?>(id, name, "audio/mpeg", sizes.getOrDefault(id, 1234L)))
                }
            }
        }
        coEvery { repository.ensureLocalSongs() } answers { playlist }
        coEvery { repository.mergeLocalSongs(any(), any(), any()) } answers {
            val updates = firstArg<Map<String, GeneratedTrack>>()
            val additions = secondArg<List<GeneratedTrack>>()
            val removals = thirdArg<Set<String>>()
            playlist = playlist.copy(tracks = playlist.tracks.filterNot { it.url in removals }
                .map { updates[it.url] ?: it } + additions)
            playlist
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun clearSavedDataWaitsForScanCommitAndReleasesSelectedSourceGrants() = runBlocking<Unit> {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val committedScan = CompletableDeferred<Unit>()
        val allowCommit = CompletableDeferred<Unit>()
        try {
            val prefs = context.getSharedPreferences("local_music", Context.MODE_PRIVATE)
            prefs.edit().putString("folders", "$music\n$other").putBoolean("auto_scan_enabled", true).commit()
            val musicGrant = mockk<UriPermission> {
                every { uri } returns music
                every { isReadPermission } returns true
                every { isWritePermission } returns false
            }
            val downloadGrant = mockk<UriPermission> {
                every { uri } returns other
                every { isReadPermission } returns true
                every { isWritePermission } returns true
            }
            val unrelated = Uri.parse("content://example.test/tree/unrelated")
            val unrelatedGrant = mockk<UriPermission> {
                every { uri } returns unrelated
                every { isReadPermission } returns true
                every { isWritePermission } returns true
            }
            every { resolver.persistedUriPermissions } returns listOf(musicGrant, downloadGrant, unrelatedGrant)
            files["primary:Music"] = emptyList()
            files["primary:Albums"] = emptyList()
            playlist = playlist.copy(tracks = listOf(track(music, "primary:Music/Old.mp3")))
            coEvery { repository.mergeLocalSongs(any(), any(), any()) } coAnswers {
                withContext(NonCancellable) {
                    committedScan.complete(Unit)
                    allowCommit.await()
                    playlist
                }
            }
            coEvery { repository.clearAll() } coAnswers { playlist = playlist.copy(tracks = emptyList()) }
            val statsRepository = mockk<SongPlayStatsRepository>(relaxed = true)
            val library = LocalMusicLibrary(context, repository, offline, statsRepository)
            withTimeout(5_000L) { committedScan.await() }

            val clearing = async(UnconfinedTestDispatcher()) { library.clearSavedData(other) }
            coVerify(exactly = 0) { repository.clearAll() }
            allowCommit.complete(Unit)
            withTimeout(5_000L) { clearing.await() }

            assertThat(library.folders.value).isEmpty()
            assertThat(library.trackFolders.value).isEmpty()
            assertThat(library.trackLrcUris.value).isEmpty()
            assertThat(library.state.value).isEqualTo(LocalMusicLibrary.ImportState.Idle)
            assertThat(playlist.tracks).isEmpty()
            assertThat(prefs.getBoolean("auto_scan_enabled", true)).isFalse()
            assertThat(LocalMusicLibrary(context, repository, offline).folders.value).isEmpty()
            verify(exactly = 1) { resolver.releasePersistableUriPermission(music, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            verify(exactly = 1) {
                resolver.releasePersistableUriPermission(other, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
            verify(exactly = 0) { resolver.releasePersistableUriPermission(unrelated, any()) }
            coVerify(exactly = 1) { offline.clearSavedData() }
            coVerify(exactly = 1) { statsRepository.clearAll() }
        } finally {
            allowCommit.complete(Unit)
            Dispatchers.resetMain()
        }
    }

    @Test
    fun rescanKeepsConvertedAudioOutsideSelectedFoldersAndPrunesMissingOutputs() = runBlocking<Unit> {
        val outputDir = File(context.filesDir, "${LocalMusicLibrary.DIR}/video-audio").apply { mkdirs() }
        val current = File(outputDir, "converted.mp3").apply { writeBytes(byteArrayOf(1)) }
        val missing = File(outputDir, "missing.mp3")
        val imported = GeneratedTrack(name = "Converted", artist = "Artist", url = current.absolutePath)
        val removed = GeneratedTrack(name = "Missing", artist = "Artist", url = missing.absolutePath)
        playlist = playlist.copy(tracks = listOf(imported, removed))
        files["primary:Music"] = emptyList()
        val library = LocalMusicLibrary(context, repository, offline)

        library.addFolderAndImport(music)
        awaitScan(library)

        assertThat(playlist.tracks).containsExactly(imported)
        assertThat(current.isFile).isTrue()
    }

    @Test
    fun rescanKeepsReferencedLegacyCopyAndIndexesBothSameNameRecordings() = runBlocking<Unit> {
        val root = File(context.filesDir, LocalMusicLibrary.DIR).apply { mkdirs() }
        val copy = File(root, "old-copy.mp3").apply { writeBytes(byteArrayOf(1)) }
        val playlistCopy = File(root, "playlist-only.mp3").apply { writeBytes(byteArrayOf(2)) }
        val offlineCopy = File(root, "offline-only.mp3").apply { writeBytes(byteArrayOf(3)) }
        val orphan = File(root, "unreferenced.mp3").apply { writeBytes(byteArrayOf(4)) }
        val legacy = GeneratedTrack(name = "Song", artist = "Artist", url = copy.invariantSeparatorsPath)
        val firstId = "primary:Music/Artist - Song.mp3"
        val secondId = "primary:Albums/Artist - Song.mp3"
        files["primary:Music"] = listOf(firstId to "Artist - Song.mp3")
        files["primary:Albums"] = listOf(secondId to "Artist - Song.mp3")
        playlist = playlist.copy(tracks = listOf(legacy))
        context.getSharedPreferences("local_music", Context.MODE_PRIVATE).edit()
            .putString("folders", "$music\n$other").commit()
        coEvery { repository.withTrackUrls(any()) } coAnswers {
            firstArg<suspend (Collection<String>) -> Unit>()(
                playlist.tracks.map(GeneratedTrack::url) + playlistCopy.invariantSeparatorsPath,
            )
        }
        val offlineLibrary = LocalOfflineRepository(context)
        offlineLibrary.setLiked(legacy.url, true)
        offlineLibrary.createPlaylist("Offline", listOf(legacy.url, offlineCopy.invariantSeparatorsPath))
        val library = LocalMusicLibrary(context, repository, offlineLibrary)

        val report = awaitScan(library)

        assertThat(report.added).isEqualTo(2)
        assertThat(playlist.tracks.map(GeneratedTrack::url))
            .containsExactly(legacy.url, track(music, firstId).url, track(other, secondId).url)
        assertThat(copy.readBytes()).isEqualTo(byteArrayOf(1))
        assertThat(playlistCopy.readBytes()).isEqualTo(byteArrayOf(2))
        assertThat(offlineCopy.readBytes()).isEqualTo(byteArrayOf(3))
        assertThat(orphan.exists()).isFalse()
        assertThat(offlineLibrary.likedUrls.value).containsExactly(legacy.url)
        assertThat(offlineLibrary.playlists.value.single().trackUrls)
            .containsExactly(legacy.url, offlineCopy.invariantSeparatorsPath).inOrder()
    }

    @Test
    fun rescanRepairsMissingLegacyCopyWhenOriginalDocumentIsFound() = runBlocking<Unit> {
        val id = "primary:Music/Song.mp3"
        val legacyId = LocalMusicNaming.stableId("$music|$id")
        val missingCopy = File(context.filesDir, "${LocalMusicLibrary.DIR}/$legacyId.mp3")
        assertThat(missingCopy.exists()).isFalse()
        val legacy = GeneratedTrack(name = "Saved title", artist = "Artist", url = missingCopy.invariantSeparatorsPath)
        playlist = playlist.copy(tracks = listOf(legacy))
        val offlineLibrary = LocalOfflineRepository(context)
        offlineLibrary.setLiked(legacy.url, true)
        offlineLibrary.createPlaylist("Offline", listOf(legacy.url))
        val library = LocalMusicLibrary(context, repository, offlineLibrary)

        library.addFolderAndImport(music)
        assertThat(awaitScan(library).unreachableFolders).isEqualTo(1)
        assertThat(playlist.tracks).containsExactly(legacy)
        assertThat(offlineLibrary.likedUrls.value).containsExactly(legacy.url)
        library.acknowledgeReport()

        files["primary:Music"] = listOf(id to "Song.mp3")
        library.rescanAll()
        val report = awaitScan(library)

        val uri = track(music, id).url
        assertThat(report.updated).isEqualTo(1)
        assertThat(report.removed).isEqualTo(0)
        assertThat(playlist.tracks).containsExactly(legacy.copy(url = uri))
        assertThat(offlineLibrary.likedUrls.value).containsExactly(uri)
        assertThat(offlineLibrary.playlists.value.single().trackUrls).containsExactly(uri)
    }

    @Test
    fun safScanSkipsImportedVideoDocumentButAcceptsAudioInTheSameContainer() = runBlocking<Unit> {
        val videoId = "primary:Music/Clip.mp4"
        val audioId = "primary:Music/Audio.mp4"
        val originalUri = DocumentsContract.buildDocumentUri(checkNotNull(music.authority), videoId)
        val videoTreeUri = DocumentsContract.buildDocumentUriUsingTree(music, videoId)
        files["primary:Music"] = listOf(videoId to "Clip.mp4", audioId to "Audio.mp4")
        coEvery { repository.getLocalSongs() } answers { playlist }
        val source = DataSource.toDataSource(context, videoTreeUri)
        ShadowMediaMetadataRetriever.addMetadata(source, MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO, "yes")
        val library = LocalMusicLibrary(context, repository, offline)
        val payload = byteArrayOf(1, 2, 3)
        val digest = MessageDigest.getInstance("SHA-256").digest(payload)
        val preview = File.createTempFile("preview-", ".part", context.filesDir).apply { writeBytes(payload) }
        val saved = library.storeImportedVideo(originalUri, digest, preview, "Clip.mp4", "Clip", 30_000L, null)
        assertThat(library.findSavedVideoRevision(videoTreeUri, digest)).isEqualTo(saved)

        library.addFolderAndImport(music)
        awaitScan(library)

        val audioUri = DocumentsContract.buildDocumentUriUsingTree(music, audioId)
        assertThat(playlist.tracks.map(GeneratedTrack::url)).containsExactly(saved.url, audioUri.toString())
        assertThat(library.trackFolders.value).doesNotContainKey(videoTreeUri.toString())

        // A provider can replace the contents while retaining the document ID.
        ShadowMediaMetadataRetriever.addMetadata(source, MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO, "no")
        library.acknowledgeReport()
        library.rescanAll()
        awaitScan(library)
        assertThat(playlist.tracks.map(GeneratedTrack::url))
            .containsExactly(saved.url, audioUri.toString(), videoTreeUri.toString())
    }

    @Test
    fun removingSongsDeletesOnlyUnreferencedConvertedAudio() = runBlocking<Unit> {
        val outputDir = File(context.filesDir, "${LocalMusicLibrary.DIR}/video-audio").apply { mkdirs() }
        val unusedCopy = File(outputDir, "unused.mp3").apply { writeText("unused conversion") }
        val sharedCopy = File(outputDir, "shared.mp3").apply { writeText("retained conversion") }
        val likedCopy = File(outputDir, "liked.mp3").apply { writeText("offline liked conversion") }
        val offlinePlaylistCopy = File(outputDir, "offline-playlist.mp3").apply { writeText("offline playlist conversion") }
        val source = File(context.filesDir, "original.mp3").apply { writeText("source audio") }
        val unused = GeneratedTrack(name = "Unused", artist = "Artist", url = unusedCopy.absolutePath)
        val shared = GeneratedTrack(name = "Shared", artist = "Artist", url = sharedCopy.absolutePath)
        val liked = GeneratedTrack(name = "Liked", artist = "Artist", url = likedCopy.absolutePath)
        val offlinePlaylist = GeneratedTrack(name = "Offline playlist", artist = "Artist", url = offlinePlaylistCopy.absolutePath)
        val original = GeneratedTrack(name = "Original", artist = "Artist", url = source.absolutePath)
        playlist = playlist.copy(tracks = listOf(unused, shared, liked, offlinePlaylist, original))
        coEvery { repository.withTrackReferenceLease<Int>(any()) } coAnswers {
            firstArg<suspend () -> Int>()()
        }
        coEvery { repository.trackUrlsWhileTrackReferenceLeaseHeld() } coAnswers {
            playlist.tracks.map(GeneratedTrack::url) + "file://${shared.url}"
        }
        coEvery { repository.removeLocalSongsWhileTrackReferenceLeaseHeld(any()) } coAnswers {
            val removals = firstArg<Set<String>>()
            playlist = playlist.copy(tracks = playlist.tracks.filterNot { it.url in removals })
            playlist.tracks
        }
        val offlineLibrary = LocalOfflineRepository(context)
        offlineLibrary.setLiked(liked.url, true)
        offlineLibrary.setLiked(original.url, true)
        offlineLibrary.createPlaylist("Offline", listOf("file://${offlinePlaylist.url}", original.url))
        val library = LocalMusicLibrary(context, repository, offlineLibrary)

        val kept = library.removeTracks(listOf(unused, shared, liked, offlinePlaylist, original).map(GeneratedTrack::url))

        assertThat(kept).isEqualTo(2)
        assertThat(playlist.tracks).containsExactly(liked, offlinePlaylist).inOrder()
        val savedOfflineLibrary = LocalOfflineRepository(context)
        assertThat(savedOfflineLibrary.likedUrls.value).containsExactly(liked.url)
        assertThat(savedOfflineLibrary.playlists.value.single().trackUrls).containsExactly(offlinePlaylist.url)
        assertThat(unusedCopy.exists()).isFalse()
        assertThat(sharedCopy.readText()).isEqualTo("retained conversion")
        assertThat(likedCopy.readText()).isEqualTo("offline liked conversion")
        assertThat(offlinePlaylistCopy.readText()).isEqualTo("offline playlist conversion")
        assertThat(source.readText()).isEqualTo("source audio")
        coVerify(exactly = 1) {
            repository.removeLocalSongsWhileTrackReferenceLeaseHeld(
                setOf(unusedCopy.absolutePath, sharedCopy.absolutePath, source.absolutePath),
            )
        }
    }

    @Test
    fun selectedFolderReplacesDeviceIndexAndNeverQueriesMediaStore() = runBlocking<Unit> {
        val selectedSong = track(music, "primary:Music/Song.mp3")
        val outsideSong = track(other, "primary:Albums/Other.mp3")
        playlist = playlist.copy(tracks = listOf(selectedSong, outsideSong))
        files["primary:Music"] = listOf("primary:Music/Song.mp3" to "Song.mp3")
        val library = LocalMusicLibrary(context, repository, offline)
        library.setAutoScanEnabled(true)
        awaitScan(library)
        library.acknowledgeReport()

        library.addFolderAndImport(music)
        awaitScan(library)

        assertThat(playlist.tracks).containsExactly(selectedSong)
        verify(exactly = 0) { resolver.query(match { it.authority == "media" }, any(), any(), any(), any()) }
        coVerify(exactly = 0) { offline.removeTracks(any()) }
    }

    @Test
    fun multipleSelectedFoldersStayIndexedAndForgettingOneRemovesOnlyItsSongs() = runBlocking<Unit> {
        val song = track(music, "primary:Music/Song.mp3")
        val second = track(other, "primary:Albums/Other.mp3")
        playlist = playlist.copy(tracks = listOf(song, second))
        files["primary:Music"] = listOf("primary:Music/Song.mp3" to "Song.mp3")
        files["primary:Albums"] = listOf("primary:Albums/Other.mp3" to "Other.mp3")
        val prefs = context.getSharedPreferences("local_music", Context.MODE_PRIVATE)
        prefs.edit().putString("folders", "$music\n$other").commit()
        val library = LocalMusicLibrary(context, repository, offline)
        awaitScan(library)
        assertThat(playlist.tracks).containsExactly(song, second)
        library.acknowledgeReport()

        library.forgetFolder(music)
        awaitScan(library)

        assertThat(playlist.tracks).containsExactly(second)
        coVerify(exactly = 0) { offline.removeTracks(any()) }
    }

    @Test
    fun reauthorizingFolderRestoresTheOriginalCopyOfAnIdenticalSong() = runBlocking<Unit> {
        val first = track(music, "primary:Music/Song.mp3")
        val second = track(other, "primary:Albums/Song.mp3")
        playlist = playlist.copy(tracks = listOf(first, second))
        files["primary:Music"] = listOf("primary:Music/Song.mp3" to "Song.mp3")
        files["primary:Albums"] = listOf("primary:Albums/Song.mp3" to "Song.mp3")
        context.getSharedPreferences("local_music", Context.MODE_PRIVATE).edit().putString("folders", "$music\n$other").commit()
        val saved = LocalOfflineRepository(context)
        val firstCreator = saved.createCategory(LocalCategoryKind.CREATOR, "First creator")
        val secondCreator = saved.createCategory(LocalCategoryKind.CREATOR, "Second creator")
        val tag = saved.createCategory(LocalCategoryKind.TAG, "First tag")
        saved.createPlaylist("Both copies", listOf(second.url, first.url))
        saved.setLiked(first.url, true)
        saved.editTrackCategories(listOf(first.url), LocalCategoryEdit(true, firstCreator, mapOf(tag to true)))
        saved.editTrackCategories(listOf(second.url), LocalCategoryEdit(true, secondCreator, emptyMap()))
        val library = LocalMusicLibrary(context, repository, saved)
        awaitScan(library)
        library.acknowledgeReport()

        library.forgetFolder(music)
        awaitScan(library)

        assertThat(playlist.tracks).containsExactly(second)
        val savedOrder = saved.playlists.value.single().trackUrls
        assertThat(savedOrder).hasSize(2)
        assertThat(savedOrder[0]).isEqualTo(second.url)
        assertThat(savedOrder[1]).startsWith("pending-local:")
        assertThat(saved.likedUrls.value).containsExactly(savedOrder[1])
        assertThat(saved.categories.value.categoriesFor(second.url)).isEqualTo(LocalTrackCategories(secondCreator))
        assertThat(saved.categories.value.categoriesFor(savedOrder[1])).isEqualTo(LocalTrackCategories(firstCreator, setOf(tag)))
        library.acknowledgeReport()

        library.addFolderAndImport(music)
        awaitScan(library)

        assertThat(playlist.tracks.map { it.url }).containsExactly(first.url, second.url)
        assertThat(saved.playlists.value.single().trackUrls).containsExactly(second.url, first.url).inOrder()
        assertThat(saved.likedUrls.value).containsExactly(first.url)
        assertThat(saved.categories.value.categoriesFor(first.url)).isEqualTo(LocalTrackCategories(firstCreator, setOf(tag)))
        assertThat(saved.categories.value.categoriesFor(second.url)).isEqualTo(LocalTrackCategories(secondCreator))
    }

    @Test
    fun unavailableSelectedSourceKeepsItsPriorSongsButRemovesUnselectedSources() = runBlocking<Unit> {
        val selectedSong = track(music, "primary:Music/Song.mp3")
        val outsideSong = track(other, "primary:Albums/Other.mp3")
        playlist = playlist.copy(tracks = listOf(selectedSong, outsideSong))
        val library = LocalMusicLibrary(context, repository, offline)

        library.addFolderAndImport(music)
        val report = awaitScan(library)

        assertThat(report.unreachableFolders).isEqualTo(1)
        assertThat(playlist.tracks).containsExactly(selectedSong)
    }

    @Test
    fun safRescanRemovesExistingVoiceNotesAndShortClips() = runBlocking<Unit> {
        val song = track(music, "primary:Music/Song.mp3")
        val voice = track(music, "primary:Music/PTT-20261112-WA0001.opus")
        val short = track(music, "primary:Music/clip.mp3").copy(durationMs = 5_000L)
        playlist = playlist.copy(tracks = listOf(song, voice, short))
        files["primary:Music"] = listOf(
            "primary:Music/Song.mp3" to "Song.mp3",
            "primary:Music/PTT-20261112-WA0001.opus" to "PTT-20261112-WA0001.opus",
            "primary:Music/clip.mp3" to "clip.mp3",
        )
        every { resolver.openAssetFileDescriptor(any(), any()) } throws SecurityException("No direct file access")
        val library = LocalMusicLibrary(context, repository, offline)

        library.addFolderAndImport(music)
        awaitScan(library)

        assertThat(playlist.tracks).containsExactly(song)
    }

    @Test
    fun safScanSkipsNewAndPreviouslyIndexedEmptyFilesButKeepsUnknownSize() = runBlocking<Unit> {
        val fresh = "primary:Music/New empty.mp3"
        val stale = "primary:Music/Previously indexed.mp3"
        val unknown = "primary:Music/Unknown duration.mp3"
        val staleTrack = track(music, stale)
        val unknownUri = DocumentsContract.buildDocumentUriUsingTree(music, unknown)
        files["primary:Music"] = listOf(fresh, stale, unknown).map { it to it.substringAfterLast('/') }
        sizes[fresh] = 0L
        sizes[stale] = null
        sizes[unknown] = null
        playlist = playlist.copy(tracks = listOf(staleTrack))

        val emptyDescriptor = mockk<AssetFileDescriptor> {
            every { length } returns 0L
            every { close() } just Runs
        }
        every { resolver.openAssetFileDescriptor(Uri.parse(staleTrack.url), "r") } returns emptyDescriptor
        every { resolver.openAssetFileDescriptor(unknownUri, "r") } throws SecurityException("No descriptor")
        val library = LocalMusicLibrary(context, repository, offline)

        library.addFolderAndImport(music)
        val report = awaitScan(library)

        assertThat(report.added).isEqualTo(1)
        assertThat(report.failed).isEqualTo(2)
        assertThat(report.removed).isEqualTo(1)
        assertThat(playlist.tracks.single().url).isEqualTo(unknownUri.toString())
        assertThat(playlist.tracks.single().durationMs).isNull()
    }

    @Test
    fun mediaStoreScanSkipsEmptyFilesWithoutRelyingOnDuration() = runBlocking<Unit> {
        every { context.checkPermission(any(), any(), any()) } returns PackageManager.PERMISSION_GRANTED
        every { resolver.query(match { it.authority == "media" }, any(), any(), any(), any()) } answers {
            MatrixCursor(secondArg<Array<String>>()).apply {
                newRow().add(MediaStore.Audio.Media._ID, 1L)
                    .add(MediaStore.Audio.Media.DISPLAY_NAME, "Empty.mp3")
                    .add(MediaStore.Audio.Media.IS_MUSIC, 1)
                    .add(MediaStore.Audio.Media.SIZE, 0L)
                newRow().add(MediaStore.Audio.Media._ID, 2L)
                    .add(MediaStore.Audio.Media.DISPLAY_NAME, "Unknown duration.mp3")
                    .add(MediaStore.Audio.Media.IS_MUSIC, 1)
                    .add(MediaStore.Audio.Media.SIZE, 420L)
            }
        }
        val library = LocalMusicLibrary(context, repository, offline)

        library.setAutoScanEnabled(true)
        val report = awaitScan(library)

        assertThat(report.added).isEqualTo(1)
        assertThat(report.failed).isEqualTo(1)
        assertThat(playlist.tracks.single().name).isEqualTo("Unknown duration")
        assertThat(playlist.tracks.single().durationMs).isNull()
    }

    @Test
    fun renamingAffectsOnlyTheSelectedUriAndSurvivesFolderRescan() = runBlocking<Unit> {
        val first = track(music, "primary:Music/Song.mp3")
        val otherRecording = first.copy(url = track(music, "primary:Music/Duplicate.mp3").url)
        playlist = playlist.copy(tracks = listOf(first, otherRecording))
        coEvery { repository.getLocalSongs() } answers { playlist }
        files["primary:Music"] = listOf(
            "primary:Music/Song.mp3" to "Song.mp3",
            "primary:Music/Duplicate.mp3" to "Duplicate.mp3",
        )
        val listeningStats = mockk<SongPlayStatsRepository>(relaxed = true)
        val library = LocalMusicLibrary(context, repository, offline, listeningStats)

        library.renameTrack(first.url, "  改名后的歌曲  ")
        library.addFolderAndImport(music)
        awaitScan(library)

        assertThat(playlist.tracks).containsExactly(first.copy(name = "改名后的歌曲"), otherRecording).inOrder()
        coVerify(exactly = 1) { listeningStats.renameTrack(first.name, "改名后的歌曲", first.artist) }
    }

    @Test
    fun renameRejectsBlankTitleAndMissingTrackWithoutWriting() = runBlocking<Unit> {
        val existing = track(music, "primary:Music/Song.mp3")
        playlist = playlist.copy(tracks = listOf(existing))
        coEvery { repository.getLocalSongs() } answers { playlist }
        val library = LocalMusicLibrary(context, repository, offline)
        assertThat(runCatching { library.renameTrack(existing.url, " ") }.exceptionOrNull())
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThat(runCatching { library.renameTrack("content://missing/track", "Name") }.exceptionOrNull())
            .isInstanceOf(java.io.IOException::class.java)
        coVerify(exactly = 0) { repository.mergeLocalSongs(any(), any(), any()) }
    }

    private fun track(tree: Uri, documentId: String) = GeneratedTrack(
        name = documentId.substringAfterLast('/'), artist = "Artist", durationMs = 180_000L,
        url = DocumentsContract.buildDocumentUriUsingTree(tree, documentId).toString(),
    )

    private suspend fun awaitScan(library: LocalMusicLibrary): LocalMusicLibrary.ImportReport =
        withTimeout(5_000L) {
            (library.state.first { it is LocalMusicLibrary.ImportState.Finished } as LocalMusicLibrary.ImportState.Finished).report
        }
}
