package com.pcxx.earhaven.nativeapp.features

import android.net.Uri
import androidx.activity.result.IntentSenderRequest
import com.pcxx.earhaven.nativeapp.domain.AudioItem
import com.pcxx.earhaven.nativeapp.domain.ImportJob
import com.pcxx.earhaven.nativeapp.domain.ImportOutcome
import com.pcxx.earhaven.nativeapp.domain.ImportReport
import com.pcxx.earhaven.nativeapp.domain.PlaybackMode
import com.pcxx.earhaven.nativeapp.domain.PlaybackSession
import kotlinx.coroutines.flow.StateFlow

interface PlayerPresentation : PlaybackSession {
    val tracks: List<AudioItem>
    val notice: String?
    val importReport: ImportReport?
    val busy: Boolean
    val isImporting: Boolean
    val videoImports: StateFlow<List<VideoImportEntry>>
    val sourceTrashRequest: StateFlow<VideoTrashRequest?>

    fun importFiles(uris: List<Uri>)
    fun cancelVideo(id: String)
    fun retryVideo(id: String)
    fun setVideoCover(id: String, uri: Uri)
    fun confirmVideo(id: String, choice: VideoCoverChoice, trashOriginal: Boolean)
    fun finishSourceTrash(id: String, success: Boolean)
    fun clearImportReport()
    fun retryLibraryRefresh()
    fun play(id: String)
    fun playFromQueue(id: String)
    fun moveQueueItemNext(id: String)
    fun toggle()
    fun setPlaybackMode(mode: PlaybackMode)
    fun startSleepTimer(minutes: Int)
    fun sleepAfterCurrent()
    fun sleepAfterQueue()
    fun cancelSleepTimer()
    fun seek(ms: Long)
    fun next()
    fun previous()
    fun clearNotice()
}

data class VideoImportEntry(
    val job: ImportJob,
    val frames: List<VideoFrameCandidate> = emptyList(),
    val automaticFrameMs: Long? = null,
    val customCoverPath: String? = null,
    val customCoverVersion: Long = 0L,
    val outcome: ImportOutcome? = null,
    val canRetry: Boolean = false,
    val canTrashOriginal: Boolean = false,
    val isSaving: Boolean = false,
    val isUpdatingCover: Boolean = false,
)

data class VideoFrameCandidate(val positionMs: Long, val artworkPath: String)

data class VideoTrashRequest(val id: String, val request: IntentSenderRequest)

sealed interface VideoCoverChoice {
    data object Auto : VideoCoverChoice
    data object Custom : VideoCoverChoice
    data class Frame(val positionMs: Long) : VideoCoverChoice
}
