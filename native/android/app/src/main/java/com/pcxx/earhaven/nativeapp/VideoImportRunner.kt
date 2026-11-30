package com.pcxx.earhaven.nativeapp

import android.app.Application
import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.pcxx.earhaven.nativeapp.domain.ImportJob
import com.pcxx.earhaven.nativeapp.domain.ImportJobRepository
import com.pcxx.earhaven.nativeapp.domain.ImportOutcome
import com.pcxx.earhaven.nativeapp.domain.ImportStage
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface VideoImportDependencies {
    fun videoImportRunner(): VideoImportRunner
    fun libraryStore(): LibraryStore
}

@Singleton
internal class VideoImportRunner @Inject constructor(
    application: Application,
    private val jobs: ImportJobRepository,
    private val store: LibraryStore,
) {
    private val applicationContext = application.applicationContext
    private val resolver = application.contentResolver
    private val manager get() = WorkManager.getInstance(applicationContext)
    private val lock = Mutex()
    private val workers = mutableMapOf<String, AtomicBoolean>()
    private val revisions = MutableStateFlow(0L)
    val changes = revisions.asStateFlow()

    fun files(id: String) = store.videoWorkFiles(id)

    suspend fun enqueue(source: Uri, name: String): ImportOutcome? = lock.withLock {
        if (source.scheme != ContentResolver.SCHEME_CONTENT) return@withLock ImportOutcome.PermissionDenied
        for (job in jobs.list()) {
            val request = VideoImportRequest.read(files(job.id)) ?: continue
            if (request.source != source) continue
            when {
                job.id in workers || job.stage in runningVideoJobStages || job.stage == ImportStage.CONFIRMING ||
                    job.stage == ImportStage.DONE && request.trashOriginal -> return@withLock ImportOutcome.Duplicate
                job.stage == ImportStage.FAILED -> {
                    jobs.save(job.copy(stage = ImportStage.CANCELED))
                    cleanFinished(job.id, request)
                }
                job.stage in finishedVideoJobStages -> cleanFinished(job.id, request)
            }
        }
        val id = UUID.randomUUID().toString()
        val workspace = files(id)
        val ownsRead = acquireReadAccess(source)
        try {
            VideoImportRequest(source, ownsRead).save(workspace)
            withContext(NonCancellable) { jobs.save(ImportJob(id, name, createdAt = System.currentTimeMillis())) }
        } catch (exception: Exception) {
            if (ownsRead) releaseReadAccess(source)
            workspace.directory.deleteRecursively()
            throw exception
        }
        changed()
        schedule(id)
        null
    }

    suspend fun resume() = lock.withLock {
        for (job in jobs.list()) {
            val request = VideoImportRequest.read(files(job.id))
            when {
                job.stage in finishedVideoJobStages && job.id !in workers -> runCatching { cleanFinished(job.id, request) }
                job.stage in runningVideoJobStages ||
                    (job.stage == ImportStage.CONFIRMING && request?.cover != null) -> schedule(job.id)
            }
        }
    }

    suspend fun cancel(id: String) = lock.withLock {
        val job = jobs.get(id) ?: return@withLock
        val request = VideoImportRequest.read(files(id))
        if (job.stage in finishedVideoJobStages || job.stage == ImportStage.CONFIRMING && request?.cover != null) {
            return@withLock
        }
        jobs.save(job.copy(stage = ImportStage.CANCELED))
        changed()
        val running = workers[id]
        if (running != null) {
            running.set(true)
        } else {
            manager.cancelUniqueWork(workName(id))
            cleanFinished(id, request)
        }
    }

    suspend fun retry(id: String) = lock.withLock {
        val job = jobs.get(id) ?: return@withLock
        val workspace = files(id)
        val request = VideoImportRequest.read(workspace) ?: return@withLock
        if (job.stage != ImportStage.FAILED || !request.canRetry(workspace)) return@withLock
        jobs.save(job.copy(stage = if (request.cover == null) ImportStage.QUEUED else ImportStage.CONFIRMING, progress = 0.0))
        changed()
        schedule(id, ExistingWorkPolicy.APPEND_OR_REPLACE)
    }

    suspend fun setCover(id: String, uri: Uri) = lock.withLock {
        val job = jobs.get(id) ?: return@withLock
        val request = VideoImportRequest.read(files(id)) ?: return@withLock
        if (job.stage != ImportStage.CONFIRMING || request.cover != null) return@withLock
        store.stageVideoCover(uri, id)
        changed()
    }

    suspend fun confirm(id: String, cover: VideoCoverSelection, trashOriginal: Boolean) = lock.withLock {
        val job = jobs.get(id) ?: return@withLock
        val workspace = files(id)
        val request = VideoImportRequest.read(workspace) ?: return@withLock
        if (job.stage != ImportStage.CONFIRMING || request.cover != null) return@withLock
        if (cover == VideoCoverSelection.Custom && !workspace.customCover.isFile) return@withLock
        if (cover is VideoCoverSelection.Frame && cover.positionMs !in job.candidateFramePositionsMs) return@withLock
        request.copy(cover = cover, trashOriginal = trashOriginal).save(workspace)
        changed()
        schedule(id, ExistingWorkPolicy.APPEND_OR_REPLACE)
    }

    suspend fun loadJobs(): List<Pair<ImportJob, VideoImportRequest?>> = lock.withLock {
        jobs.list().sortedByDescending(ImportJob::createdAt).map { it to VideoImportRequest.read(files(it.id)) }
    }

    suspend fun start(id: String): VideoImportWork? = lock.withLock {
        val job = jobs.get(id) ?: return@withLock null
        if (job.stage in finishedVideoJobStages || job.stage == ImportStage.FAILED) return@withLock null
        val request = VideoImportRequest.read(files(id))
        if (request == null) {
            jobs.save(job.copy(stage = ImportStage.FAILED))
            changed()
            return@withLock null
        }
        if (job.stage == ImportStage.CONFIRMING && request.cover == null) return@withLock null
        if (id in workers) return@withLock null
        val cancellation = AtomicBoolean()
        workers[id] = cancellation
        VideoImportWork(job, request, cancellation)
    }

    suspend fun stop(id: String) = lock.withLock {
        workers.remove(id)
        val job = jobs.get(id)
        if (job?.stage in finishedVideoJobStages) runCatching { cleanFinished(id, VideoImportRequest.read(files(id))) }
    }

    suspend fun update(id: String, stage: ImportStage, progress: Double) = lock.withLock {
        val job = jobs.get(id)?.takeUnless { it.stage in finishedVideoJobStages } ?: return@withLock
        jobs.save(job.copy(stage = stage, progress = progress.coerceIn(0.0, 1.0)))
        changed()
    }

    suspend fun ready(id: String, positions: List<Long>) = lock.withLock {
        val job = jobs.get(id)?.takeUnless { it.stage in finishedVideoJobStages } ?: return@withLock
        jobs.save(job.copy(stage = ImportStage.CONFIRMING, progress = 1.0, candidateFramePositionsMs = positions))
        changed()
    }

    suspend fun conclude(id: String, outcome: ImportOutcome) = lock.withLock {
        val job = jobs.get(id)?.takeUnless { it.stage in finishedVideoJobStages } ?: return@withLock
        val workspace = files(id)
        val request = VideoImportRequest.read(workspace) ?: return@withLock
        request.copy(outcome = outcome, trashOriginal = request.trashOriginal && outcome != ImportOutcome.Duplicate)
            .save(workspace)
        val stage = if (outcome.failed) ImportStage.FAILED else ImportStage.DONE
        jobs.save(job.copy(stage = stage, progress = if (outcome.failed) job.progress else 1.0))
        changed()
    }

    suspend fun finishTrash(id: String) = lock.withLock {
        val workspace = files(id)
        val request = VideoImportRequest.read(workspace) ?: return@withLock
        if (jobs.get(id)?.stage != ImportStage.DONE || !request.trashOriginal) return@withLock
        forgetSource(workspace, request)
        changed()
    }

    private fun schedule(id: String, policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP) {
        val work = OneTimeWorkRequestBuilder<VideoImportWorker>()
            .setInputData(workDataOf(VideoImportWorker.JobId to id))
            .build()
        manager.enqueueUniqueWork(workName(id), policy, work)
    }

    private fun workName(id: String) = "video-import-$id"

    private fun cleanFinished(id: String, request: VideoImportRequest?) {
        val workspace = files(id)
        workspace.directory.listFiles()?.filterNot { it.name.startsWith("request.json") }?.forEach { it.delete() }
        if (request != null && request.source != null &&
            (!request.trashOriginal || request.outcome?.failed != false || request.outcome == ImportOutcome.Duplicate)
        ) forgetSource(workspace, request)
    }

    private fun forgetSource(workspace: VideoImportFiles, request: VideoImportRequest) {
        if (request.ownsReadGrant) request.source?.let(::releaseReadAccess)
        request.copy(source = null, ownsReadGrant = false, trashOriginal = false).save(workspace)
    }

    private fun changed() {
        revisions.value += 1
    }

    private fun acquireReadAccess(uri: Uri): Boolean {
        if (resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }) return false
        return try {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            true
        } catch (_: SecurityException) {
            false
        }
    }

    private fun releaseReadAccess(uri: Uri) {
        runCatching { resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }
}

internal data class VideoImportWork(
    val job: ImportJob,
    val request: VideoImportRequest,
    val cancellation: AtomicBoolean,
)

private val finishedVideoJobStages = setOf(ImportStage.DONE, ImportStage.CANCELED)
private val runningVideoJobStages = setOf(ImportStage.QUEUED, ImportStage.PROBING, ImportStage.EXTRACTING, ImportStage.COVERING)
