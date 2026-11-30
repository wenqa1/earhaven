package com.pcxx.earhaven.nativeapp.domain

import kotlinx.coroutines.flow.StateFlow

interface PlaybackSession {
    val state: StateFlow<PlaybackState>
}

data class PlaybackState(
    val queue: List<AudioItem> = emptyList(),
    val current: AudioItem? = null,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val status: PlaybackStatus = PlaybackStatus.IDLE,
    val sleepTimer: SleepTimerState = SleepTimerState.Off,
    val sessionId: String? = null,
    val locationId: String? = null,
    val mode: PlaybackMode = PlaybackMode.SINGLE,
    val playWhenReady: Boolean = false,
    val canEditQueue: Boolean = false,
    val canSeek: Boolean = false,
    val notice: String? = null,
) {
    val playing: Boolean get() = status == PlaybackStatus.PLAYING
    val preparing: Boolean get() = status == PlaybackStatus.BUFFERING
    val timerRemainingMs: Long get() = (sleepTimer as? SleepTimerState.Countdown)?.remainingMs ?: 0L
}

enum class PlaybackMode { SINGLE, CONTINUOUS, REPEAT_ONE }

enum class PlaybackStatus { IDLE, BUFFERING, PLAYING, PAUSED, ENDED, ERROR }

sealed interface SleepTimerState {
    data object Off : SleepTimerState
    data class Countdown(val remainingMs: Long, val minutes: Int? = null) : SleepTimerState
    data object EndOfCurrent : SleepTimerState
    data object EndOfQueue : SleepTimerState
}
