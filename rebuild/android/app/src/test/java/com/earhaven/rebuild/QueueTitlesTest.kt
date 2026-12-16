package com.earhaven.rebuild

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueTitlesTest {
    private val current = LocalTrackId.create()
    private val next = LocalTrackId.create()

    @Test fun fallbackDropsOnlyKnownAudioExtensionsAndDoesNotRepeatTheName() {
        for ((filename, expected) in listOf(
            "Night Rain.wav" to "Night Rain", "Blue.hour.WaV" to "Blue.hour",
            "松風.FLAC" to "松風", ".wav" to ".wav", "Live.mp4" to "Live.mp4",
            "unknown.xyz" to "unknown.xyz", "Track" to "Track",
        )) {
            val titles = QueueTitles(mapOf(current to audioDisplayTitle(filename, null)))
            assertEquals(expected, titles.title(current))
            assertNull(titles.detail(current, filename))
        }
    }

    @Test fun taggedTitleWinsAndOnlyDistinctOriginalIsSecondary() {
        val file = "Field-07.wav"
        val tags = LocalTrackTags.fromEmbedded("夜雨", "Studio", null)
        val titles = QueueTitles(mapOf(current to audioDisplayTitle(file, tags)))
        assertEquals("夜雨", titles.title(current))
        assertEquals(file, titles.detail(current, file))
        assertTrue(LibrarySearch("夜雨 Field-07.wav").matches(file, tags))
        for (same in listOf("Field-07", file, null)) {
            val metadata = LocalTrackTags.fromEmbedded(same, "Studio", null)
            val matching = QueueTitles(mapOf(current to audioDisplayTitle(file, metadata)))
            assertEquals(same ?: "Field-07", matching.title(current))
            assertNull(matching.detail(current, file))
        }
    }

    @Test fun duplicateNamesKeepDistinctFilesUntilTheOtherTrackLeaves() {
        val titles = QueueTitles(mapOf(current to "Rain", next to "Rain"))
        assertEquals("Rain.wav", titles.detail(current, "Rain.wav"))
        assertEquals("Rain.flac", titles.detail(next, "Rain.flac"))
        val remaining = QueueTitles(mapOf(next to "Rain"))
        assertNull(remaining.detail(next, "Rain.flac"))
    }

    @Test fun sharedTaggedNamesNeverBecomeQueueKeys() {
        val other = LocalTrackId.create()
        val titles = QueueTitles(mapOf(current to "Intro", next to "Rain", other to "Rain"))
        val queue = requireNotNull(PlaybackQueue.from(listOf(current, next, other), current))
        assertEquals(titles.title(next), titles.title(other))
        assertEquals("a.wav", titles.detail(next, "a.wav"))
        assertEquals("b.wav", titles.detail(other, "b.wav"))
        val moved = queue.moveUpcoming(other, -1)
        assertEquals(listOf(other, next), moved.upcoming)
        assertEquals(listOf(next), moved.removeUpcoming(other).upcoming)
        assertEquals(current, moved.current)
        assertEquals(listOf(next, other), queue.upcoming)
    }
}
