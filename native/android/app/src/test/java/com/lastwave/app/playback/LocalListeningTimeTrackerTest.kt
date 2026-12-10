package com.lastwave.app.playback

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class LocalListeningTimeTrackerTest {
    @Test
    fun countsOnlyIntervalsWithAdvancingPlayback() {
        val tracker = LocalListeningTimeTracker()
        tracker.sample("track", positionMs = 0L, isPlaying = true, elapsedRealtimeMs = 0L)
        tracker.sample("track", positionMs = 500L, isPlaying = true, elapsedRealtimeMs = 500L)
        tracker.sample("track", positionMs = 500L, isPlaying = false, elapsedRealtimeMs = 1_000L)
        tracker.sample("track", positionMs = 700L, isPlaying = true, elapsedRealtimeMs = 1_500L)
        tracker.sample("track", positionMs = 900L, isPlaying = true, elapsedRealtimeMs = 2_000L)

        assertThat(tracker.finish("track")).isEqualTo(LocalListeningTime(listenedMs = 1_000L, mediaAdvancedMs = 700L))
    }

    @Test
    fun seekingDoesNotAddTheJumpedPositionToListeningTime() {
        val tracker = LocalListeningTimeTracker()
        tracker.sample("track", positionMs = 100L, isPlaying = true, elapsedRealtimeMs = 0L)
        tracker.sample("track", positionMs = 10_100L, isPlaying = true, elapsedRealtimeMs = 500L)
        tracker.sample("track", positionMs = 10_600L, isPlaying = true, elapsedRealtimeMs = 1_000L)

        assertThat(tracker.finish("track")).isEqualTo(LocalListeningTime(listenedMs = 500L, mediaAdvancedMs = 500L))
    }

    @Test
    fun shortForwardSeekDoesNotCountAsListeningEvenWithinJitterTolerance() {
        val tracker = LocalListeningTimeTracker()
        tracker.sample("track", positionMs = 0L, isPlaying = true, elapsedRealtimeMs = 0L)
        tracker.sample("track", positionMs = 650L, isPlaying = true, elapsedRealtimeMs = 500L, discontinuity = true)
        tracker.sample("track", positionMs = 1_000L, isPlaying = true, elapsedRealtimeMs = 850L)

        assertThat(tracker.finish("track")).isEqualTo(LocalListeningTime(350L, 350L))
    }

    @Test
    fun reachingTheEndAfterASeekDoesNotCoverTheTrack() {
        assertThat(LocalListeningTime(1_000L, 1_000L).coversTrack(30_000L)).isFalse()
        assertThat(LocalListeningTime(15_000L, 29_100L).coversTrack(30_000L)).isTrue()
    }

    @Test
    fun stalledSamplesDoNotAccumulateAnUnboundedGap() {
        val tracker = LocalListeningTimeTracker()
        tracker.sample("track", positionMs = 0L, isPlaying = true, elapsedRealtimeMs = 0L)
        tracker.sample("track", positionMs = 10_000L, isPlaying = true, elapsedRealtimeMs = 30_000L)
        tracker.sample("track", positionMs = 10_500L, isPlaying = true, elapsedRealtimeMs = 30_500L)

        assertThat(tracker.finish("track")).isEqualTo(LocalListeningTime(listenedMs = 500L, mediaAdvancedMs = 500L))
    }

    @Test
    fun finishingAnotherTrackDiscardsThePendingSample() {
        val tracker = LocalListeningTimeTracker()
        tracker.sample("first", positionMs = 0L, isPlaying = true, elapsedRealtimeMs = 0L)
        tracker.sample("first", positionMs = 500L, isPlaying = true, elapsedRealtimeMs = 500L)

        assertThat(tracker.finish("second")).isEqualTo(LocalListeningTime())
        assertThat(tracker.finish("first")).isEqualTo(LocalListeningTime())
    }

    @Test
    fun fastPlaybackUsesMediaProgressForCompletionAndWallTimeForListening() {
        val tracker = LocalListeningTimeTracker()
        tracker.sample("track", positionMs = 0L, isPlaying = true, elapsedRealtimeMs = 0L, playbackSpeed = 2f)
        tracker.sample("track", positionMs = 1_000L, isPlaying = true, elapsedRealtimeMs = 500L, playbackSpeed = 2f)

        assertThat(tracker.finish("track")).isEqualTo(
            LocalListeningTime(listenedMs = 500L, mediaAdvancedMs = 1_000L),
        )
    }
}
