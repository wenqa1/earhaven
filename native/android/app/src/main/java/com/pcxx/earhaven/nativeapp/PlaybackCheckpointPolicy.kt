package com.pcxx.earhaven.nativeapp

import android.os.Handler
import android.util.Log
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class CheckpointPlaybackState { WAITING, READY, ENDED, FAILED }

internal fun playbackCheckpoint(
    identity: PlaybackIdentity,
    positionMs: Long,
    durationMs: Long,
    queueIds: List<String>,
    state: CheckpointPlaybackState,
): PlaybackCheckpoint? {
    if (identity.audioId !in queueIds) return null
    return when (state) {
        CheckpointPlaybackState.WAITING, CheckpointPlaybackState.FAILED -> null
        CheckpointPlaybackState.READY, CheckpointPlaybackState.ENDED -> PlaybackCheckpoint(
            audioId = identity.audioId,
            positionMs = if (state == CheckpointPlaybackState.ENDED) 0L else positionMs,
            durationMs = durationMs,
            queueIds = queueIds,
            locationId = identity.locationId,
        )
    }
}

// Retain submission order across service instances, including the last checkpoint at shutdown.
private val playbackCheckpointWrites = Executors.newSingleThreadExecutor()
private val checkpointSaveFailure = MutableStateFlow(false)
internal val playbackCheckpointSaveFailed = checkpointSaveFailure.asStateFlow()

internal fun awaitPlaybackCheckpointWrites() {
    playbackCheckpointWrites.submit {}.get()
}

internal class ServicePlaybackCheckpoints(private val store: LibraryStore, private val handler: Handler) {
    private var latest: PlaybackCheckpoint? = null
    private var revision = 0L
    private var closed = false
    private val retry = Runnable { latest?.let { enqueue(it, retrying = true) } }
    // Only the checkpoint executor reads or writes these values.
    private var savedCurrent: PlaybackCheckpoint? = null
    private var savedQueue: List<String>? = null

    fun save(checkpoint: PlaybackCheckpoint?) {
        if (checkpoint == null) return
        latest = checkpoint
        enqueue(checkpoint)
    }

    fun close(checkpoint: PlaybackCheckpoint?) {
        closed = true
        handler.removeCallbacks(retry)
        val finalCheckpoint = checkpoint ?: latest ?: return
        enqueue(finalCheckpoint)
    }

    private fun enqueue(checkpoint: PlaybackCheckpoint, retrying: Boolean = false) {
        handler.removeCallbacks(retry)
        val writeRevision = ++revision
        val finalWrite = closed
        playbackCheckpointWrites.execute {
            // A terminal attempt stays on the writer so the next session reads after both tries.
            repeat(if (finalWrite) 2 else 1) {
                try {
                    write(checkpoint)
                    return@execute
                } catch (_: Exception) {
                    Log.w("EarHaven", "Unable to save playback progress")
                }
            }
            if (finalWrite) {
                checkpointSaveFailure.value = true
            } else {
                handler.post {
                    if (closed || writeRevision != revision) return@post
                    if (retrying) checkpointSaveFailure.value = true
                    else handler.postDelayed(retry, 250L)
                }
            }
        }
    }

    private fun write(checkpoint: PlaybackCheckpoint) {
        if (checkpoint == savedCurrent) {
            checkpointSaveFailure.value = false
            return
        }
        val queueToSave = checkpoint.queueIds.takeUnless { it == savedQueue }
        if (store.save(checkpoint.copy(queueIds = queueToSave))) {
            savedCurrent = checkpoint
            savedQueue = checkpoint.queueIds
            checkpointSaveFailure.value = false
        }
    }
}
