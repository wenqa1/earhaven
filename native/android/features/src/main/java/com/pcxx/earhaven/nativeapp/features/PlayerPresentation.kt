package com.pcxx.earhaven.nativeapp.features

import android.net.Uri
import com.pcxx.earhaven.nativeapp.domain.AudioItem
import com.pcxx.earhaven.nativeapp.domain.ImportReport
import com.pcxx.earhaven.nativeapp.domain.PlaybackMode
import com.pcxx.earhaven.nativeapp.domain.PlaybackSession

interface PlayerPresentation : PlaybackSession {
    val tracks: List<AudioItem>
    val notice: String?
    val importReport: ImportReport?
    val busy: Boolean
    val isImporting: Boolean

    fun importFiles(uris: List<Uri>)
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
