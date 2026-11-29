package com.pcxx.earhaven.nativeapp.features

import android.net.Uri
import com.pcxx.earhaven.nativeapp.domain.AudioItem
import com.pcxx.earhaven.nativeapp.domain.ImportReport

interface PlayerPresentation {
    val tracks: List<AudioItem>
    val current: AudioItem?
    val playing: Boolean
    val positionMs: Long
    val durationMs: Long
    val notice: String?
    val sleepTimerRemainingMs: Long
    val importReport: ImportReport?
    val busy: Boolean
    val isPreparing: Boolean
    val isImporting: Boolean
    val playbackQueue: List<AudioItem>
    val queueCurrentId: String?
    val canEditQueue: Boolean

    fun importFiles(uris: List<Uri>)
    fun clearImportReport()
    fun retryLibraryRefresh()
    fun play(id: String)
    fun playFromQueue(id: String)
    fun moveQueueItemNext(id: String)
    fun toggle()
    fun startSleepTimer(minutes: Int)
    fun cancelSleepTimer()
    fun seek(ms: Long)
    fun next()
    fun previous()
    fun clearNotice()
}
