package com.earhaven.rebuild

import org.junit.Assert.assertEquals
import org.junit.Test

class ListeningLayoutTest {
    @Test fun previewRequiresUsableWidthAndHeight() {
        assertEquals(LibraryArrangement.Single, libraryArrangement(839f, 520f, 1f))
        assertEquals(LibraryArrangement.Single, libraryArrangement(1_200f, 519f, 1f))
        assertEquals(LibraryArrangement.WithPlaybackPreview, libraryArrangement(840f, 520f, 1f))
    }

    @Test fun largeTextAndNarrowSplitUseSinglePane() {
        assertEquals(LibraryArrangement.Single, libraryArrangement(1_200f, 900f, 1.5f))
        assertEquals(LibraryArrangement.Single, libraryArrangement(1_200f, 900f, 2f))
        assertEquals(LibraryArrangement.Single, libraryArrangement(600f, 900f, 1f))
    }

    @Test fun unavailableDimensionsNeverForceExpanded() {
        assertEquals(LibraryArrangement.Single, libraryArrangement(Float.NaN, 900f, 1f))
        assertEquals(LibraryArrangement.Single, libraryArrangement(1_000f, Float.POSITIVE_INFINITY, 1f))
        assertEquals(LibraryArrangement.Single, libraryArrangement(1_000f, 900f, 0f))
    }
}
