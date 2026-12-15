package com.earhaven.rebuild

import com.earhaven.rebuild.audio.PlaybackPlan
import org.junit.Assert.*
import org.junit.Test

class LocalVideoPolicyTest {
    @Test fun newVideoAndRecreatedSurfaceWaitForExplicitPlay() {
        val initial = PlaybackPlan(initiallyRequested = false)
        initial.prepared(10_000)
        assertFalse(initial.isPlaying)
        assertTrue(initial.play())
        initial.progress(1_920)
        initial.pause()
        val recreated = PlaybackPlan(initiallyRequested = false)
        recreated.prepared(10_000)
        recreated.seek(initial.positionMs)
        assertEquals(1_920L, recreated.positionMs)
        assertFalse(recreated.isPlaying)
        assertTrue(recreated.play())
        assertTrue(recreated.complete())
        assertFalse(recreated.isPlaying)
        assertTrue(recreated.play())
        assertEquals(0L, recreated.positionMs)
    }

    @Test fun existingAudioIntentIsUnchanged() {
        val audio = PlaybackPlan()
        audio.prepared(10_000)
        assertTrue(audio.isPlaying)
        val paused = PlaybackPlan()
        paused.pause()
        paused.prepared(10_000)
        assertFalse(paused.isPlaying)
    }

    @Test fun declaredMp4Only() {
        assertTrue(LocalVideoPolicy.accepts(" VIDEO/MP4 "))
        for (type in listOf(null, "", "video/webm", "video/mp4x", "audio/mp4", "application/octet-stream")) {
            assertFalse(LocalVideoPolicy.accepts(type))
        }
    }

    @Test fun audioOnlyVideoOnlyAndMissingDurationAreRejected() {
        assertNull(LocalVideoPolicy.aspect(1920, 1080, 2000L, video = false, audio = true))
        assertNull(LocalVideoPolicy.aspect(1920, 1080, 2000L, video = true, audio = false))
        assertNull(LocalVideoPolicy.aspect(1920, 1080, 0L, video = true, audio = true))
    }

    @Test fun preservePortraitAndLandscapeWithoutStretching() {
        assertEquals(16f / 9f, LocalVideoPolicy.aspect(1920, 1080, 3000, true, true)!!, .0001f)
        assertEquals(9f / 16f, LocalVideoPolicy.aspect(1080, 1920, 3000, true, true)!!, .0001f)
        assertNull(LocalVideoPolicy.aspect(0, 720, 3000, true, true))
        assertNull(LocalVideoPolicy.aspect(1, 2160, 3000, true, true))
    }

    @Test fun restoredSurfaceDoesNotSeekPastDuration() {
        assertEquals(0L, LocalVideoPolicy.resumeAt(-1, 5000))
        assertEquals(1684L, LocalVideoPolicy.resumeAt(1684, 5000))
        assertEquals(5000L, LocalVideoPolicy.resumeAt(9000, 5000))
        assertEquals(0L, LocalVideoPolicy.resumeAt(9000, 0))
    }
}
