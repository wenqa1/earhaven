package com.lastwave.app.data.download

import android.app.Application
import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.google.common.truth.Truth.assertThat
import com.lastwave.app.R
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import java.io.IOException
import java.time.Duration
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE, application = Application::class)
class DirectDownloadsTest {
    @get:Rule val temp = TemporaryFolder()
    private val context = mockk<Context>()
    private val manager = mockk<DownloadManager>()
    private val inspector = mockk<DirectDownloadInspector>()
    private val resolver = mockk<ContentResolver>()
    private var status = DownloadManager.STATUS_RUNNING
    private val statusesById = mutableMapOf<Long, Int>()
    private var reason = 0
    private var bytes = 128L
    private var total = 1024L
    private var nextId = 10L
    private var visible = true
    private val hiddenDownloads = mutableSetOf<Long>()
    private val descriptions = linkedMapOf<Long, String>()
    private var interruptRegistration = false
    private var loseRegistrationReply = false
    private var afterDownloadQuery: (() -> Unit)? = null
    private var failFilteredCursorMove = false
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
        every { manager.enqueue(any()) } answers {
            val id = nextId++
            descriptions[id] = Shadows.shadowOf(firstArg<DownloadManager.Request>()).description.toString()
            if (interruptRegistration) throw RegistrationInterrupted()
            if (loseRegistrationReply) -1L else id
        }
        every { manager.query(any()) } answers {
            val ids = Shadows.shadowOf(firstArg<DownloadManager.Query>()).ids
            object : MatrixCursor(arrayOf(DownloadManager.COLUMN_STATUS, DownloadManager.COLUMN_REASON,
                DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR, DownloadManager.COLUMN_TOTAL_SIZE_BYTES,
                DownloadManager.COLUMN_ID, DownloadManager.COLUMN_DESCRIPTION)) {
                override fun onMove(oldPosition: Int, newPosition: Int): Boolean =
                    if (ids != null && failFilteredCursorMove) false else super.onMove(oldPosition, newPosition)
            }.apply {
                if (visible) descriptions.forEach { (id, description) ->
                    if (id !in hiddenDownloads && (ids == null || id in ids)) {
                        addRow(arrayOf<Any>(statusesById[id] ?: status, reason, bytes, total, id, description))
                    }
                }
            }.also {
                val afterQuery = afterDownloadQuery
                afterDownloadQuery = null
                afterQuery?.invoke()
            }
        }
        every { manager.remove(*anyLongVararg()) } answers {
            firstArg<LongArray>().count { descriptions.remove(it) != null }
        }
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
    fun acceptedDownloadIsRecoveredAndCanBeCancelledAfterInterruptedRegistration() = runBlocking<Unit> {
        descriptions[8L] = "Download from another feature"
        interruptRegistration = true
        val failure = runCatching { repository.enqueue("https://example.test/pending.mp3", "Pending") }.exceptionOrNull()
        assertThat(failure).isInstanceOf(RegistrationInterrupted::class.java)

        val restored = DirectDownloadRepository(context, inspector)
        val task = restored.tasks().single()
        assertThat(task.status).isEqualTo(DirectDownloadStatus.RUNNING)
        restored.cancel(task.id)
        assertThat(restored.tasks().single().status).isEqualTo(DirectDownloadStatus.CANCELLED)
        assertThat(descriptions.keys).containsExactly(8L)
        verify(exactly = 1) { manager.enqueue(any()) }
    }

    @Test
    fun aDownloadBecomingVisibleAfterTheFirstRecoveryQueryKeepsItsTaskIdentity() = runBlocking<Unit> {
        loseRegistrationReply = true
        assertThat(runCatching { repository.enqueue("https://example.test/delayed.mp3", "Delayed") }.exceptionOrNull())
            .isInstanceOf(IOException::class.java)
        visible = false
        val restored = DirectDownloadRepository(context, inspector)
        val missing = restored.tasks().single()
        assertThat(missing.status).isEqualTo(DirectDownloadStatus.QUEUED)
        restored.retry(missing.id)

        visible = true
        val recovered = restored.tasks().single()
        assertThat(recovered.id).isEqualTo(missing.id)
        assertThat(recovered.importKey).isEqualTo("${missing.id}-10")
        assertThat(recovered.status).isEqualTo(DirectDownloadStatus.RUNNING)
        restored.clearAll()
        assertThat(descriptions).isEmpty()
        verify(exactly = 1) { manager.enqueue(any()) }
    }

    @Test
    fun cancellingAfterRegistrationTimeoutRemovesTheLateTaskAndKeepsItCancelled() = runBlocking<Unit> {
        val task = enqueueWithLateRegistration()
        repository.cancel(task.id)
        assertThat(repository.tasks().single().status).isEqualTo(DirectDownloadStatus.CANCELLED)

        val restored = DirectDownloadRepository(context, inspector)
        assertThat(restored.tasks().single().status).isEqualTo(DirectDownloadStatus.CANCELLED)
        hiddenDownloads.clear()
        val cancelled = restored.tasks().single()
        assertThat(cancelled.id).isEqualTo(task.id)
        assertThat(cancelled.status).isEqualTo(DirectDownloadStatus.CANCELLED)
        assertThat(descriptions.keys).containsExactly(8L)
    }

    @Test
    fun removingAfterRegistrationTimeoutCleansUpTheLateTaskAfterRestart() = runBlocking<Unit> {
        val task = enqueueWithLateRegistration()
        repository.remove(task.id)

        val restored = DirectDownloadRepository(context, inspector)
        assertThat(restored.tasks()).isEmpty()
        hiddenDownloads.clear()
        assertThat(restored.tasks()).isEmpty()
        assertThat(descriptions.keys).containsExactly(8L)
    }

    @Test
    fun lateTaskRemovalIsRetriedAfterUnsuccessfulDeletes() = runBlocking<Unit> {
        val task = enqueueWithLateRegistration()
        repository.remove(task.id)
        hiddenDownloads.clear()
        failFilteredCursorMove = true
        every { manager.remove(10L) } returns -1 andThen 0 andThenAnswer {
            if (descriptions.remove(10L) != null) 1 else 0
        }

        assertThat(repository.tasks()).isEmpty()
        assertThat(descriptions.keys).containsExactly(8L, 10L)
        assertThat(DirectDownloadRepository(context, inspector).tasks()).isEmpty()
        assertThat(descriptions.keys).containsExactly(8L, 10L)
        assertThat(DirectDownloadRepository(context, inspector).tasks()).isEmpty()
        assertThat(descriptions.keys).containsExactly(8L)
        verify(exactly = 3) { manager.remove(10L) }
    }

    @Test
    fun lateTaskRemovalIsResolvedWhenTheSystemRowIsAlreadyGone() = runBlocking<Unit> {
        val task = enqueueWithLateRegistration()
        repository.remove(task.id)
        hiddenDownloads.clear()
        afterDownloadQuery = { descriptions.remove(10L) }

        assertThat(repository.tasks()).isEmpty()
        val prefs = context.getSharedPreferences("direct_downloads", Context.MODE_PRIVATE)
        assertThat(prefs.getStringSet("pending_removals", emptySet())).isEmpty()
        assertThat(descriptions.keys).containsExactly(8L)
        verify(exactly = 1) { manager.remove(10L) }
    }

    @Test
    fun cancellingNewlyRecoveredDownloadRetriesFailedSystemRemoval() = runBlocking<Unit> {
        val task = enqueueWithLateRegistration()
        hiddenDownloads.clear()
        every { manager.remove(10L) } returns -1 andThenAnswer {
            if (descriptions.remove(10L) != null) 1 else 0
        }

        repository.cancel(task.id)
        assertThat(descriptions.keys).containsExactly(8L, 10L)
        val cancelled = DirectDownloadRepository(context, inspector).tasks().single()
        assertThat(cancelled.id).isEqualTo(task.id)
        assertThat(cancelled.status).isEqualTo(DirectDownloadStatus.CANCELLED)
        assertThat(descriptions.keys).containsExactly(8L)
        verify(exactly = 2) { manager.remove(10L) }
    }

    @Test
    fun removingRegisteredDownloadResumesCleanupAtStartupAfterInterruption() = runBlocking<Unit> {
        val id = repository.enqueue("https://example.test/registered.mp3", "Registered")
        every { manager.remove(10L) } throws RegistrationInterrupted() andThenAnswer {
            if (descriptions.remove(10L) != null) 1 else 0
        }
        every { context.registerReceiver(any(), any(), any(), null, any()) } returns null

        assertThat(runCatching { repository.remove(id) }.exceptionOrNull()).isInstanceOf(RegistrationInterrupted::class.java)
        assertThat(descriptions.keys).containsExactly(10L)
        val restored = DirectDownloadRepository(context, inspector)
        coroutineScope { restored.startCleanup(this) }
        assertThat(descriptions).isEmpty()
        assertThat(restored.tasks()).isEmpty()
    }

    @Test
    fun clearingDownloadsDropsPrivateHistoryAndRetriesBothKindsOfPendingRemoval() = runBlocking<Unit> {
        enqueueWithLateRegistration()
        repository.enqueue("https://example.test/registered-one.mp3", "Private One")
        repository.enqueue("https://example.test/registered-two.mp3", "Private Two")
        var blockRemoval = true
        every { manager.remove(*anyLongVararg()) } answers {
            firstArg<LongArray>().count { downloadId ->
                (!blockRemoval || downloadId != 11L) && descriptions.remove(downloadId) != null
            }
        }

        repository.clearAll()
        val prefs = context.getSharedPreferences("direct_downloads", Context.MODE_PRIVATE)
        assertThat(prefs.all.values.joinToString()).doesNotContain("https://")
        assertThat(prefs.all.values.joinToString()).doesNotContain("Private")
        assertThat(descriptions.keys).containsExactly(8L, 10L, 11L)

        blockRemoval = false
        val restored = DirectDownloadRepository(context, inspector)
        assertThat(restored.tasks()).isEmpty()
        assertThat(descriptions.keys).containsExactly(8L, 10L)
        hiddenDownloads.clear()
        assertThat(restored.tasks()).isEmpty()
        assertThat(descriptions.keys).containsExactly(8L)
    }

    @Test
    fun clearingHistoryPersistsAcrossAnInterruptedSystemQuery() = runBlocking<Unit> {
        enqueueWithLateRegistration()
        afterDownloadQuery = { throw RegistrationInterrupted() }

        assertThat(runCatching { repository.clearAll() }.exceptionOrNull()).isInstanceOf(RegistrationInterrupted::class.java)
        val prefs = context.getSharedPreferences("direct_downloads", Context.MODE_PRIVATE)
        assertThat(prefs.all.values.joinToString()).doesNotContain(LATE_DOWNLOAD_URL)
        assertThat(descriptions.keys).containsExactly(8L, 10L)

        hiddenDownloads.clear()
        assertThat(DirectDownloadRepository(context, inspector).tasks()).isEmpty()
        assertThat(descriptions.keys).containsExactly(8L)
    }

    @Test
    fun clearingHistoryDefersCleanupIfTheSystemQueryFails() = runBlocking<Unit> {
        enqueueWithLateRegistration()
        afterDownloadQuery = { throw IOException("Download provider unavailable") }

        repository.clearAll()

        val prefs = context.getSharedPreferences("direct_downloads", Context.MODE_PRIVATE)
        assertThat(prefs.getString("tasks", null)).isEqualTo("[]")
        assertThat(repository.hasPendingRemovals()).isTrue()
        assertThat(descriptions.keys).containsExactly(8L, 10L)

        hiddenDownloads.clear()
        val restored = DirectDownloadRepository(context, inspector)
        assertThat(restored.tasks()).isEmpty()
        assertThat(restored.hasPendingRemovals()).isFalse()
        assertThat(descriptions.keys).containsExactly(8L)
    }

    @Test
    fun clearingAfterRegistrationTimeoutDropsHistoryAndCleansUpTheLateTaskAfterRestart() = runBlocking<Unit> {
        enqueueWithLateRegistration()
        repository.clearAll()
        val prefs = context.getSharedPreferences("direct_downloads", Context.MODE_PRIVATE)
        assertThat(prefs.all.values.filterIsInstance<String>().none { LATE_DOWNLOAD_URL in it }).isTrue()

        val restored = DirectDownloadRepository(context, inspector)
        assertThat(restored.tasks()).isEmpty()
        hiddenDownloads.clear()
        assertThat(restored.tasks()).isEmpty()
        assertThat(descriptions.keys).containsExactly(8L)
    }

    @Test
    fun retryingAfterRegistrationTimeoutCleansUpTheLateTaskAndKeepsTheReplacement() = runBlocking<Unit> {
        val task = enqueueWithLateRegistration()
        repository.retry(task.id)

        val restored = DirectDownloadRepository(context, inspector)
        val replacement = restored.tasks().single()
        assertThat(replacement.id).isEqualTo(task.id)
        assertThat(replacement.status).isEqualTo(DirectDownloadStatus.RUNNING)
        assertThat(replacement.importKey).isEqualTo("${task.id}-11")
        hiddenDownloads.clear()
        assertThat(restored.tasks()).containsExactly(replacement)
        assertThat(descriptions.keys).containsExactly(8L, 11L)
        verify(exactly = 2) { manager.enqueue(any()) }
    }

    @Test
    fun completionDuringClearStillRemovesTheLateTaskInTheBackground() = runBlocking<Unit> {
        enqueueWithLateRegistration()
        val receiver = slot<BroadcastReceiver>()
        every { context.registerReceiver(capture(receiver), any(), any(), null, any()) } returns null
        coroutineScope {
            repository.startCleanup(this)
            coroutineContext.job.children.toList().forEach { it.join() }
            lateinit var broadcastCleanup: Job
            afterDownloadQuery = {
                hiddenDownloads.clear()
                val activeJobs = coroutineContext.job.children.toSet()
                receiver.captured.onReceive(context, Intent(DownloadManager.ACTION_DOWNLOAD_COMPLETE))
                broadcastCleanup = coroutineContext.job.children.single { it !in activeJobs }
            }
            repository.clearAll()
            broadcastCleanup.join()
            assertThat(descriptions.keys).containsExactly(8L)
        }
    }

    @Test
    fun completionBroadcastRetriesRegisteredRemovalAfterAnException() = runBlocking<Unit> {
        val taskId = repository.enqueue("https://example.test/registered.mp3", "Registered")
        every { manager.remove(10L) } throws IOException("Download provider unavailable") andThenAnswer {
            if (descriptions.remove(10L) != null) 1 else 0
        }
        val receiver = slot<BroadcastReceiver>()
        every { context.registerReceiver(capture(receiver), any(), any(), null, any()) } returns null

        coroutineScope {
            repository.startCleanup(this)
            coroutineContext.job.children.toList().forEach { it.join() }
            repository.remove(taskId)
            assertThat(repository.hasPendingRemovals()).isTrue()
            assertThat(descriptions.keys).containsExactly(10L)
            receiver.captured.onReceive(context, Intent(DownloadManager.ACTION_DOWNLOAD_COMPLETE))
        }

        assertThat(repository.hasPendingRemovals()).isFalse()
        assertThat(descriptions).isEmpty()
        verify(exactly = 2) { manager.remove(10L) }
    }

    @Test
    fun clearAllRetriesBothRemovalKindsWithoutBroadcastOrPageVisit() = runBlocking<Unit> {
        enqueueWithLateRegistration()
        repository.enqueue("https://example.test/registered.mp3", "Registered")
        status = DownloadManager.STATUS_SUCCESSFUL
        every { manager.remove(11L) } throws IOException("Download provider unavailable") andThenAnswer {
            if (descriptions.remove(11L) != null) 1 else 0
        }
        every { context.registerReceiver(any(), any(), any(), null, any()) } returns null

        coroutineScope {
            repository.startCleanup(this)
            coroutineContext.job.children.toList().forEach { it.join() }
            afterDownloadQuery = { hiddenDownloads.clear() }
            repository.clearAll()
        }

        assertThat(repository.hasPendingRemovals()).isFalse()
        assertThat(descriptions.keys).containsExactly(8L)
        verify(exactly = 2) { manager.remove(11L) }
        verify(exactly = 1) { manager.remove(10L) }
    }

    @Test
    fun clearAllRetriesPendingRegistrationWithoutBroadcastOrPageVisit() = runBlocking<Unit> {
        enqueueWithLateRegistration()
        every { context.registerReceiver(any(), any(), any(), null, any()) } returns null

        coroutineScope {
            repository.startCleanup(this)
            coroutineContext.job.children.toList().forEach { it.join() }
            afterDownloadQuery = { hiddenDownloads.clear() }
            repository.clearAll()
        }

        assertThat(repository.hasPendingRemovals()).isFalse()
        assertThat(descriptions.keys).containsExactly(8L)
        verify(exactly = 1) { manager.remove(10L) }
    }

    @Test
    fun interruptedRetryRecoversReplacementAndRemovesPreviousSystemTask() = runBlocking<Unit> {
        val id = repository.enqueue("https://example.test/retry.mp3", "Retry")
        status = DownloadManager.STATUS_FAILED
        interruptRegistration = true
        assertThat(runCatching { repository.retry(id) }.exceptionOrNull()).isInstanceOf(RegistrationInterrupted::class.java)
        assertThat(descriptions.keys).containsExactly(10L, 11L)
        every { manager.remove(10L) } returns -1 andThenAnswer {
            if (descriptions.remove(10L) != null) 1 else 0
        }

        status = DownloadManager.STATUS_SUCCESSFUL
        val restored = DirectDownloadRepository(context, inspector)
        val (task, uri) = restored.completed(id)
        assertThat(task.importKey).isEqualTo("$id-11")
        assertThat(uri.toString()).isEqualTo("content://downloads/11")
        assertThat(descriptions.keys).containsExactly(10L, 11L)
        assertThat(DirectDownloadRepository(context, inspector).tasks().single().importKey).isEqualTo("$id-11")
        assertThat(descriptions.keys).containsExactly(11L)
    }

    @Test
    fun retryRegistersReplacementEvenWhenOldSystemTaskCannotBeImmediatelyRemoved() = runBlocking<Unit> {
        val id = repository.enqueue("https://example.test/retry.mp3", "Retry")
        status = DownloadManager.STATUS_FAILED
        every { manager.remove(10L) } returns 0 andThenAnswer {
            if (descriptions.remove(10L) != null) 1 else 0
        }

        repository.retry(id)
        assertThat(descriptions.keys).containsExactly(10L, 11L)
        status = DownloadManager.STATUS_RUNNING
        val replacement = DirectDownloadRepository(context, inspector).tasks().single()
        assertThat(replacement.importKey).isEqualTo("$id-11")
        assertThat(replacement.status).isEqualTo(DirectDownloadStatus.RUNNING)
        assertThat(descriptions.keys).containsExactly(11L)
    }

    @Test
    fun clearingDataRemovesAcceptedDownloadEvenBeforeItIsRecoveredOnThePage() = runBlocking<Unit> {
        interruptRegistration = true
        assertThat(runCatching { repository.enqueue("https://example.test/clear.mp3", "Clear") }.exceptionOrNull())
            .isInstanceOf(RegistrationInterrupted::class.java)

        val restored = DirectDownloadRepository(context, inspector)
        restored.clearAll()
        assertThat(restored.tasks()).isEmpty()
        assertThat(descriptions).isEmpty()
    }

    @Test
    fun unacceptedRequestRemainsInTheListAndCanBeRetried() = runBlocking<Unit> {
        every { manager.enqueue(any()) } returns -1L
        assertThat(runCatching { repository.enqueue("https://example.test/unavailable.mp3", "Retry later") }.exceptionOrNull())
            .isInstanceOf(IOException::class.java)
        val restored = DirectDownloadRepository(context, inspector)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(6))
        val failed = restored.tasks().single()
        assertThat(failed.status).isEqualTo(DirectDownloadStatus.FAILED)
        every { manager.enqueue(any()) } answers {
            val id = nextId++
            descriptions[id] = Shadows.shadowOf(firstArg<DownloadManager.Request>()).description.toString()
            id
        }
        restored.retry(failed.id)
        assertThat(restored.tasks().single().status).isEqualTo(DirectDownloadStatus.RUNNING)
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
    fun retryingOldFailureDoesNotDuplicateAnActiveDownloadOfTheSameLink() = runBlocking<Unit> {
        val url = "https://example.test/song.mp3"
        val failed = repository.enqueue(url, "First")
        statusesById[10L] = DownloadManager.STATUS_FAILED
        val active = repository.enqueue(url, "Second")

        assertThat(repository.retry(failed)).isEqualTo(active)

        verify(exactly = 2) { manager.enqueue(any()) }
        assertThat(repository.tasks().filter { it.active }.map { it.id }).containsExactly(active)
        assertThat(repository.tasks().first { it.id == failed }.status).isEqualTo(DirectDownloadStatus.FAILED)
    }

    @Test
    fun retryingOldFailureDoesNotDuplicateALaterAttemptThatIsStillBeingRegistered() = runBlocking<Unit> {
        val failed = repository.enqueue(LATE_DOWNLOAD_URL, "First")
        statusesById[10L] = DownloadManager.STATUS_FAILED
        hiddenDownloads += 11L
        loseRegistrationReply = true
        try {
            assertThat(runCatching { repository.enqueue(LATE_DOWNLOAD_URL, "Second") }.exceptionOrNull())
                .isInstanceOf(IOException::class.java)
        } finally {
            loseRegistrationReply = false
        }
        ShadowSystemClock.advanceBy(Duration.ofSeconds(6))
        val pending = repository.tasks().first()
        assertThat(pending.status).isEqualTo(DirectDownloadStatus.FAILED)
        assertThat(pending.id).isNotEqualTo(failed)

        assertThat(repository.retry(failed)).isEqualTo(pending.id)

        verify(exactly = 2) { manager.enqueue(any()) }
        hiddenDownloads.clear()
        assertThat(repository.tasks().filter { it.active }.map { it.id }).containsExactly(pending.id)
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

        repository.markImported(id, expectedImportKey = first.importKey)
        assertThat(repository.completed(id).first.imported).isFalse()

        repository.markImported(id, expectedImportKey = replacement.importKey)
        assertThat(repository.completed(id).first.imported).isTrue()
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
        reason = DownloadManager.ERROR_CANNOT_RESUME
        assertThat(repository.tasks().single().error).isEqualTo(R.string.direct_download_cannot_resume)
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

    private suspend fun enqueueWithLateRegistration(): DirectDownloadTask {
        descriptions[8L] = "Download from another feature"
        hiddenDownloads += nextId
        loseRegistrationReply = true
        try {
            assertThat(runCatching { repository.enqueue(LATE_DOWNLOAD_URL, "Delayed") }.exceptionOrNull())
                .isInstanceOf(IOException::class.java)
        } finally {
            loseRegistrationReply = false
        }
        ShadowSystemClock.advanceBy(Duration.ofSeconds(6))
        return repository.tasks().single().also {
            assertThat(it.status).isEqualTo(DirectDownloadStatus.FAILED)
        }
    }

    private class RegistrationInterrupted : Error()

    private companion object {
        const val LATE_DOWNLOAD_URL = "https://example.test/still-registering.mp3"
    }
}
