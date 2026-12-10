package com.lastwave.app.data.localmusic

import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import androidx.room.Room
import com.google.common.truth.Truth.assertThat
import com.lastwave.app.data.generate.GeneratedTrack
import com.lastwave.app.data.generate.toStored
import com.lastwave.app.data.local.db.AppDatabase
import com.lastwave.app.data.local.db.SavedPlaylistEntity
import com.lastwave.app.data.playlist.PlaylistRepository
import com.lastwave.app.data.playlist.SavedPlaylist
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE, application = android.app.Application::class)
class DownloadedAudioStorageTest {
    @get:Rule val temp = TemporaryFolder()

    private val source = Uri.parse("content://downloads/my_downloads/42")
    private val resolver = mockk<ContentResolver>()
    private val context = mockk<Context>()
    private val repository = mockk<PlaylistRepository>()
    private val offline = mockk<LocalOfflineRepository>(relaxed = true)
    private var playlist = SavedPlaylist(1L, "Local songs", "", "local", emptyList(), 0L)
    private var extraTracks = emptyList<GeneratedTrack>()
    private val bytes = "already verified media payload".toByteArray()
    private lateinit var library: LocalMusicLibrary

    private val outputDir: File get() = File(context.filesDir, "${LocalMusicLibrary.DIR}/download-audio")
    private val videoDir: File get() = importedVideoDirectory(context.filesDir)
    private val videoArtDir: File get() = File(context.filesDir, "${LocalMusicLibrary.DIR}/video-art")

    @Before
    fun setUp() {
        val application = RuntimeEnvironment.getApplication()
        application.getSharedPreferences("local_music", Context.MODE_PRIVATE).edit()
            .clear().putBoolean("auto_scan_enabled", false).commit()
        every { context.filesDir } returns temp.newFolder("files")
        every { context.contentResolver } returns resolver
        every { context.getSharedPreferences(any(), any()) } answers {
            application.getSharedPreferences(firstArg(), secondArg())
        }
        every { context.checkPermission(any(), any(), any()) } returns PackageManager.PERMISSION_DENIED
        every { resolver.openInputStream(source) } answers { ByteArrayInputStream(bytes) }
        every { resolver.persistedUriPermissions } returns emptyList()
        every { offline.pendingTrackCount } returns MutableStateFlow(0)
        coEvery { repository.getLocalSongs() } answers { playlist }
        coEvery { repository.ensureLocalSongs() } answers { playlist }
        coEvery { repository.getAll() } answers {
            listOf(playlist, SavedPlaylist(2L, "Saved", "", "custom", extraTracks, 0L))
        }
        coEvery { repository.saveLocalVideoCover(any(), any()) } answers {
            val video = firstArg<GeneratedTrack>()
            val addIfMissing = secondArg<Boolean>()
            val path = LocalOfflineRepository.normalizeUrl(video.url)
            val matching = playlist.tracks.any {
                it.isVideo && LocalOfflineRepository.normalizeUrl(it.url) == path
            }
            if (matching) {
                playlist = playlist.copy(tracks = playlist.tracks.map {
                    if (it.isVideo && LocalOfflineRepository.normalizeUrl(it.url) == path) it.copy(artworkUrl = video.artworkUrl) else it
                })
            } else if (addIfMissing) {
                playlist = playlist.copy(tracks = playlist.tracks + video)
            } else {
                throw FileNotFoundException("Saved video is unavailable")
            }
        }
        coEvery { repository.mergeLocalSongs(any(), any(), any()) } answers {
            val updates = firstArg<Map<String, GeneratedTrack>>()
            val additions = secondArg<List<GeneratedTrack>>()
            val removals = thirdArg<Set<String>>()
            playlist = playlist.copy(tracks = (playlist.tracks.filterNot { it.url in removals }
                .map { updates[it.url] ?: it } + additions).distinctBy(GeneratedTrack::url))
            playlist
        }
        coEvery { repository.clearAll() } answers { playlist = playlist.copy(tracks = emptyList()) }
        coEvery { repository.withTrackReferenceLease<Any?>(any()) } coAnswers {
            firstArg<suspend () -> Any?>()()
        }
        coEvery { repository.trackUrlsWhileTrackReferenceLeaseHeld() } answers {
            (playlist.tracks + extraTracks).map(GeneratedTrack::url)
        }
        coEvery { repository.playlistTrackListsWhileTrackReferenceLeaseHeld() } answers {
            listOf(playlist.tracks, extraTracks)
        }
        coEvery { repository.removeLocalSongsWhileTrackReferenceLeaseHeld(any()) } answers {
            val removals = firstArg<Set<String>>()
            playlist = playlist.copy(tracks = playlist.tracks.filterNot { it.url in removals })
            playlist.tracks
        }
        coEvery { offline.withTrackUrls<Any?>(any()) } coAnswers {
            firstArg<suspend (Set<String>) -> Any?>()(emptySet())
        }
        library = LocalMusicLibrary(context, repository, offline)
    }

    @Test
    fun storesOriginalBytesAndContainerThenImportsOnlyOnce() = runBlocking<Unit> {
        val imported = library.storeDownloadedAudio(source, "download-42", "Evening.webm")
        val duplicate = library.storeDownloadedAudio(source, "download-42", "Evening.webm")

        assertThat(duplicate).isEqualTo(imported)
        assertThat(File(imported.url).parentFile).isEqualTo(outputDir)
        assertThat(File(imported.url).extension).isEqualTo("webm")
        assertThat(File(imported.url).readBytes()).isEqualTo(bytes)
        assertThat(imported.name).isEqualTo("Evening")
        assertThat(playlist.tracks).containsExactly(imported)
        assertThat(outputDir.listFiles()?.toList()).containsExactly(File(imported.url))
        verify(exactly = 1) { resolver.openInputStream(source) }
    }

    @Test
    fun separateDownloadsWithTheSameFilenameKeepSeparateRecordings() = runBlocking<Unit> {
        val first = library.storeDownloadedAudio(source, "first", "Song.m4a")
        val second = library.storeDownloadedAudio(source, "second", "Song.m4a")

        assertThat(first.url).isNotEqualTo(second.url)
        assertThat(playlist.tracks).containsExactly(first, second).inOrder()
    }

    @Test
    fun unknownContainerDoesNotGetRenamedToMp3OrEscapeTheManagedDirectory() = runBlocking<Unit> {
        val imported = library.storeDownloadedAudio(source, "../../outside", "../Original")

        assertThat(File(imported.url).parentFile).isEqualTo(outputDir)
        assertThat(File(imported.url).extension).isEqualTo("audio")
        assertThat(File(imported.url).readBytes()).isEqualTo(bytes)
    }

    @Test
    fun emptyDownloadsAreRejectedWithoutAnIndexEntryOrTemporaryFile() = runBlocking<Unit> {
        every { resolver.openInputStream(source) } returns ByteArrayInputStream(byteArrayOf())

        val failure = runCatching { library.storeDownloadedAudio(source, "empty", "Empty.mp3") }.exceptionOrNull()

        assertThat(failure).isInstanceOf(IOException::class.java)
        assertThat(playlist.tracks).isEmpty()
        assertThat(outputDir.listFiles()).isEmpty()
        coVerify(exactly = 0) { repository.mergeLocalSongs(any(), any(), any()) }
    }

    @Test
    fun copyFailuresAndCancellationCleanThePartialFile() = runBlocking<Unit> {
        for (error in listOf(IOException("Read failed"), CancellationException("Import cancelled"))) {
            every { resolver.openInputStream(source) } returns object : ByteArrayInputStream(bytes) {
                private var copied = false
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (copied) throw error
                    copied = true
                    return super.read(buffer, offset, 3)
                }
            }

            val failure = runCatching { library.storeDownloadedAudio(source, "partial", "Partial.mp3") }.exceptionOrNull()

            // Coroutine stack-trace recovery may copy an exception across the IO dispatcher.
            assertThat(failure).isInstanceOf(error.javaClass)
            assertThat(failure?.message).isEqualTo(error.message)
            assertThat(playlist.tracks).isEmpty()
            assertThat(outputDir.listFiles()).isEmpty()
        }
        coVerify(exactly = 0) { repository.mergeLocalSongs(any(), any(), any()) }
    }

    @Test
    fun failedLibraryCommitDoesNotLeaveACompletedFile() = runBlocking<Unit> {
        coEvery { repository.mergeLocalSongs(any(), any(), any()) } returns null

        val failure = runCatching { library.storeDownloadedAudio(source, "commit", "Song.flac") }.exceptionOrNull()

        assertThat(failure).isInstanceOf(IOException::class.java)
        assertThat(playlist.tracks).isEmpty()
        assertThat(outputDir.listFiles()).isEmpty()
    }

    @Test
    fun completedFileIsReindexedAfterAnInterruptedCommitWithoutReadingTheDownloadAgain() = runBlocking<Unit> {
        val imported = library.storeDownloadedAudio(source, "interrupted", "Song.ogg")
        playlist = playlist.copy(tracks = emptyList())
        every { resolver.openInputStream(source) } throws IOException("Source download was removed")

        val recovered = library.storeDownloadedAudio(source, "interrupted", "Song.ogg")

        assertThat(recovered.url).isEqualTo(imported.url)
        assertThat(playlist.tracks).containsExactly(recovered)
        assertThat(File(imported.url).readBytes()).isEqualTo(bytes)
    }

    @Test
    fun reindexFailureKeepsAnAlreadySavedFile() = runBlocking<Unit> {
        val imported = library.storeDownloadedAudio(source, "retained", "Song.aac")
        playlist = playlist.copy(tracks = emptyList())
        coEvery { repository.mergeLocalSongs(any(), any(), any()) } returns null

        val failure = runCatching { library.storeDownloadedAudio(source, "retained", "Song.aac") }.exceptionOrNull()

        assertThat(failure).isInstanceOf(IOException::class.java)
        assertThat(File(imported.url).readBytes()).isEqualTo(bytes)
    }

    @Test
    fun rescanningKeepsManagedDownloadsAndRemovesOnlyMissingOrEmptyOutputs() = runBlocking<Unit> {
        val current = library.storeDownloadedAudio(source, "current", "Current.mp3")
        val missing = library.storeDownloadedAudio(source, "missing", "Missing.m4a")
        val empty = library.storeDownloadedAudio(source, "empty", "Empty.webm")
        File(missing.url).delete()
        File(empty.url).writeBytes(byteArrayOf())

        library.rescanAll()
        val report = withTimeout(5_000L) {
            (library.state.first { it is LocalMusicLibrary.ImportState.Finished } as LocalMusicLibrary.ImportState.Finished).report
        }

        assertThat(playlist.tracks).containsExactly(current)
        assertThat(report.removed).isEqualTo(2)
        assertThat(File(current.url).readBytes()).isEqualTo(bytes)
    }

    @Test
    fun removingDownloadsProtectsOfflineLikesAndOtherPlaylistsWithoutDeletingSourceFiles() = runBlocking<Unit> {
        val unused = library.storeDownloadedAudio(source, "unused", "Unused.mp3")
        val shared = library.storeDownloadedAudio(source, "shared", "Shared.m4a")
        val liked = library.storeDownloadedAudio(source, "liked", "Liked.webm")
        val original = File(temp.root, "original.mp3").apply { writeBytes(bytes) }
        val sourceTrack = GeneratedTrack(name = "Source", artist = "Artist", url = original.absolutePath)
        playlist = playlist.copy(tracks = playlist.tracks + sourceTrack)
        extraTracks = listOf(shared.copy(url = "file://${shared.url}"))
        coEvery { offline.withTrackUrls<Any?>(any()) } coAnswers {
            firstArg<suspend (Set<String>) -> Any?>()(setOf(liked.url))
        }

        val retained = library.removeTracks(listOf(unused.url, shared.url, liked.url, sourceTrack.url))

        assertThat(retained).isEqualTo(1)
        assertThat(playlist.tracks).containsExactly(liked)
        assertThat(File(unused.url).exists()).isFalse()
        assertThat(File(shared.url).readBytes()).isEqualTo(bytes)
        assertThat(File(liked.url).readBytes()).isEqualTo(bytes)
        assertThat(original.readBytes()).isEqualTo(bytes)
    }

    @Test
    fun orphanCleanupDeletesOnlyUnreferencedManagedDownloads() = runBlocking<Unit> {
        val current = library.storeDownloadedAudio(source, "current", "Current.mp3")
        val orphan = library.storeDownloadedAudio(source, "orphan", "Orphan.m4a")
        val shared = library.storeDownloadedAudio(source, "shared", "Shared.webm")
        playlist = playlist.copy(tracks = listOf(current))
        extraTracks = listOf(shared)

        library.cleanupOrphansAsync()
        withTimeout(5_000L) { while (File(orphan.url).exists()) delay(10L) }

        assertThat(File(current.url).readBytes()).isEqualTo(bytes)
        assertThat(File(shared.url).readBytes()).isEqualTo(bytes)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun clearingSavedDataDeletesManagedMediaAndLeavesOriginalFiles() = runBlocking<Unit> {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        try {
            val imported = library.storeDownloadedAudio(source, "clear", "Song.webm")
            val video = saveVideo(cover = byteArrayOf(5, 6))
            val cover = artworkFile(video)
            val original = File(temp.root, "original.mp3").apply { writeBytes(bytes) }

            library.clearSavedData(null)

            assertThat(playlist.tracks).isEmpty()
            assertThat(File(imported.url).exists()).isFalse()
            assertThat(File(video.url).exists()).isFalse()
            assertThat(cover.exists()).isFalse()
            assertThat(original.readBytes()).isEqualTo(bytes)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun importingExactVideoRevisionKeepsOriginalBytesRenameAndArtwork() = runBlocking<Unit> {
        val cover = byteArrayOf(2, 7, 6)
        val imported = saveVideo(cover = cover)
        val indexed = imported.copy(url = "file://${imported.url}")
        playlist = playlist.copy(tracks = listOf(indexed))
        library.renameTrack(indexed.url, "Renamed video")

        val duplicate = saveVideo(filename = "Same video renamed.webm")
        val storedFile = File(LocalOfflineRepository.normalizeUrl(duplicate.url))

        assertThat(duplicate).isEqualTo(indexed.copy(name = "Renamed video"))
        assertThat(duplicate.isVideo).isTrue()
        assertThat(duplicate.durationMs).isEqualTo(15_000L)
        assertThat(storedFile.parentFile).isEqualTo(videoDir)
        assertThat(storedFile.extension).isEqualTo("mp4")
        assertThat(storedFile.readBytes()).isEqualTo(bytes)
        assertThat(artworkFile(duplicate).readBytes()).isEqualTo(cover)
        assertThat(playlist.tracks).containsExactly(duplicate)
        assertThat(videoDir.listFiles()?.toList()).containsExactly(storedFile)
    }

    @Test
    fun newRevisionKeepsPreviousVideoAndReferencesWhileCoverEditChangesOnlyItsArtwork() = runBlocking<Unit> {
        val original = saveVideo(cover = byteArrayOf(1))
        extraTracks = listOf(original)
        val replacementBytes = bytes.copyOf().apply { this[lastIndex] = 1 }
        val replacement = saveVideo(replacementBytes, cover = byteArrayOf(2))
        val edited = library.updateImportedVideoCover("file://${replacement.url}", byteArrayOf(3))

        assertThat(replacement.url).isNotEqualTo(original.url)
        assertThat(edited).isEqualTo(replacement.copy(artworkUrl = edited.artworkUrl))
        assertThat(edited.artworkUrl).isNotEqualTo(replacement.artworkUrl)
        assertThat(artworkFile(edited).readBytes()).isEqualTo(byteArrayOf(3))
        assertThat(artworkFile(original).readBytes()).isEqualTo(byteArrayOf(1))
        assertThat(File(original.url).readBytes()).isEqualTo(bytes)
        assertThat(File(replacement.url).readBytes()).isEqualTo(replacementBytes)
        assertThat(extraTracks).containsExactly(original)
        assertThat(playlist.tracks).containsExactly(original, edited).inOrder()
        assertThat(library.findSavedVideo(replacement.url)).isEqualTo(edited)
        coVerify(exactly = 1) { repository.saveLocalVideoCover(edited, addIfMissing = false) }
    }

    @Test
    fun savingTheSameCoverRepairsCorruptedBytes() = runBlocking<Unit> {
        val cover = byteArrayOf(2, 7, 6)
        val video = saveVideo(cover = cover)
        val file = artworkFile(video)
        file.writeBytes(ByteArray(cover.size))

        val repaired = library.updateImportedVideoCover(video.url, cover)

        assertThat(repaired.artworkUrl).isEqualTo(video.artworkUrl)
        assertThat(file.readBytes()).isEqualTo(cover)
    }

    @Test
    fun failedPlaylistWriteRollsBackCoverChangeAndCanBeRetried() = runBlocking<Unit> {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val dao = db.savedPlaylistDao()
            val playlists = PlaylistRepository(
                dao,
                fileExportHelper = mockk(relaxed = true),
                exportEvents = mockk(relaxed = true),
                publicMirror = mockk(relaxed = true),
                innerTube = mockk(relaxed = true),
                context = context,
            )
            val videoLibrary = LocalMusicLibrary(context, playlists, offline)
            val preview = temp.newFile().apply { writeBytes(bytes) }
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            val original = videoLibrary.storeImportedVideo(source, digest, preview, "Video.mp4", "Video", 15_000, byteArrayOf(1))
            val local = checkNotNull(playlists.getLocalSongs())
            val track = original.copy(url = "file://${original.url}")
            val tracks = Json.encodeToString(listOf(track.toStored()))
            dao.upsert(SavedPlaylistEntity(1L, "First", "", "custom", tracks, local.createdAtMillis + 1))
            dao.upsert(SavedPlaylistEntity(2L, "Second", "", "custom", tracks, local.createdAtMillis + 2))
            db.openHelper.writableDatabase.execSQL(
                """
                CREATE TRIGGER reject_cover BEFORE UPDATE OF tracksJson ON saved_playlists
                WHEN OLD.id = 2 BEGIN SELECT RAISE(ABORT, 'cover write blocked'); END
                """.trimIndent(),
            )

            val failure = runCatching { videoLibrary.updateImportedVideoCover(original.url, byteArrayOf(2)) }

            assertThat(failure.isFailure).isTrue()
            assertThat(playlists.getAll().map { it.tracks.single().artworkUrl })
                .containsExactly(original.artworkUrl, original.artworkUrl, original.artworkUrl)
            assertThat(artworkFile(original).readBytes()).isEqualTo(byteArrayOf(1))

            val importFailure = runCatching {
                videoLibrary.storeImportedVideo(source, digest, preview, "Video.mp4", "Video", 15_000, byteArrayOf(2))
            }
            assertThat(importFailure.isFailure).isTrue()
            assertThat(playlists.getAll().map { it.tracks.single().artworkUrl })
                .containsExactly(original.artworkUrl, original.artworkUrl, original.artworkUrl)

            db.openHelper.writableDatabase.execSQL("DROP TRIGGER reject_cover")
            val edited = videoLibrary.updateImportedVideoCover(original.url, byteArrayOf(2))

            assertThat(artworkFile(edited).readBytes()).isEqualTo(byteArrayOf(2))
            assertThat(playlists.getAll().map { it.tracks.single().artworkUrl })
                .containsExactly(edited.artworkUrl, edited.artworkUrl, edited.artworkUrl)
            assertThat(File(original.url).readBytes()).isEqualTo(bytes)
        } finally {
            db.close()
        }
    }

    @Test
    fun savingVideoReconcilesRestoredAssociationsUsingTheMergedLibrary() = runBlocking<Unit> {
        val previous = saveVideo()
        every { offline.pendingTrackCount } returns MutableStateFlow(3)

        val original = saveVideo(byteArrayOf(4, 2))

        coVerify(exactly = 1) { offline.resolveRestoredTracks(listOf(previous, original), emptyMap()) }
    }

    @Test
    fun videoImportStaysSuccessfulWhenRestoredAssociationsCannotBeReconnectedYet() = runBlocking<Unit> {
        every { offline.pendingTrackCount } returns MutableStateFlow(1)
        coEvery { offline.resolveRestoredTracks(any(), any()) } throws IOException("Offline data could not be saved")

        val imported = saveVideo()

        assertThat(playlist.tracks).containsExactly(imported)
        assertThat(File(imported.url).readBytes()).isEqualTo(bytes)
        assertThat(library.findSavedVideo(imported.url)).isEqualTo(imported)
        assertThat(offline.pendingTrackCount.value).isEqualTo(1)
    }

    @Test
    fun failedVideoIndexWriteKeepsThePreviewAndAFormerlyIndexedCopyAvailableForRetry() = runBlocking<Unit> {
        val saved = saveVideo(cover = byteArrayOf(8))
        extraTracks = listOf(saved)
        playlist = playlist.copy(tracks = emptyList())
        val preview = temp.newFile().apply { writeBytes(bytes) }
        val failure = IOException("local index unavailable")
        coEvery { repository.mergeLocalSongs(any(), any(), any()) } throws failure

        val reindexError = runCatching { saveVideo(snapshot = preview) }.exceptionOrNull()
        val replacementBytes = bytes.copyOf().apply { this[lastIndex] = 4 }
        val newPreview = temp.newFile().apply { writeBytes(replacementBytes) }
        val firstSaveError = runCatching { saveVideo(replacementBytes, snapshot = newPreview) }.exceptionOrNull()

        assertThat(reindexError?.message).isEqualTo(failure.message)
        assertThat(firstSaveError?.message).isEqualTo(failure.message)
        assertThat(File(saved.url).readBytes()).isEqualTo(bytes)
        assertThat(preview.readBytes()).isEqualTo(bytes)
        assertThat(newPreview.readBytes()).isEqualTo(replacementBytes)
        assertThat(videoDir.listFiles()?.toList()).containsExactly(File(saved.url))
        assertThat(playlist.tracks).isEmpty()
    }

    @Test
    fun snapshotChangedAfterPreviewCannotBePublishedUnderTheOldDigest() = runBlocking<Unit> {
        val preview = temp.newFile().apply { writeBytes(bytes.reversedArray()) }

        val failure = runCatching { saveVideo(snapshot = preview) }.exceptionOrNull()

        assertThat(failure).isInstanceOf(IOException::class.java)
        assertThat(preview.isFile).isTrue()
        assertThat(videoDir.listFiles()).isEmpty()
        assertThat(playlist.tracks).isEmpty()
    }

    @Test
    fun rescanAndRemovalProtectVideoCopiesWithReferencesAndLeaveSourceFilesIntact() = runBlocking<Unit> {
        val present = saveVideo()
        val missing = saveVideo(byteArrayOf(1))
        val unused = saveVideo(byteArrayOf(2))
        val shared = saveVideo(byteArrayOf(3))
        val liked = saveVideo(byteArrayOf(4))
        val original = temp.newFile("original.mp4").apply { writeBytes(bytes) }
        val sourceTrack = GeneratedTrack(name = "Source", artist = "Artist", url = original.absolutePath, isVideo = true)
        File(missing.url).delete()
        extraTracks = listOf(shared)
        coEvery { offline.withTrackUrls<Any?>(any()) } coAnswers {
            firstArg<suspend (Set<String>) -> Any?>()(setOf(liked.url))
        }

        library.rescanAll()
        val report = withTimeout(5_000L) {
            (library.state.first { it is LocalMusicLibrary.ImportState.Finished } as LocalMusicLibrary.ImportState.Finished).report
        }
        assertThat(report.removed).isEqualTo(1)
        assertThat(playlist.tracks).containsExactly(present, unused, shared, liked).inOrder()
        assertThat(library.findSavedVideo(missing.url)).isNull()
        assertThat(runCatching { requireExistingVideoAudio(context.filesDir, missing.url) }.exceptionOrNull())
            .isInstanceOf(FileNotFoundException::class.java)

        playlist = playlist.copy(tracks = playlist.tracks + sourceTrack)
        val protected = library.removeTracks(listOf(unused.url, shared.url, liked.url, sourceTrack.url))

        assertThat(protected).isEqualTo(1)
        assertThat(playlist.tracks).containsExactly(present, liked).inOrder()
        assertThat(File(unused.url).exists()).isFalse()
        assertThat(File(shared.url).isFile).isTrue()
        assertThat(File(liked.url).isFile).isTrue()
        assertThat(library.findSavedVideo(shared.url)).isNull()
        assertThat(library.findSavedVideo(original.absolutePath)).isNull()
        assertThat(original.readBytes()).isEqualTo(bytes)
    }

    private suspend fun saveVideo(
        payload: ByteArray = bytes,
        filename: String = "Clip.mp4",
        cover: ByteArray? = null,
        snapshot: File = temp.newFile().apply { writeBytes(payload) },
    ): GeneratedTrack = library.storeImportedVideo(
        source,
        MessageDigest.getInstance("SHA-256").digest(payload),
        snapshot,
        filename,
        "Clip",
        15_000L,
        cover,
    )

    private fun artworkFile(track: GeneratedTrack): File =
        videoArtDir.listFiles().orEmpty().single { Uri.fromFile(it).toString() == track.artworkUrl }
}
