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
)

enum class PlaybackStatus { IDLE, BUFFERING, PLAYING, PAUSED, ENDED, ERROR }

sealed interface SleepTimerState {
    data object Off : SleepTimerState
    data class Countdown(val remainingMs: Long) : SleepTimerState
    data object EndOfCurrent : SleepTimerState
    data object EndOfQueue : SleepTimerState
}
