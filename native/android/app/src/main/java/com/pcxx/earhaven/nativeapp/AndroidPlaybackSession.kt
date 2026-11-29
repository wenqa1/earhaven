package com.pcxx.earhaven.nativeapp

import com.pcxx.earhaven.nativeapp.domain.PlaybackSession
import com.pcxx.earhaven.nativeapp.domain.PlaybackState
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Service and controller run in the same process. UI observes the service's immutable snapshots. */
@Singleton
internal class AndroidPlaybackSession @Inject constructor() : PlaybackSession {
    private val snapshots = MutableStateFlow(PlaybackState())
    override val state = snapshots.asStateFlow()

    fun publish(snapshot: PlaybackState) {
        snapshots.value = snapshot
    }

    fun update(transform: (PlaybackState) -> PlaybackState) {
        snapshots.update(transform)
    }
}
