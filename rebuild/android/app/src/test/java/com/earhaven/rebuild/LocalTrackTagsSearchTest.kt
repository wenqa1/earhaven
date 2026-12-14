package com.earhaven.rebuild

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalTrackTagsSearchTest {
    @Test fun termsCanMatchAcrossRealTagFieldsAndFileName() {
        val tags = LocalTrackTags.fromEmbedded("夜航 Café", "Eileen 田", "松雾现场")
        assertTrue(LibrarySearch("cAfÉ ＥＩＬＥＥＮ 松雾 FILE").matches("File-002.M4A", tags))
        assertTrue(LibrarySearch("FILE").matches("File-002.M4A", tags))
        assertFalse(LibrarySearch("Eileen unknown").matches("File-002.M4A", tags))
        assertTrue(LibrarySearch("002").matches("File-002.M4A"))
    }

    @Test fun tagsWinOverFilenameButMissingFieldsFallBackIndependently() {
        assertEquals("A / B: live", audioDisplayTitle("file.mp3", LocalTrackTags.fromEmbedded("A / B: live", null, null)))
        val albumOnly = LocalTrackTags.fromEmbedded("   ", null, "专辑")
        assertEquals("file", audioDisplayTitle("file.mp3", albumOnly))
        assertEquals("专辑", albumOnly?.credits)
        assertEquals("MP3", audioFileSuffix("file.mp3"))
        assertNull(audioFileSuffix("MP3"))
        assertEquals("keep.xyz", audioDisplayTitle("keep.xyz", null))
    }

    @Test fun boundsTagTextAndDropsPathLikeOrFormattingDataWithoutBreakingUnicode() {
        assertNull(LocalTrackTags.fromEmbedded("/private/song", "content://provider/token", "C:\\Music\\song.mp3"))
        assertNull(LocalTrackTags.fromEmbedded("C:/Music/song.mp3", null, null))
        val emoji = "👩‍🎤"
        val safe = LocalTrackTags.fromEmbedded("夜航\u202E\nCafe", emoji, "a".repeat(255) + "🎶")
        assertEquals("夜航 Cafe", safe?.title)
        assertEquals(emoji, safe?.artist)
        assertEquals("a".repeat(255), safe?.album)
    }
}
