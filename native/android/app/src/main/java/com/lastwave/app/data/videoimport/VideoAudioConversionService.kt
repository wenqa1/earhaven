package com.lastwave.app.data.videoimport

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import com.lastwave.app.MainShellActivity
import com.lastwave.app.R
import com.lastwave.app.util.AppLocaleManager
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@AndroidEntryPoint
internal class VideoAudioConversionService : Service() {
    @Inject lateinit var conversion: VideoAudioConversion

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var wakeLock: PowerManager.WakeLock? = null
    private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (running) return START_NOT_STICKY
        val id = intent?.getStringExtra(EXTRA_TASK_ID)
        val task = conversion.task.value?.takeIf { it.id == id && it.phase == VideoAudioPhase.PREPARING }
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        val strings = AppLocaleManager.wrap(this)
        manager.createNotificationChannel(NotificationChannel(
            CHANNEL_ID, strings.getString(R.string.video_audio_title), NotificationManager.IMPORTANCE_LOW,
        ))
        try {
            // The compat mask for Android 14 drops the mediaProcessing type added in Android 15.
            startForeground(
                NOTIFICATION_ID, notification(task),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
                } else {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                },
            )
        } catch (error: RuntimeException) {
            Log.w("VideoAudioConversion", "Foreground service start failed (${error.javaClass.simpleName})")
            id?.let(conversion::startFailed)
            stopSelf()
            return START_NOT_STICKY
        }

        if (task == null) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val powerManager = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:VideoAudioConversion")
            .apply { acquire(WAKE_TIMEOUT_MS) }
        val job = conversion.run(task.id, scope)
        if (job == null) {
            releaseWakeLock()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        running = true
        scope.launch {
            val progress = launch {
                conversion.task.collect { updated ->
                    if (updated?.id == task.id && updated.phase.running) {
                        manager.notify(NOTIFICATION_ID, notification(updated))
                        delay(350L)
                    }
                }
            }
            job.join()
            conversion.awaitDiscard()
            progress.cancel()
            releaseWakeLock()
            stopForeground(STOP_FOREGROUND_REMOVE)
            conversion.task.value?.takeIf {
                it.id == task.id && (it.phase == VideoAudioPhase.COMPLETE ||
                    it.phase == VideoAudioPhase.FAILED || it.phase == VideoAudioPhase.INTERRUPTED ||
                    it.phase == VideoAudioPhase.CLEANUP_FAILED)
            }?.let { manager.notify(NOTIFICATION_ID, notification(it)) }
            running = false
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        val task = conversion.task.value
        scope.cancel()
        releaseWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (task != null && task.phase.running && task.phase != VideoAudioPhase.CANCELLING) {
            val manager = getSystemService(NotificationManager::class.java)
            manager?.notify(NOTIFICATION_ID, notification(task.copy(phase = VideoAudioPhase.INTERRUPTED)))
        }
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        releaseWakeLock()
        super.onDestroy()
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    private fun notification(task: VideoAudioTask?): Notification {
        val strings = AppLocaleManager.wrap(this)
        val pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainShellActivity::class.java).setAction(ACTION_VIEW_CONVERSION), pendingFlags)
        val phase = task?.phase ?: VideoAudioPhase.PREPARING
        val determinate = phase == VideoAudioPhase.CONVERTING && (task?.durationMs ?: 0L) > 0L
        val text = when (phase) {
            VideoAudioPhase.PREPARING -> strings.getString(R.string.video_audio_preparing)
            VideoAudioPhase.CONVERTING -> if (determinate) strings.getString(R.string.video_audio_progress, task?.progress ?: 0)
                else strings.getString(R.string.video_audio_converting)
            VideoAudioPhase.CANCELLING -> strings.getString(R.string.video_audio_cancelling)
            VideoAudioPhase.SAVING -> strings.getString(R.string.video_audio_saving)
            VideoAudioPhase.INTERRUPTED -> strings.getString(task?.error ?: R.string.video_audio_interrupted)
            VideoAudioPhase.CLEANUP_FAILED -> strings.getString(R.string.video_audio_cleanup_failed)
            VideoAudioPhase.COMPLETE -> strings.getString(R.string.video_audio_saved)
            VideoAudioPhase.CANCELLED -> strings.getString(R.string.video_audio_cancelled)
            VideoAudioPhase.FAILED -> strings.getString(task?.error ?: R.string.video_audio_convert_failed)
        }
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(strings.getString(R.string.video_audio_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setOngoing(phase.running)
            .setAutoCancel(!phase.running)
            .setShowWhen(false)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (phase.running) {
            builder.setProgress(100, task?.progress ?: 0, !determinate)
        }
        if (task != null && (phase == VideoAudioPhase.PREPARING || phase == VideoAudioPhase.CONVERTING)) {
            val cancel = PendingIntent.getBroadcast(this, 0,
                Intent(this, VideoAudioCancelReceiver::class.java)
                    .setData(android.net.Uri.fromParts("earhaven-video-task", task.id, null)),
                PendingIntent.FLAG_IMMUTABLE)
            builder.addAction(android.R.drawable.ic_menu_close_clear_cancel,
                strings.getString(android.R.string.cancel), cancel)
        }
        return builder.build()
    }

    companion object {
        const val ACTION_VIEW_CONVERSION = "com.lastwave.app.action.VIEW_VIDEO_AUDIO_CONVERSION"
        const val EXTRA_TASK_ID = "com.lastwave.app.extra.VIDEO_AUDIO_TASK_ID"
        private const val CHANNEL_ID = "video_audio_conversion"
        private const val NOTIFICATION_ID = 31031
        private const val WAKE_TIMEOUT_MS = 6 * 60 * 60 * 1_000L

        fun dismissNotification(context: Context) {
            context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        }
    }
}

@AndroidEntryPoint
internal class VideoAudioCancelReceiver : BroadcastReceiver() {
    @Inject lateinit var conversion: VideoAudioConversion

    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.data?.schemeSpecificPart ?: return
        conversion.cancel(id)
    }
}
