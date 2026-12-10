package com.lastwave.app.data.videoimport

import android.app.Application
import android.app.NotificationManager
import android.content.ComponentName
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.UriPermission
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.util.Base64
import com.google.common.truth.Truth.assertThat
import com.lastwave.app.R
import com.lastwave.app.data.generate.GeneratedTrack
import com.lastwave.app.data.localmusic.LocalMusicLibrary
import com.lastwave.app.data.localmusic.LocalOfflineRepository
import com.lastwave.app.data.localmusic.VideoAudioLibraryException
import com.lastwave.app.data.localmusic.videoAudioDirectory
import com.lastwave.app.data.playlist.PlaylistRepository
import com.lastwave.app.data.playlist.SavedPlaylist
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE, application = Application::class)
class VideoAudioConversionTest {
    @get:Rule val temp = TemporaryFolder()

    private val context = mockk<Context>()
    private val resolver = mockk<ContentResolver>(relaxed = true)
    private val persistedPermissions = mutableListOf<UriPermission>()
    private val importer = mockk<VideoAudioImporter>()
    private val uri = Uri.parse("content://example.test/document/synthetic-video")
    private val digest = ByteArray(32) { 7 }
    private val artwork = byteArrayOf(10, 20, 30)
    private val track = GeneratedTrack(name = "Synthetic", artist = "", url = "/test/synthetic.mp3")
    private lateinit var store: VideoAudioTaskStore

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val root = temp.newFolder("no-backup")
        store = VideoAudioTaskStore(File(root, "video-audio-task"))
        every { context.noBackupFilesDir } returns root
        every { context.contentResolver } returns resolver
        every { context.packageName } returns "com.lastwave.app"
        every { context.getSystemService(NotificationManager::class.java) } returns null
        every { context.startForegroundService(any()) } returns ComponentName("com.lastwave.app", "TestService")
        every { resolver.persistedUriPermissions } answers { persistedPermissions.toList() }
        every { resolver.takePersistableUriPermission(any(), any()) } answers {
            val grantedUri = firstArg<Uri>()
            val permission = mockk<UriPermission>()
            every { permission.uri } returns grantedUri
            every { permission.isReadPermission } returns true
            persistedPermissions += permission
        }
        every { resolver.releasePersistableUriPermission(any(), any()) } answers {
            val releasedUri = firstArg<Uri>()
            persistedPermissions.removeAll { it.uri == releasedUri }
        }
        coEvery { importer.savedConversion(uri, any()) } returns null
        coEvery { importer.savedResult(track.url) } returns track
        store.save(SavedVideoAudioTask(
            id = "task",
            title = "Synthetic",
            durationMs = 120L,
            source = uri.toString(),
            artwork = Base64.encodeToString(artwork, Base64.NO_WRAP),
            snapshotDigest = Base64.encodeToString(digest, Base64.NO_WRAP),
        ))
        store.snapshot.writeText("Original source bytes")
        store.staging.writeText("Unfinished MP3")
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun resumesFromCommittedSourceAndRestoresResultAfterAnotherProcessStart() = runTest {
        coEvery { importer.convert(any(), any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            assertThat(arg<File>(3).readText()).isEqualTo("Original source bytes")
            assertThat(arg<ByteArray>(4)).isEqualTo(digest)
            assertThat(arg<ByteArray>(5)).isEqualTo(artwork)
            assertThat(arg<File>(6).exists()).isFalse()
            arg<suspend () -> Unit>(8).invoke()
            track
        }
        val conversion = reopen()
        assertThat(conversion.task.value?.phase).isEqualTo(VideoAudioPhase.INTERRUPTED)
        conversion.resume("task")
        checkNotNull(conversion.run("task", this)).join()

        assertThat(conversion.task.value?.result).isEqualTo(track)
        assertThat(store.snapshot.exists()).isFalse()
        assertThat(store.staging.exists()).isFalse()
        assertThat(store.load()?.source).isNull()
        assertThat(store.load()?.artwork).isNull()
        assertThat(reopen().task.value?.result).isEqualTo(track)
        coVerify(exactly = 0) { importer.snapshot(any(), any()) }
        verify(exactly = 0) { resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    @Test
    fun adoptsDownloadedVideoAndRestartsWithoutWebDavOrDocumentAccess() = runTest {
        store.clear()
        val remote = Uri.parse("earhaven-webdav://connection/dav/synthetic.mp4")
        val preview = temp.newFile("remote.part").apply { writeText("Downloaded video") }
        val encoding = CompletableDeferred<Unit>()
        coEvery { importer.savedConversion(remote, digest) } returns null
        coEvery { importer.convert(any(), any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            assertThat(arg<Uri>(0)).isEqualTo(remote)
            assertThat(arg<File>(3).readText()).isEqualTo("Downloaded video")
            assertThat(arg<ByteArray>(4)).isEqualTo(digest)
            encoding.complete(Unit)
            awaitCancellation()
        }
        val conversion = VideoAudioConversion(context, importer)
        conversion.refreshCompletedTask()
        val id = checkNotNull(conversion.start(
            VideoAudioSource(remote, "Synthetic", 120L, emptyList(), null, VideoAudioSnapshot(preview, digest)), null,
        ))
        val worker = checkNotNull(conversion.run(id, this))
        encoding.await()
        assertThat(preview.exists()).isFalse()
        assertThat(store.load()?.snapshotDigest).isEqualTo(Base64.encodeToString(digest, Base64.NO_WRAP))
        worker.cancel()
        worker.join()

        assertThat(store.snapshot.isFile).isTrue()
        assertThat(store.load()?.source).isEqualTo(remote.toString())
        val restored = reopen()
        assertThat(restored.task.value?.phase).isEqualTo(VideoAudioPhase.INTERRUPTED)
        coEvery { importer.convert(any(), any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            assertThat(arg<Uri>(0)).isEqualTo(remote)
            assertThat(arg<File>(3).readText()).isEqualTo("Downloaded video")
            track
        }
        restored.resume(id)
        checkNotNull(restored.run(id, this)).join()

        assertThat(restored.task.value?.result).isEqualTo(track)
        assertThat(store.snapshot.exists()).isFalse()
        coVerify(exactly = 0) { importer.snapshot(any(), any()) }
        verify(exactly = 0) { resolver.takePersistableUriPermission(any(), any()) }
        verify(exactly = 0) { resolver.releasePersistableUriPermission(any(), any()) }
    }

    @Test
    fun staleNotificationCannotCancelCurrentTaskAndCancellationRemovesParts() = runTest {
        val encoding = CompletableDeferred<Unit>()
        coEvery { importer.convert(any(), any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            arg<File>(6).writeText("Still encoding")
            arg<(Int) -> Unit>(7).invoke(24)
            encoding.complete(Unit)
            awaitCancellation()
        }
        val conversion = reopen()
        conversion.resume("task")
        val worker = checkNotNull(conversion.run("task", this))
        encoding.await()

        assertThat(conversion.cancel("previous-task")).isNull()
        assertThat(conversion.task.value?.progress).isEqualTo(24)
        checkNotNull(conversion.cancel("task")).join()

        assertThat(worker.isCancelled).isTrue()
        assertThat(conversion.task.value?.phase).isEqualTo(VideoAudioPhase.CANCELLED)
        assertThat(store.snapshot.exists()).isFalse()
        assertThat(store.staging.exists()).isFalse()
        assertThat(store.load()).isNull()
    }

    @Test
    fun cleanupBeforeLibraryResetWaitsForAnInFlightCommit() = runTest {
        val committing = CompletableDeferred<Unit>()
        val finishCommit = CompletableDeferred<Unit>()
        val libraryReset = CompletableDeferred<Unit>()
        coEvery { importer.convert(any(), any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            arg<suspend () -> Unit>(8).invoke()
            withContext(NonCancellable) {
                committing.complete(Unit)
                finishCommit.await()
                track
            }
        }
        val conversion = reopen()
        conversion.resume("task")
        val worker = checkNotNull(conversion.run("task", this))
        committing.await()
        val reset = async { conversion.clearSavedData { libraryReset.complete(Unit) } }
        conversion.task.filterNotNull().first { it.phase == VideoAudioPhase.CANCELLING }

        assertThat(libraryReset.isCompleted).isFalse()
        finishCommit.complete(Unit)
        reset.await()

        assertThat(worker.isCompleted).isTrue()
        assertThat(libraryReset.isCompleted).isTrue()
        assertThat(conversion.task.value).isNull()
        assertThat(store.load()).isNull()
    }

    @Test
    fun idleResetLeavesConversionStorageAbsent() = runTest {
        store.clear()
        val storage = checkNotNull(store.snapshot.parentFile)
        check(storage.delete())
        val conversion = VideoAudioConversion(context, importer)

        conversion.clearSavedData { }

        assertThat(storage.exists()).isFalse()
    }

    @Test
    fun idleResetClearsLibraryWhenDiscardMarkerCannotBeWritten() = runTest {
        store.clear()
        val storage = checkNotNull(store.snapshot.parentFile)
        check(storage.delete())
        storage.writeText("Conversion storage is unavailable")
        val notifications = mockk<NotificationManager>(relaxed = true)
        every { context.getSystemService(NotificationManager::class.java) } returns notifications
        val conversion = VideoAudioConversion(context, importer)
        var libraryCleared = false

        conversion.clearSavedData { libraryCleared = true }

        assertThat(libraryCleared).isTrue()
        assertThat(conversion.task.value).isNull()
        verify(exactly = 1) { notifications.cancel(any<Int>()) }
    }

    @Test
    fun completedRecordCanBeClearedWhenDiscardMarkerCannotBeWritten() = runTest {
        store.save(SavedVideoAudioTask("task", "Synthetic", 120L, resultPath = track.url))
        val conversion = reopen()
        assertThat(conversion.task.value?.phase).isEqualTo(VideoAudioPhase.COMPLETE)
        val pendingMarker = File(store.snapshot.parentFile, "discarded.new")
        check(pendingMarker.mkdir())
        var libraryCleared = false

        conversion.clearSavedData {
            assertThat(store.load()).isNull()
            libraryCleared = true
        }

        assertThat(libraryCleared).isTrue()
        assertThat(conversion.task.value).isNull()
        assertThat(pendingMarker.exists()).isFalse()
        assertThat(store.isDiscarded()).isFalse()
    }

    @Test
    fun failedResetCanRetryCleanupWithoutResumingTheConversion() = runTest {
        check(store.staging.delete())
        check(store.staging.mkdir())
        val blockedPart = File(store.staging, "blocked")
        blockedPart.writeText("Unfinished MP3")
        val conversion = reopen()
        assertThat(conversion.task.value?.phase).isEqualTo(VideoAudioPhase.CLEANUP_FAILED)
        val blockedMarker = File(store.snapshot.parentFile, "discarded")
        check(blockedMarker.mkdir())
        val reset = runCatching {
            conversion.clearSavedData { error("Library should stay intact when task cleanup fails") }
        }
        assertThat(reset.exceptionOrNull()).isInstanceOf(IOException::class.java)
        assertThat(conversion.task.value?.phase).isEqualTo(VideoAudioPhase.CLEANUP_FAILED)
        conversion.resume("task")
        assertThat(conversion.task.value?.phase).isEqualTo(VideoAudioPhase.CLEANUP_FAILED)

        check(blockedMarker.delete())
        check(blockedPart.delete())
        checkNotNull(conversion.retryCleanup("task")).join()
        assertThat(conversion.task.value?.phase).isEqualTo(VideoAudioPhase.CANCELLED)
        assertThat(conversion.task.value?.error).isNull()
        assertThat(store.load()).isNull()
        assertThat(store.snapshot.exists()).isFalse()
    }

    @Test
    fun restartCleanupRetryKeepsOriginalTaskAndSnapshotForResume() = runTest {
        val stored = checkNotNull(store.load()).copy(releaseReadPermission = true)
        store.save(stored)
        check(store.staging.delete())
        check(store.staging.mkdir())
        val blockedPart = File(store.staging, "blocked")
        blockedPart.writeText("Unfinished MP3")

        val conversion = VideoAudioConversion(context, importer)
        conversion.refreshCompletedTask()
        val failed = conversion.task.value
        assertThat(failed?.id).isEqualTo(stored.id)
        assertThat(failed?.phase).isEqualTo(VideoAudioPhase.CLEANUP_FAILED)
        assertThat(failed?.error).isEqualTo(R.string.video_audio_cleanup_failed)
        assertThat(conversion.hasUnfinishedTask()).isTrue()
        conversion.resume(stored.id)
        conversion.start(VideoAudioSource(uri, "New video", 120L, emptyList(), null), null)
        assertThat(conversion.task.value).isEqualTo(failed)
        assertThat(store.load()).isEqualTo(stored)
        verify(exactly = 0) { context.startForegroundService(any()) }

        checkNotNull(conversion.retryCleanup(stored.id)).join()
        assertThat(conversion.task.value?.phase).isEqualTo(VideoAudioPhase.CLEANUP_FAILED)
        assertThat(store.isDiscarded()).isFalse()
        check(blockedPart.delete())

        val checkingSavedResult = CompletableDeferred<Unit>()
        val finishChecking = CompletableDeferred<Unit>()
        coEvery { importer.savedConversion(uri, any()) } coAnswers {
            checkingSavedResult.complete(Unit)
            finishChecking.await()
            null
        }
        val retry = checkNotNull(conversion.retryCleanup(stored.id))
        checkingSavedResult.await()
        assertThat(conversion.task.value?.phase).isEqualTo(VideoAudioPhase.CANCELLING)
        assertThat(conversion.retryCleanup(stored.id)).isNull()
        assertThat(conversion.cancel(stored.id)).isNull()
        finishChecking.complete(Unit)
        retry.join()

        assertThat(conversion.task.value?.phase).isEqualTo(VideoAudioPhase.INTERRUPTED)
        assertThat(conversion.task.value?.id).isEqualTo(stored.id)
        assertThat(conversion.task.value?.error).isNull()
        assertThat(conversion.retryCleanup(stored.id)).isNull()
        assertThat(store.load()).isEqualTo(stored)
        assertThat(store.snapshot.readText()).isEqualTo("Original source bytes")
        assertThat(store.staging.exists()).isFalse()
        assertThat(store.isDiscarded()).isFalse()
        verify(exactly = 0) { resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }

        coEvery { importer.convert(any(), any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            assertThat(arg<File>(3).readText()).isEqualTo("Original source bytes")
            track
        }
        conversion.resume(stored.id)
        checkNotNull(conversion.run(stored.id, this)).join()
        assertThat(conversion.task.value?.result).isEqualTo(track)
        coVerify(exactly = 0) { importer.snapshot(any(), any()) }
    }

    @Test
    fun repeatedLibraryLookupFailuresKeepSavedInputForResume() = runTest {
        grantPersistedReadPermission()
        val stored = checkNotNull(store.load()).copy(releaseReadPermission = true)
        store.save(stored)
        check(store.staging.delete())
        check(store.staging.mkdir())
        val blockedPart = File(store.staging, "blocked")
        blockedPart.writeText("Unfinished MP3")
        val lookupFailure = VideoAudioLibraryException(SQLiteException("Synthetic library lookup failure"))
        coEvery { importer.savedConversion(uri, any()) } throws lookupFailure
        coEvery { importer.convert(any(), any(), any(), any(), any(), any(), any(), any(), any()) } throws lookupFailure

        val conversion = reopen()
        assertThat(conversion.task.value?.phase).isEqualTo(VideoAudioPhase.CLEANUP_FAILED)
        check(blockedPart.delete())
        checkNotNull(conversion.retryCleanup(stored.id)).join()
        assertThat(conversion.task.value?.phase).isEqualTo(VideoAudioPhase.INTERRUPTED)
        assertThat(conversion.task.value?.error).isEqualTo(R.string.video_audio_library_unavailable)
        assertThat(store.staging.exists()).isFalse()

        repeat(2) {
            conversion.resume(stored.id)
            checkNotNull(conversion.run(stored.id, this)).join()

            assertThat(conversion.task.value?.id).isEqualTo(stored.id)
            assertThat(conversion.task.value?.phase).isEqualTo(VideoAudioPhase.INTERRUPTED)
            assertThat(conversion.task.value?.error).isEqualTo(R.string.video_audio_library_unavailable)
            assertThat(store.load()).isEqualTo(stored)
            assertThat(store.snapshot.readText()).isEqualTo("Original source bytes")
        }
        verify(exactly = 0) { resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }

        coEvery { importer.convert(any(), any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            assertThat(arg<File>(3).readText()).isEqualTo("Original source bytes")
            assertThat(arg<ByteArray>(4)).isEqualTo(digest)
            assertThat(arg<ByteArray>(5)).isEqualTo(artwork)
            track
        }
        conversion.resume(stored.id)
        checkNotNull(conversion.run(stored.id, this)).join()

        assertThat(conversion.task.value?.result).isEqualTo(track)
        assertThat(store.load()?.resultPath).isEqualTo(track.url)
        assertThat(store.snapshot.exists()).isFalse()
        coVerify(exactly = 1) { importer.savedConversion(uri, any()) }
        coVerify(exactly = 0) { importer.snapshot(any(), any()) }
        verify(exactly = 1) { resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    @Test
    fun firstLibrarySaveFailureKeepsTheSnapshotAndCanBeRetried() = runTest {
        grantPersistedReadPermission()
        val stored = checkNotNull(store.load()).copy(releaseReadPermission = true)
        store.save(stored)
        val prefs = RuntimeEnvironment.getApplication()
            .getSharedPreferences("video_audio_save_test", Context.MODE_PRIVATE)
        prefs.edit().putBoolean("auto_scan_enabled", false).apply()
        val musicFiles = temp.newFolder("files")
        every { context.getSharedPreferences("local_music", Context.MODE_PRIVATE) } returns prefs
        every { context.filesDir } returns musicFiles

        val repository = mockk<PlaylistRepository>()
        val library = LocalMusicLibrary(context, repository, mockk<LocalOfflineRepository>())
        var indexed = SavedPlaylist(1L, "Local songs", "", "local", emptyList(), 0L)
        var libraryAvailable = false
        coEvery { repository.mergeLocalSongs(any(), any(), emptySet()) } answers {
            if (!libraryAvailable) throw SQLiteException("Synthetic first library read failure")
            indexed = indexed.copy(tracks = secondArg())
            indexed
        }
        coEvery { importer.convert(any(), any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            assertThat(arg<File>(3).readText()).isEqualTo("Original source bytes")
            assertThat(arg<ByteArray>(4)).isEqualTo(digest)
            assertThat(arg<ByteArray>(5)).isEqualTo(artwork)
            val encoded = arg<File>(6).apply { writeText("Encoded MP3") }
            arg<suspend () -> Unit>(8).invoke()
            library.storeConvertedVideoAudio(uri, digest, encoded, stored.title)
        }

        val conversion = reopen()
        conversion.resume(stored.id)
        checkNotNull(conversion.run(stored.id, this)).join()

        assertThat(conversion.task.value?.phase).isEqualTo(VideoAudioPhase.INTERRUPTED)
        assertThat(conversion.task.value?.error).isEqualTo(R.string.video_audio_library_unavailable)
        assertThat(store.load()).isEqualTo(stored)
        assertThat(store.snapshot.readText()).isEqualTo("Original source bytes")
        assertThat(videoAudioDirectory(musicFiles).listFiles()?.toList()).isEmpty()
        assertThat(indexed.tracks).isEmpty()
        verify(exactly = 0) { resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }

        libraryAvailable = true
        conversion.resume(stored.id)
        checkNotNull(conversion.run(stored.id, this)).join()

        val result = checkNotNull(conversion.task.value?.result)
        assertThat(conversion.task.value?.id).isEqualTo(stored.id)
        assertThat(conversion.task.value?.phase).isEqualTo(VideoAudioPhase.COMPLETE)
        assertThat(File(result.url).readText()).isEqualTo("Encoded MP3")
        assertThat(indexed.tracks).containsExactly(result)
        assertThat(store.load()?.resultPath).isEqualTo(result.url)
        assertThat(store.snapshot.exists()).isFalse()
        coVerify(exactly = 2) { repository.mergeLocalSongs(any(), any(), emptySet()) }
        coVerify(exactly = 0) { importer.snapshot(any(), any()) }
        verify(exactly = 1) { resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    @Test
    fun restartCleanupRetryHonorsPersistedCancellation() = runTest {
        grantPersistedReadPermission()
        store.save(checkNotNull(store.load()).copy(releaseReadPermission = true))
        store.markDiscarded()
        check(store.staging.delete())
        check(store.staging.mkdir())
        val blockedPart = File(store.staging, "blocked")
        blockedPart.writeText("Unfinished MP3")

        val conversion = VideoAudioConversion(context, importer)
        conversion.refreshCompletedTask()
        assertThat(conversion.task.value?.phase).isEqualTo(VideoAudioPhase.CLEANUP_FAILED)
        assertThat(store.isDiscarded()).isTrue()

        check(blockedPart.delete())
        check(File(store.staging.parentFile, "discarded.new").mkdir())
        checkNotNull(conversion.retryCleanup("task")).join()
        assertThat(conversion.task.value?.phase).isEqualTo(VideoAudioPhase.CANCELLED)
        assertThat(store.load()).isNull()
        assertThat(store.snapshot.exists()).isFalse()
        assertThat(store.staging.exists()).isFalse()
        assertThat(store.isDiscarded()).isFalse()
        coVerify(exactly = 0) { importer.savedConversion(uri, any()) }
        verify { resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    @Test
    fun restartWithOnlyDiscardMarkerStillOffersCleanupRetry() = runTest {
        store.clear()
        store.markDiscarded()
        check(store.staging.mkdir())
        val blockedPart = File(store.staging, "blocked")
        blockedPart.writeText("Unfinished MP3")

        val conversion = VideoAudioConversion(context, importer)
        conversion.refreshCompletedTask()
        val failed = checkNotNull(conversion.task.value)
        assertThat(failed.phase).isEqualTo(VideoAudioPhase.CLEANUP_FAILED)
        assertThat(failed.error).isEqualTo(R.string.video_audio_cleanup_failed)
        assertThat(conversion.hasUnfinishedTask()).isTrue()

        check(blockedPart.delete())
        checkNotNull(conversion.retryCleanup(failed.id)).join()
        assertThat(conversion.task.value?.phase).isEqualTo(VideoAudioPhase.CANCELLED)
        assertThat(store.staging.exists()).isFalse()
        assertThat(store.isDiscarded()).isFalse()
    }

    @Test
    fun restartAfterLibraryCommitShowsResultWithoutReencoding() = runTest {
        coEvery { importer.savedConversion(uri, any()) } returns track

        assertThat(reopen().task.value?.result).isEqualTo(track)
        assertThat(store.snapshot.exists()).isFalse()
        assertThat(store.staging.exists()).isFalse()
        assertThat(store.load()?.resultPath).isEqualTo(track.url)
        coVerify(exactly = 0) { importer.convert(any(), any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun cancellationPersistedBeforeProcessDeathCannotBeResumed() = runTest {
        grantPersistedReadPermission()
        store.save(checkNotNull(store.load()).copy(releaseReadPermission = true))
        store.markDiscarded()
        val conversion = VideoAudioConversion(context, importer)
        conversion.refreshCompletedTask()

        assertThat(conversion.task.value).isNull()
        assertThat(store.load()).isNull()
        assertThat(store.snapshot.exists()).isFalse()
        assertThat(store.staging.exists()).isFalse()
        verify(exactly = 1) { resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    @Test
    fun interruptionDuringCoverEncodingRequiresReselection() = runTest {
        store.save(checkNotNull(store.load()).copy(artworkReady = false, artwork = null, snapshotDigest = null))
        val conversion = reopen()

        assertThat(conversion.task.value?.phase).isEqualTo(VideoAudioPhase.FAILED)
        assertThat(conversion.task.value?.error).isEqualTo(R.string.video_audio_cover_failed)
        assertThat(conversion.hasUnfinishedTask()).isFalse()
        assertThat(store.load()?.source).isNull()
        assertThat(store.snapshot.exists()).isFalse()
        coVerify(exactly = 0) { importer.snapshot(any(), any()) }
    }

    @Test
    fun terminalFailureReopensWithFeedbackAndNoPrivateSource() = runTest {
        store.save(checkNotNull(store.load()).copy(snapshotDigest = null))
        coEvery { importer.snapshot(uri, any()) } throws FileNotFoundException("Synthetic document was moved")
        val conversion = reopen()
        conversion.resume("task")
        checkNotNull(conversion.run("task", this)).join()
        val state = reopen().task.value

        assertThat(state?.phase).isEqualTo(VideoAudioPhase.FAILED)
        assertThat(state?.error).isEqualTo(R.string.video_audio_read_failed)
        assertThat(store.load()?.source).isNull()
        assertThat(store.load()?.artwork).isNull()
    }

    private fun grantPersistedReadPermission() {
        val permission = mockk<UriPermission>()
        every { permission.uri } returns uri
        every { permission.isReadPermission } returns true
        persistedPermissions += permission
    }

    private suspend fun reopen(): VideoAudioConversion =
        VideoAudioConversion(context, importer).also { it.task.filterNotNull().first() }
}
