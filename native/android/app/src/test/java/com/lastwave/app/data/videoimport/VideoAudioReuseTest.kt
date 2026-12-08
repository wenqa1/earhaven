package com.lastwave.app.data.videoimport

import android.content.ContentResolver
import android.content.Context
import android.content.res.AssetFileDescriptor
import android.database.MatrixCursor
import android.database.sqlite.SQLiteException
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.google.common.truth.Truth.assertThat
import com.lastwave.app.data.generate.GeneratedTrack
import com.lastwave.app.data.localmusic.LocalMusicLibrary
import com.lastwave.app.data.localmusic.LocalMusicNaming
import com.lastwave.app.data.localmusic.LocalOfflineRepository
import com.lastwave.app.data.localmusic.VideoAudioLibraryException
import com.lastwave.app.data.localmusic.videoAudioDirectory
import com.lastwave.app.data.playlist.PlaylistRepository
import com.lastwave.app.data.playlist.SavedPlaylist
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.unmockkConstructor
import io.mockk.verify
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
class VideoAudioReuseTest {
    @get:Rule val temp = TemporaryFolder()

    private val uri = Uri.parse("content://example.test/document/same-video")
    private val resolver = mockk<ContentResolver>()
    private val context = mockk<Context>()
    private val repository = mockk<PlaylistRepository>()
    private var sourceBytes = ByteArray(600_000) { 7 }
    private var playlist = SavedPlaylist(1L, "Local songs", "", "local", emptyList(), 0L)
    private lateinit var library: LocalMusicLibrary
    private lateinit var importer: VideoAudioImporter

    @Before
    fun setUp() {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("local_music", Context.MODE_PRIVATE)
        prefs.edit().clear().putBoolean("auto_scan_enabled", false).commit()
        every { context.getSharedPreferences("local_music", Context.MODE_PRIVATE) } returns prefs
        every { context.filesDir } returns temp.newFolder("files")
        every { context.cacheDir } returns temp.newFolder("cache")
        every { context.noBackupFilesDir } returns temp.newFolder("no-backup")
        every { context.contentResolver } returns resolver
        every { resolver.persistedUriPermissions } returns emptyList()
        every { resolver.takePersistableUriPermission(any(), any()) } returns Unit
        every { resolver.releasePersistableUriPermission(any(), any()) } returns Unit
        every { resolver.openAssetFileDescriptor(uri, "r", any()) } answers {
            val source = File(temp.root, "synthetic-video").apply { writeBytes(sourceBytes) }
            AssetFileDescriptor(ParcelFileDescriptor.open(source, ParcelFileDescriptor.MODE_READ_ONLY), 0,
                AssetFileDescriptor.UNKNOWN_LENGTH)
        }
        coEvery { repository.getLocalSongs() } answers { playlist }
        coEvery { repository.getAll() } answers { listOf(playlist) }
        coEvery { repository.mergeLocalSongs(any(), any(), emptySet()) } answers {
            val updates = firstArg<Map<String, GeneratedTrack>>()
            val additions = secondArg<List<GeneratedTrack>>()
            val urls = playlist.tracks.mapTo(HashSet(), GeneratedTrack::url)
            playlist = playlist.copy(tracks = playlist.tracks.map { updates[it.url] ?: it } +
                additions.filterNot { it.url in urls })
            playlist
        }
        library = LocalMusicLibrary(context, repository, mockk<LocalOfflineRepository>(relaxed = true))
        importer = VideoAudioImporter(context, library)
    }

    @Test
    fun directImportAcceptsAnAacTrackWithANegativePrimingTimestamp() = runBlocking<Unit> {
        val snapshot = File(temp.root, "preview.mp4").apply { writeBytes(sourceBytes) }
        val digest = MessageDigest.getInstance("SHA-256").digest(sourceBytes)
        every { resolver.query(uri, any(), null, null, null) } answers {
            MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply {
                addRow(arrayOf("AAC clip.mp4"))
            }
        }
        mockkConstructor(MediaExtractor::class)
        try {
            every { anyConstructed<MediaExtractor>().setDataSource(any<java.io.FileDescriptor>()) } returns Unit
            every { anyConstructed<MediaExtractor>().trackCount } returns 2
            every { anyConstructed<MediaExtractor>().getTrackFormat(0) } returns MediaFormat.createVideoFormat("video/avc", 640, 360)
            every { anyConstructed<MediaExtractor>().getTrackFormat(1) } returns MediaFormat.createAudioFormat("audio/mp4a-latm", 48_000, 2)
            var selected = -1
            every { anyConstructed<MediaExtractor>().selectTrack(any()) } answers { selected = firstArg() }
            every { anyConstructed<MediaExtractor>().unselectTrack(any()) } answers { selected = -1 }
            every { anyConstructed<MediaExtractor>().sampleTime } answers { if (selected == 1) -21_333L else 0L }
            every { anyConstructed<MediaExtractor>().sampleSize } answers { if (selected >= 0) 48L else -1L }

            val preview = importer.inspectForImport(uri, VideoAudioSnapshot(snapshot, digest))
            assertThat(preview.snapshot?.file).isEqualTo(snapshot)
            assertThat(preview.title).isEqualTo("AAC clip")
        } finally {
            unmockkConstructor(MediaExtractor::class)
        }
    }

    @Test
    fun sameUriAndSizeReuseOnlyTheMatchingBytesAndKeepOlderPaths() = runBlocking<Unit> {
        val original = save("first MP3")
        assertThat(importer.savedConversion(uri)).isEqualTo(original)

        sourceBytes[sourceBytes.lastIndex] = 8
        assertThat(importer.savedConversion(uri)).isNull()
        val replacement = save("second MP3")
        assertThat(replacement.url).isNotEqualTo(original.url)
        assertThat(importer.savedConversion(uri)).isEqualTo(replacement)
        assertThat(save("unused duplicate MP3")).isEqualTo(replacement)
        assertThat(playlist.tracks).containsExactly(original, replacement).inOrder()
        assertThat(File(original.url).readText()).isEqualTo("first MP3")
        assertThat(File(replacement.url).readText()).isEqualTo("second MP3")

        sourceBytes[sourceBytes.lastIndex] = 7
        assertThat(importer.savedConversion(uri)).isEqualTo(original)
        verify(exactly = 0) { resolver.query(any(), any(), any(), any(), any()) }
    }

    @Test
    fun legacyConversionStaysIndexedWithoutMatchingNewLookup() = runBlocking<Unit> {
        val outputDir = videoAudioDirectory(context.filesDir).apply { mkdirs() }
        val path = File(outputDir, LocalMusicNaming.stableId(uri.toString()) + ".mp3")
            .apply { writeText("legacy MP3") }
        val legacy = GeneratedTrack(name = "Legacy", artist = "Artist", url = path.absolutePath)
        playlist = playlist.copy(tracks = listOf(legacy))

        assertThat(importer.savedConversion(uri)).isNull()
        val current = save("proven MP3")

        assertThat(playlist.tracks).containsExactly(legacy, current).inOrder()
        assertThat(path.readText()).isEqualTo("legacy MP3")
        assertThat(importer.savedConversion(uri)).isEqualTo(current)
    }

    @Test
    fun savedPlaylistConversionIsReusedAfterRemovalFromLocalSongs() = runBlocking<Unit> {
        val original = save("MP3 with original cover")
        val retained = original.copy(name = "Saved conversion", url = "file://${original.url}")
        val savedPlaylist = SavedPlaylist(2L, "Favorites", "", "custom", listOf(retained), 0L)
        playlist = playlist.copy(tracks = emptyList())
        coEvery { repository.getAll() } answers { listOf(savedPlaylist, playlist) }

        val expected = retained.copy(url = original.url)
        assertThat(importer.savedConversion(uri)).isEqualTo(expected)
        assertThat(save("MP3 with another cover")).isEqualTo(expected)
        assertThat(File(original.url).readText()).isEqualTo("MP3 with original cover")
        assertThat(playlist.tracks).isEmpty()
    }

    @Test
    fun conversionLeftOnDiskBeforeIndexingDoesNotSkipSave() = runBlocking<Unit> {
        val previous = save("MP3 moved into place before the playlist commit")
        playlist = playlist.copy(tracks = emptyList())

        assertThat(importer.savedConversion(uri)).isNull()
        val converted = save("MP3 written during retry")

        assertThat(playlist.tracks).containsExactly(converted)
        assertThat(File(converted.url).readText()).isEqualTo("MP3 written during retry")
        assertThat(importer.savedConversion(uri)).isEqualTo(converted)
        assertThat(converted.url).isEqualTo(previous.url)
    }

    @Test
    fun failedLibraryReadsAbortBeforeDecodingOrReplacingExistingAudio() = runBlocking<Unit> {
        val existing = save("Indexed MP3")
        val digest = MessageDigest.getInstance("SHA-256").digest(sourceBytes)
        val staging = File(temp.root, "audio.part")
        coEvery { repository.getLocalSongs() } throws SQLiteException("Synthetic library lookup failure")

        val beforeDecode = runCatching {
            importer.convert(uri, "Video", 120L, File(temp.root, "unused-snapshot"), digest, null, staging,
                onProgress = {}, onSaving = { error("Cannot save after lookup failure") })
        }.exceptionOrNull()
        assertThat(beforeDecode).isInstanceOf(VideoAudioLibraryException::class.java)
        assertThat(beforeDecode?.cause).isInstanceOf(SQLiteException::class.java)

        staging.writeText("New MP3")
        val beforeReplacing = runCatching {
            library.storeConvertedVideoAudio(uri, digest, staging, "Video")
        }.exceptionOrNull()
        assertThat(beforeReplacing).isInstanceOf(VideoAudioLibraryException::class.java)
        assertThat(beforeReplacing?.cause).isInstanceOf(SQLiteException::class.java)
        assertThat(staging.readText()).isEqualTo("New MP3")
        assertThat(File(existing.url).readText()).isEqualTo("Indexed MP3")
        assertThat(playlist.tracks).containsExactly(existing)
    }

    @Test
    fun failedReplacementCommitKeepsPriorConversion() = runBlocking<Unit> {
        val original = save("first MP3")
        sourceBytes[sourceBytes.lastIndex] = 8
        coEvery { repository.mergeLocalSongs(any(), any(), emptySet()) } returns null

        val failure = runCatching { save("failed MP3") }.exceptionOrNull()

        assertThat(failure).isInstanceOf(VideoAudioLibraryException::class.java)
        assertThat(playlist.tracks).containsExactly(original)
        assertThat(File(original.url).readText()).isEqualTo("first MP3")
        assertThat(videoAudioDirectory(context.filesDir).listFiles()?.toList()).containsExactly(File(original.url))
        assertThat(importer.savedConversion(uri)).isNull()
    }

    @Test
    fun cancellationSignalsProviderWhenOpeningSourceIsBlocked() = runBlocking<Unit> {
        val opened = CompletableDeferred<Unit>()
        val signalled = CountDownLatch(1)
        every { resolver.openAssetFileDescriptor(uri, "r", any()) } answers {
            val signal = thirdArg<CancellationSignal>()
            signal.setOnCancelListener { signalled.countDown() }
            opened.complete(Unit)
            if (!signalled.await(5, TimeUnit.SECONDS)) throw IOException("Provider was not cancelled")
            signal.throwIfCanceled()
            null
        }
        val reading = launch { importer.snapshot(uri, File(temp.root, "snapshot")) }

        withTimeout(2_000L) { opened.await() }
        reading.cancel()
        withTimeout(2_000L) { reading.join() }

        assertThat(signalled.count).isEqualTo(0L)
    }

    @Test
    fun cancellationClosesSourceWhileReadIsBlocked() = runBlocking<Unit> {
        val readingStarted = CompletableDeferred<Unit>()
        val closed = CountDownLatch(1)
        val stream = mockk<FileInputStream>()
        val descriptor = mockk<AssetFileDescriptor>()
        every { resolver.openAssetFileDescriptor(uri, "r", any()) } returns descriptor
        every { descriptor.createInputStream() } returns stream
        every { stream.read(any<ByteArray>()) } answers {
            readingStarted.complete(Unit)
            if (!closed.await(5, TimeUnit.SECONDS)) throw IOException("Source was not closed")
            throw IOException("Source closed")
        }
        every { stream.close() } answers { closed.countDown() }
        val reading = launch { importer.snapshot(uri, File(temp.root, "snapshot")) }

        withTimeout(2_000L) { readingStarted.await() }
        reading.cancel()
        withTimeout(2_000L) { reading.join() }

        verify(exactly = 1) { stream.close() }
        verify(exactly = 0) { descriptor.close() }
    }

    private suspend fun save(output: String): GeneratedTrack {
        val digest = MessageDigest.getInstance("SHA-256").digest(sourceBytes)
        val staging = File.createTempFile("converted-", ".part", context.cacheDir).apply { writeText(output) }
        return library.storeConvertedVideoAudio(uri, digest, staging, "Video")
    }
}
