package com.lastwave.app.data.localmusic

import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import com.google.common.truth.Truth.assertThat
import com.lastwave.app.data.generate.GeneratedTrack
import com.lastwave.app.data.playlist.PlaylistRepository
import com.lastwave.app.data.playlist.SavedPlaylist
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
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
        coEvery { repository.getLocalSongs() } answers { playlist }
        coEvery { repository.ensureLocalSongs() } answers { playlist }
        coEvery { repository.getAll() } answers {
            listOf(playlist, SavedPlaylist(2L, "Saved", "", "custom", extraTracks, 0L))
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
    fun clearingSavedDataDeletesManagedDownloadsAndLeavesOriginalFiles() = runBlocking<Unit> {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        try {
            val imported = library.storeDownloadedAudio(source, "clear", "Song.webm")
            val original = File(temp.root, "original.mp3").apply { writeBytes(bytes) }

            library.clearSavedData(null)

            assertThat(playlist.tracks).isEmpty()
            assertThat(File(imported.url).exists()).isFalse()
            assertThat(original.readBytes()).isEqualTo(bytes)
        } finally {
            Dispatchers.resetMain()
        }
    }
}
