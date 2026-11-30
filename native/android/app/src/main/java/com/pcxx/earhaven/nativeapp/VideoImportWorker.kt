package com.pcxx.earhaven.nativeapp

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.pcxx.earhaven.nativeapp.domain.ImportOutcome
import com.pcxx.earhaven.nativeapp.domain.ImportStage
import dagger.hilt.EntryPoints
import java.io.InterruptedIOException
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class VideoImportWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val dependencies = EntryPoints.get(applicationContext, VideoImportDependencies::class.java)

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val id = inputData.getString(JobId) ?: return@withContext Result.failure()
        if (runCatching { UUID.fromString(id).toString() }.getOrNull() != id) return@withContext Result.failure()
        val runner = dependencies.videoImportRunner()
        val work = runner.start(id) ?: return@withContext Result.success()
        val execution = coroutineContext.job
        val cancelled = { work.cancellation.get() || !execution.isActive || isStopped }
        val notifications = applicationContext.getSystemService(NotificationManager::class.java)
        val notificationId = NotificationOffset + (id.hashCode() and 0x3fffffff)
        try {
            checkImportCancelled(cancelled)
            notifications.createNotificationChannel(NotificationChannel(
                NotificationChannelId, applicationContext.getString(R.string.video_import_channel),
                NotificationManager.IMPORTANCE_LOW,
            ))
            val type = if (Build.VERSION.SDK_INT >= 35) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            }
            try {
                setForeground(ForegroundInfo(notificationId, notification(work.job.stage, work.job.progress), type))
            } catch (_: IllegalStateException) {
                // Android can deny foreground startup after the user has left the app.
                // A regular WorkManager run can still finish short work or be restarted from disk.
            }
            val store = dependencies.libraryStore()
            val choice = work.request.cover
            if (choice != null) {
                val outcome = store.saveVideo(work.job.id, work.job.displayName, choice,
                    work.job.candidateFramePositionsMs, cancelled)
                runner.conclude(id, outcome)
            } else {
                runner.update(id, ImportStage.PROBING, 0.03)
                store.stageVideoInput(work.request.source, id, cancelled)
                // The platform extractor reports synchronously. Forward the latest progress without blocking it on Room.
                val progress = MutableStateFlow(ImportStage.PROBING to 0.03)
                val prepared = coroutineScope {
                    val publisher = launchProgress(progress, runner, id, notificationId, notifications)
                    try {
                        store.prepareVideo(id, cancelled) { stage, ratio -> progress.value = stage to ratio }
                    } finally {
                        publisher.cancel()
                        publisher.join()
                    }
                }
                runner.ready(id, prepared.candidateFramePositionsMs)
            }
            Result.success()
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: InterruptedIOException) {
            if (work.cancellation.get()) Result.success() else Result.retry()
        } catch (failure: VideoImportException) {
            runner.conclude(id, failure.outcome)
            Result.success()
        } catch (failure: ImportFileException) {
            runner.conclude(id, failure.outcome)
            Result.success()
        } catch (_: SecurityException) {
            runner.conclude(id, ImportOutcome.PermissionDenied)
            Result.success()
        } catch (_: Exception) {
            runner.conclude(id, if (work.request.cover == null) ImportOutcome.ReadFailed else ImportOutcome.SaveFailed)
            Result.success()
        } finally {
            withContext(NonCancellable) {
                notifications.cancel(notificationId)
                runner.stop(id)
            }
        }
    }

    private fun CoroutineScope.launchProgress(
        progress: StateFlow<Pair<ImportStage, Double>>,
        runner: VideoImportRunner,
        id: String,
        notificationId: Int,
        notifications: NotificationManager,
    ) = launch {
        var savedStage: ImportStage? = null
        var savedProgress = 0.0
        progress.collect { (stage, ratio) ->
            if (stage != savedStage || ratio >= savedProgress + 0.02) {
                runner.update(id, stage, ratio)
                if (notifications.areNotificationsEnabled()) notifications.notify(notificationId, notification(stage, ratio))
                savedStage = stage
                savedProgress = ratio
            }
        }
    }

    private fun notification(stage: ImportStage, progress: Double): Notification {
        val detail = when (stage) {
            ImportStage.EXTRACTING -> R.string.video_import_extracting
            ImportStage.COVERING -> R.string.video_import_covering
            ImportStage.CONFIRMING -> R.string.video_import_saving
            else -> R.string.video_import_probing
        }
        return Notification.Builder(applicationContext, NotificationChannelId)
            .setSmallIcon(android.R.drawable.ic_menu_save)
            .setContentTitle(applicationContext.getString(R.string.video_import_channel))
            .setContentText(applicationContext.getString(detail))
            .setContentIntent(PendingIntent.getActivity(
                applicationContext, 0, Intent(applicationContext, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ))
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(100, (progress * 100).roundToInt().coerceIn(0, 100), false)
            .build()
    }

    companion object {
        const val JobId = "jobId"
        private const val NotificationChannelId = "video_import"
        private const val NotificationOffset = 2000
    }
}
