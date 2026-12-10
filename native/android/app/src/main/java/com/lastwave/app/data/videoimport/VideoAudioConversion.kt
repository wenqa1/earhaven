package com.lastwave.app.data.videoimport

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.util.Base64
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import com.lastwave.app.R
import com.lastwave.app.data.generate.GeneratedTrack
import com.lastwave.app.data.localmusic.VideoAudioLibraryException
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class VideoAudioPhase {
    PREPARING, CONVERTING, CANCELLING, SAVING, INTERRUPTED, CLEANUP_FAILED, COMPLETE, CANCELLED, FAILED;

    val running: Boolean get() = this == PREPARING || this == CONVERTING || this == CANCELLING || this == SAVING
    val unfinished: Boolean get() = running || this == INTERRUPTED || this == CLEANUP_FAILED
    val canCancel: Boolean get() = this == PREPARING || this == CONVERTING || this == INTERRUPTED
}

internal data class VideoAudioTask(
    val id: String,
    val title: String,
    val durationMs: Long,
    val phase: VideoAudioPhase,
    val progress: Int = 0,
    val result: GeneratedTrack? = null,
    @StringRes val error: Int? = null,
)

private data class VideoAudioSubmission(val source: VideoAudioSource, val cover: Bitmap?)

@Singleton
class VideoAudioConversion @Inject internal constructor(
    @ApplicationContext private val context: Context,
    private val importer: VideoAudioImporter,
    private val videoUriPermissions: LocalVideoUriPermissions = LocalVideoUriPermissions(context),
) {
    private val store = VideoAudioTaskStore(File(context.noBackupFilesDir, "video-audio-task"))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _task = MutableStateFlow<VideoAudioTask?>(null)
    internal val task = _task.asStateFlow()
    private var request: VideoAudioSubmission? = null
    private var saved: SavedVideoAudioTask? = null
    private var worker: Job? = null
    private var cleanupJob: Job? = null
    private var clearing = false
    private var restoreCleanupPending = false
    private val restored = scope.async { restoreSavedTask() }

    private suspend fun restoreSavedTask() {
        try {
            val (stored, discarded) = withContext(Dispatchers.IO) {
                store.load() to store.isDiscarded()
            }
            saved = stored
            stored?.takeIf { it.releaseReadPermission }?.source?.let(Uri::parse)
                ?.let(videoUriPermissions::adoptLegacyOwnership)
            videoUriPermissions.setConversionSource(
                stored?.source?.let(Uri::parse),
            )
            try {
                if (discarded) {
                    clearStored()
                } else {
                    withContext(Dispatchers.IO) {
                        store.removeInterruptedParts(keepSnapshot = stored?.snapshotDigest != null)
                    }
                }
            } catch (_: IOException) {
                restoreCleanupPending = !discarded
                _task.value = VideoAudioTask(
                    id = stored?.id ?: _task.value?.id ?: UUID.randomUUID().toString(),
                    title = stored?.title.orEmpty(),
                    durationMs = stored?.durationMs ?: 0L,
                    phase = VideoAudioPhase.CLEANUP_FAILED,
                    error = R.string.video_audio_cleanup_failed,
                )
                return
            }
            restoreCleanupPending = false
            _task.value = saved?.let { restore(it) }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            restoreCleanupPending = false
            _task.value = saved?.asTask(VideoAudioPhase.FAILED, error = R.string.video_audio_convert_failed)
        }
    }

    private suspend fun awaitRestored() {
        restored.await()
    }

    internal suspend fun hasUnfinishedTask(): Boolean {
        awaitRestored()
        return _task.value?.phase?.unfinished == true
    }

    private suspend fun restore(stored: SavedVideoAudioTask): VideoAudioTask? {
        stored.failure?.let { return stored.asTask(VideoAudioPhase.FAILED, error = it.message) }
        if (!stored.artworkReady) {
            return recordFailure(stored.asTask(VideoAudioPhase.FAILED), VideoAudioFailure.COVER)
        }
        val result = when {
            stored.resultPath != null -> importer.savedResult(stored.resultPath)
            stored.snapshotDigest != null && stored.source != null -> {
                val uri = Uri.parse(stored.source)
                val digest = decode(stored.snapshotDigest)
                try {
                    importer.savedConversion(uri, digest)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: VideoAudioLibraryException) {
                    return stored.asTask(VideoAudioPhase.INTERRUPTED, error = R.string.video_audio_library_unavailable)
                } catch (_: Exception) {
                    null
                }
            }
            else -> null
        }
        if (result != null) {
            if (stored.resultPath == null) finish(stored, result)
            return stored.asTask(VideoAudioPhase.COMPLETE, result = result)
        }
        if (stored.source != null) return stored.asTask(VideoAudioPhase.INTERRUPTED)
        clearStored()
        return null
    }

    internal suspend fun refreshCompletedTask() {
        awaitRestored()
        val before = _task.value ?: return
        val path = before.result?.url ?: return
        val track = try {
            importer.savedResult(path)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            return
        }
        _task.compareAndSet(before, track?.let { before.copy(result = it) })
        if (track == null && _task.value == null) VideoAudioConversionService.dismissNotification(context)
    }

    internal fun start(source: VideoAudioSource, cover: Bitmap?): String? {
        if (!restored.isCompleted || clearing || worker != null || cleanupJob != null ||
            _task.value?.phase?.unfinished == true
        ) return null
        val task = VideoAudioTask(UUID.randomUUID().toString(), source.title, source.durationMs, VideoAudioPhase.PREPARING)
        request = VideoAudioSubmission(source, cover)
        startService(task)
        return task.id
    }

    internal fun resume(id: String) {
        val task = _task.value ?: return
        if (clearing || worker != null || cleanupJob != null || task.id != id || task.phase != VideoAudioPhase.INTERRUPTED) return
        startService(task.copy(phase = VideoAudioPhase.PREPARING, progress = 0, error = null))
    }

    private fun startService(task: VideoAudioTask) {
        _task.value = task
        VideoAudioConversionService.dismissNotification(context)
        try {
            ContextCompat.startForegroundService(context, Intent(context, VideoAudioConversionService::class.java)
                .putExtra(VideoAudioConversionService.EXTRA_TASK_ID, task.id))
        } catch (_: RuntimeException) {
            startFailed(task.id)
        }
    }

    internal fun startFailed(id: String) {
        val task = _task.value ?: return
        if (task.id != id || task.phase != VideoAudioPhase.PREPARING) return
        val preview = request?.source?.snapshot?.file
        request = null
        _task.value = task.copy(
            phase = if (saved?.id == id) VideoAudioPhase.INTERRUPTED else VideoAudioPhase.FAILED,
            error = R.string.video_audio_background_start_failed,
        )
        if (preview != null) {
            scope.launch(Dispatchers.IO) { preview.delete() }
        }
    }

    internal fun run(id: String, serviceScope: CoroutineScope): Job? {
        val task = _task.value ?: return null
        if (task.id != id || task.phase != VideoAudioPhase.PREPARING || worker != null || clearing) return null
        val submission = request
        request = null
        val job = serviceScope.launch(start = CoroutineStart.LAZY) {
            try {
                val stored = if (submission != null) prepare(task, submission)
                    else saved?.takeIf { it.id == id } ?: throw IOException("Conversion task unavailable")
                currentCoroutineContext().ensureActive()
                val result = perform(stored)
                finish(saved ?: stored, result)
                if (_task.value?.phase != VideoAudioPhase.CANCELLING) {
                    _task.value = task.copy(phase = VideoAudioPhase.COMPLETE, progress = 100, result = result)
                }
            } catch (error: CancellationException) {
                if (_task.value?.phase != VideoAudioPhase.CANCELLING) {
                    val stored = saved?.takeIf { it.id == id }
                    val interrupted = stored?.artworkReady == true
                    val state = if (interrupted) task.copy(phase = VideoAudioPhase.INTERRUPTED)
                        else recordFailure(task, if (stored == null) VideoAudioFailure.CONVERSION else VideoAudioFailure.COVER)
                    if (_task.value?.phase != VideoAudioPhase.CANCELLING) _task.value = state
                }
                throw error
            } catch (_: VideoAudioLibraryException) {
                if (_task.value?.phase != VideoAudioPhase.CANCELLING) {
                    _task.value = task.copy(
                        phase = VideoAudioPhase.INTERRUPTED,
                        error = R.string.video_audio_library_unavailable,
                    )
                }
            } catch (error: Exception) {
                if (_task.value?.phase != VideoAudioPhase.CANCELLING) {
                    val failure = error.videoAudioFailure() ?: if (saved?.takeIf { it.id == id }?.artworkReady == false) {
                        VideoAudioFailure.COVER
                    } else {
                        VideoAudioFailure.CONVERSION
                    }
                    val state = recordFailure(task, failure)
                    if (_task.value?.phase != VideoAudioPhase.CANCELLING) _task.value = state
                }
            } finally {
                submission?.source?.snapshot?.let { preview ->
                    withContext(NonCancellable + Dispatchers.IO) { preview.file.delete() }
                }
                worker = null
            }
        }
        worker = job
        job.start()
        return job
    }

    private suspend fun prepare(task: VideoAudioTask, submission: VideoAudioSubmission): SavedVideoAudioTask {
        val uri = submission.source.uri
        val cover = submission.cover
        submission.source.snapshot?.let { return prepareSnapshot(task, uri, cover, it) }
        videoUriPermissions.setConversionSource(uri)
        val initial = withContext(NonCancellable) {
            val stored = withContext(Dispatchers.IO) {
                val ownsRead = try {
                    videoUriPermissions.take(uri)
                } catch (_: SecurityException) {
                    // A transient grant can still be used to prepare the durable snapshot.
                    false
                }
                val record = SavedVideoAudioTask(task.id, task.title, task.durationMs, source = uri.toString(),
                    releaseReadPermission = ownsRead, artworkReady = cover == null)
                store.save(record)
                record
            }
            saved = stored
            stored
        }
        if (cover == null) return initial
        val artwork = withContext(Dispatchers.IO) { encode(importer.encodeCover(cover)) }
        return initial.copy(artwork = artwork, artworkReady = true).also { persist(it) }
    }

    private suspend fun prepareSnapshot(
        task: VideoAudioTask,
        uri: Uri,
        cover: Bitmap?,
        preview: VideoAudioSnapshot,
    ): SavedVideoAudioTask = withContext(NonCancellable) {
        // A crash before the last write must never pair this snapshot with an older task's digest.
        val artwork = withContext(Dispatchers.IO) { cover?.let { encode(importer.encodeCover(it)) } }
        val pending = SavedVideoAudioTask(task.id, task.title, task.durationMs)
        persist(pending)
        withContext(Dispatchers.IO) { store.adoptSnapshot(preview.file) }
        pending.copy(source = uri.toString(), artwork = artwork, snapshotDigest = encode(preview.digest)).also { persist(it) }
    }

    private suspend fun perform(stored: SavedVideoAudioTask): GeneratedTrack {
        val uri = Uri.parse(stored.source ?: throw IOException("Conversion source unavailable"))
        val knownDigest = stored.snapshotDigest?.let(::decode)
        val digest = if (knownDigest != null && withContext(Dispatchers.IO) { store.snapshot.isFile }) {
            knownDigest
        } else {
            if (uri.scheme != ContentResolver.SCHEME_CONTENT) throw FileNotFoundException()
            if (knownDigest != null) persist(stored.copy(snapshotDigest = null))
            val fingerprint = importer.snapshot(uri, store.snapshot)
            if (fingerprint.size != 32) throw IOException("Conversion fingerprint unavailable")
            persist(stored.copy(snapshotDigest = encode(fingerprint)))
            fingerprint
        }
        if (_task.value?.phase == VideoAudioPhase.CANCELLING) throw CancellationException()
        _task.update { it?.copy(phase = VideoAudioPhase.CONVERTING) }
        return importer.convert(uri, stored.title, stored.durationMs, store.snapshot, digest, stored.artwork?.let(::decode),
            staging = store.staging,
            onProgress = { percent ->
                _task.update { if (it?.phase == VideoAudioPhase.CONVERTING) it.copy(progress = percent) else it }
            },
            onSaving = {
                withContext(Dispatchers.Main.immediate) {
                    if (_task.value?.phase == VideoAudioPhase.CANCELLING) throw CancellationException()
                    _task.update { it?.copy(phase = VideoAudioPhase.SAVING) }
                }
            },
        )
    }

    private suspend fun persist(record: SavedVideoAudioTask) = withContext(NonCancellable) {
        withContext(Dispatchers.IO) { store.save(record) }
        saved = record
    }

    private suspend fun finish(record: SavedVideoAudioTask, result: GeneratedTrack) = withContext(NonCancellable) {
        try {
            withContext(Dispatchers.IO) {
                releaseSource(record)
                store.clearParts()
            }
            persist(SavedVideoAudioTask(record.id, record.title, record.durationMs, resultPath = result.url))
            videoUriPermissions.setConversionSource(null)
        } catch (_: IOException) {
            return@withContext
        }
    }

    private suspend fun recordFailure(task: VideoAudioTask, failure: VideoAudioFailure): VideoAudioTask =
        withContext(NonCancellable) {
            val record = saved?.takeIf { it.id == task.id }
            try {
                withContext(Dispatchers.IO) {
                    record?.let(::releaseSource)
                    store.clearParts()
                }
                persist(SavedVideoAudioTask(task.id, task.title, task.durationMs, failure = failure))
                videoUriPermissions.setConversionSource(null)
                task.copy(phase = VideoAudioPhase.FAILED, error = failure.message)
            } catch (_: IOException) {
                val phase = if (record?.source != null && record.artworkReady) VideoAudioPhase.INTERRUPTED else VideoAudioPhase.FAILED
                task.copy(phase = phase, error = failure.message)
            }
        }

    internal fun cancel(id: String): Job? {
        val task = _task.value ?: return null
        if (task.id != id || !task.phase.canCancel) return null
        return startCleanup(task, restoreAfterCleanup = false)
    }

    internal fun retryCleanup(id: String): Job? {
        val task = _task.value ?: return null
        if (task.id != id || task.phase != VideoAudioPhase.CLEANUP_FAILED) return null
        return startCleanup(task, restoreAfterCleanup = restoreCleanupPending)
    }

    private fun startCleanup(task: VideoAudioTask, restoreAfterCleanup: Boolean): Job? {
        if (clearing || cleanupJob != null) return null
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                if (restoreAfterCleanup) {
                    restoreSavedTask()
                    if (_task.value?.phase != VideoAudioPhase.CLEANUP_FAILED) {
                        VideoAudioConversionService.dismissNotification(context)
                    }
                } else {
                    discardStored()
                    _task.value = task.copy(phase = VideoAudioPhase.CANCELLED, error = null)
                }
            } catch (_: IOException) {
                _task.value = task.copy(phase = VideoAudioPhase.CLEANUP_FAILED, error = R.string.video_audio_cleanup_failed)
            } finally {
                cleanupJob = null
            }
        }
        cleanupJob = job
        _task.value = task.copy(phase = VideoAudioPhase.CANCELLING, error = null)
        job.start()
        return job
    }

    internal suspend fun awaitDiscard() {
        cleanupJob?.join()
    }

    internal suspend fun clearSavedData(clearLibrary: suspend () -> Unit) = withContext(Dispatchers.Main.immediate) {
        awaitRestored()
        check(!clearing) { "Video conversion reset already in progress" }
        clearing = true
        try {
            withContext(NonCancellable) {
                cleanupJob?.join()
                val task = _task.value
                _task.value = task?.copy(phase = VideoAudioPhase.CANCELLING)
                try {
                    discardStored()
                } catch (error: IOException) {
                    _task.value = task?.copy(
                        phase = VideoAudioPhase.CLEANUP_FAILED, error = R.string.video_audio_cleanup_failed,
                    )
                    throw error
                }
                _task.value = null
            }
            clearLibrary()
        } finally {
            try {
                videoUriPermissions.releaseUnusedImmediately()
            } finally {
                clearing = false
            }
        }
    }

    private suspend fun discardStored() {
        restoreCleanupPending = false
        try {
            val hasUnfinishedTask = request != null || worker != null || saved?.source != null
            withContext(Dispatchers.IO) {
                if (!store.isDiscarded() && (hasUnfinishedTask || store.load()?.source != null)) {
                    store.markDiscarded()
                }
            }
        } finally {
            val preview = request?.source?.snapshot?.file
            request = null
            if (preview != null) withContext(Dispatchers.IO) { preview.delete() }
            worker?.cancelAndJoin()
        }
        clearStored()
        VideoAudioConversionService.dismissNotification(context)
    }

    private suspend fun clearStored() = withContext(NonCancellable) {
        withContext(Dispatchers.IO) {
            store.load()?.let(::releaseSource)
            store.clear()
        videoUriPermissions.setConversionSource(null)
        }
        saved = null
    }

    private fun releaseSource(record: SavedVideoAudioTask) {
        if (record.source == null) return
        val uri = Uri.parse(record.source)
        videoUriPermissions.release(uri, ownedByLegacyTask = record.releaseReadPermission)
    }

    private fun SavedVideoAudioTask.asTask(
        phase: VideoAudioPhase,
        result: GeneratedTrack? = null,
        @StringRes error: Int? = null,
    ) = VideoAudioTask(id, title, durationMs, phase, result = result, error = error)

    private fun encode(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)

    private fun decode(bytes: String): ByteArray = Base64.decode(bytes, Base64.NO_WRAP)
}

@StringRes
internal fun Exception.videoAudioMessage(@StringRes fallback: Int): Int = videoAudioFailure()?.message ?: fallback

private fun Exception.videoAudioFailure(): VideoAudioFailure? = when (this) {
    is SecurityException, is FileNotFoundException -> VideoAudioFailure.READ
    is VideoAudioException -> when (problem) {
        VideoAudioProblem.NOT_VIDEO -> VideoAudioFailure.NOT_VIDEO
        VideoAudioProblem.NO_AUDIO -> VideoAudioFailure.NO_AUDIO
        VideoAudioProblem.UNSUPPORTED_AUDIO -> VideoAudioFailure.UNSUPPORTED_AUDIO
    }
    else -> null
}
