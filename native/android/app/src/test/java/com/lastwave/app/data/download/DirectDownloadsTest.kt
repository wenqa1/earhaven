package com.lastwave.app.data.download

import android.app.Application
import android.app.DownloadManager
import android.content.ContentResolver
import android.content.Context
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.google.common.truth.Truth.assertThat
import com.lastwave.app.R
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE, application = Application::class)
class DirectDownloadsTest {
    @get:Rule val temp = TemporaryFolder()
    private val context = mockk<Context>()
    private val manager = mockk<DownloadManager>()
    private val inspector = mockk<DirectDownloadInspector>()
    private val resolver = mockk<ContentResolver>()
    private var status = DownloadManager.STATUS_RUNNING
    private var reason = 0
    private var bytes = 128L
    private var total = 1024L
    private var nextId = 10L
    private var visible = true
    private lateinit var repository: DirectDownloadRepository

    @Before
    fun setUp() {
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("direct_downloads", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val directory = temp.newFolder("downloads")
        val media = temp.newFile("payload").apply { writeBytes(ByteArray(128) { 1 }) }
        every { context.getSystemService(DownloadManager::class.java) } returns manager
        every { context.getSystemService(android.app.LocaleManager::class.java) } returns
            app.getSystemService(android.app.LocaleManager::class.java)
        every { context.getSharedPreferences("direct_downloads", Context.MODE_PRIVATE) } returns prefs
        every { context.getExternalFilesDir(any()) } returns directory
        every { context.contentResolver } returns resolver
        every { context.resources } returns app.resources
        every { context.getString(R.string.direct_download_notification) } returns "Downloading media for EarHaven"
        every { context.createConfigurationContext(any()) } returns context
        every { manager.enqueue(any()) } answers { nextId++ }
        every { manager.query(any()) } answers {
            MatrixCursor(arrayOf(DownloadManager.COLUMN_STATUS, DownloadManager.COLUMN_REASON,
                DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR, DownloadManager.COLUMN_TOTAL_SIZE_BYTES)).apply {
                if (visible) addRow(arrayOf<Any>(status, reason, bytes, total))
            }
        }
        every { manager.remove(*anyLongVararg()) } returns 1
        every { manager.getUriForDownloadedFile(any()) } answers { Uri.parse("content://downloads/${firstArg<Long>()}") }
        every { resolver.openFileDescriptor(any(), "r") } answers {
            ParcelFileDescriptor.open(media, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        every { inspector.inspect(any()) } returns DirectDownloadMedia(DirectMediaKind.AUDIO, "audio/mpeg", "mp3")
        repository = DirectDownloadRepository(context, inspector)
    }

    @Test
    fun onlyAcceptsHttpsFilesWithoutEmbeddedCredentials() {
        for (url in listOf("http://example.test/song.mp3", "file:///music.mp3", "content://music/1",
            "https://user:password@example.test/song", "javascript:alert(1)", "", "https://example.test/" + "x".repeat(8200))) {
            assertThat(runCatching { DirectDownloadInput.parse(url, "") }.isFailure).isTrue()
        }
        val parsed = DirectDownloadInput.parse(" https://example.test/歌曲.mp3?key=private#preview ", "../bad\nname:*")
        assertThat(parsed.url).startsWith("https://example.test/")
        assertThat(parsed.url).doesNotContain("#")
        assertThat(parsed.filename).doesNotContain("/")
        assertThat(parsed.filename).doesNotContain("\n")
        assertThat(parsed.filename).doesNotContain(":")
    }

    @Test
    fun matchingActiveLinkReusesTaskAndRestoresAfterRepositoryRecreation() = runBlocking<Unit> {
        val id = repository.enqueue("https://example.test/audio.mp3?key=private", "Evening.mp3")
        assertThat(repository.enqueue("https://example.test/audio.mp3?key=private", "Duplicate")).isEqualTo(id)
        val restored = DirectDownloadRepository(context, inspector).tasks().single()
        assertThat(restored.id).isEqualTo(id)
        assertThat(restored.host).isEqualTo("example.test")
        assertThat(restored.status).isEqualTo(DirectDownloadStatus.RUNNING)
        assertThat(restored.bytes).isEqualTo(128L)
        assertThat(restored.totalBytes).isEqualTo(1024L)
        verify(exactly = 1) { manager.enqueue(any()) }
    }

    @Test
    fun completedTaskNeedsRealReadableNonemptyMediaAndCanBeImported() = runBlocking<Unit> {
        val id = repository.enqueue("https://example.test/audio", "Evening")
        status = DownloadManager.STATUS_SUCCESSFUL
        val (task, uri) = repository.completed(id)
        assertThat(uri.toString()).isEqualTo("content://downloads/10")
        assertThat(task.mediaFilename()).isEqualTo("Evening.mp3")
        repository.markImported(id)
        assertThat(DirectDownloadRepository(context, inspector).tasks().single().imported).isTrue()
        verify(exactly = 2) { inspector.inspect(any()) }
        every { resolver.openFileDescriptor(any(), "r") } throws IOException("File removed")
        assertThat(repository.tasks().single().status).isEqualTo(DirectDownloadStatus.FAILED)
    }

    @Test
    fun emptyOrWebPageDownloadsNeverAppearSuccessful() = runBlocking<Unit> {
        repository.enqueue("https://example.test/fake.mp3", "")
        status = DownloadManager.STATUS_SUCCESSFUL
        bytes = 0
        assertThat(repository.tasks().single().status).isEqualTo(DirectDownloadStatus.FAILED)
        bytes = 128
        every { inspector.inspect(any()) } throws IOException("No media track")
        val failed = repository.tasks().single()
        assertThat(failed.status).isEqualTo(DirectDownloadStatus.FAILED)
        assertThat(failed.error).isEqualTo(R.string.direct_download_invalid_media)
    }

    @Test
    fun cancellationAndRetryKeepOneTaskAndUseNewSystemDownload() = runBlocking<Unit> {
        val id = repository.enqueue("https://example.test/song.mp3", "Song")
        repository.cancel(id)
        assertThat(repository.tasks().single().status).isEqualTo(DirectDownloadStatus.CANCELLED)
        repository.retry(id)
        assertThat(repository.tasks().single().id).isEqualTo(id)
        assertThat(repository.tasks().single().status).isEqualTo(DirectDownloadStatus.RUNNING)
        status = DownloadManager.STATUS_SUCCESSFUL
        assertThat(repository.completed(id).second.toString()).isEqualTo("content://downloads/11")
        verify(exactly = 2) { manager.enqueue(any()) }
    }

    @Test
    fun retryOfRemovedDownloadUsesNewImportIdentityAndResetsImportedFlag() = runBlocking<Unit> {
        val id = repository.enqueue("https://example.test/song.mp3", "Song")
        status = DownloadManager.STATUS_SUCCESSFUL
        val first = repository.completed(id).first
        repository.markImported(id)
        visible = false
        assertThat(repository.tasks().single().status).isEqualTo(DirectDownloadStatus.FAILED)
        repository.retry(id)
        visible = true
        val replacement = repository.completed(id).first
        assertThat(replacement.importKey).isNotEqualTo(first.importKey)
        assertThat(replacement.imported).isFalse()
    }

    @Test
    fun waitingAndHttpFailuresHaveHonestLocalizedStates() = runBlocking<Unit> {
        repository.enqueue("https://example.test/song.mp3", "Song")
        status = DownloadManager.STATUS_PAUSED
        assertThat(repository.tasks().single().status).isEqualTo(DirectDownloadStatus.WAITING)
        status = DownloadManager.STATUS_FAILED
        reason = 403
        assertThat(repository.tasks().single().error).isEqualTo(R.string.direct_download_denied)
        reason = 404
        assertThat(repository.tasks().single().error).isEqualTo(R.string.direct_download_not_found)
        reason = DownloadManager.ERROR_INSUFFICIENT_SPACE
        assertThat(repository.tasks().single().error).isEqualTo(R.string.direct_download_no_space)
        visible = false
        assertThat(repository.tasks().single().error).isEqualTo(R.string.direct_download_missing)
    }

    @Test
    fun removeAndClearDeleteSystemTasksAndPrivateHistory() = runBlocking<Unit> {
        val first = repository.enqueue("https://example.test/one", "One")
        repository.enqueue("https://example.test/two", "Two")
        repository.remove(first)
        assertThat(repository.tasks()).hasSize(1)
        repository.clearAll()
        assertThat(DirectDownloadRepository(context, inspector).tasks()).isEmpty()
        verify(atLeast = 2) { manager.remove(*anyLongVararg()) }
    }

    @Test
    fun usesContainerRatherThanAudioCodecToChooseExtension() {
        assertThat(directDownloadExtension("audio/aac", DirectMediaKind.AUDIO)).isEqualTo("aac")
        assertThat(directDownloadExtension("audio/mp4", DirectMediaKind.AUDIO)).isEqualTo("m4a")
        assertThat(directDownloadExtension("video/mp4", DirectMediaKind.VIDEO)).isEqualTo("mp4")
        assertThat(directDownloadExtension("video/webm", DirectMediaKind.VIDEO)).isEqualTo("webm")
        assertThat(directDownloadExtension("application/octet-stream", DirectMediaKind.AUDIO)).isEqualTo("media")
    }
}
