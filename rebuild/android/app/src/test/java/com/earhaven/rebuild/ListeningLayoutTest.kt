package com.earhaven.rebuild

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    @Test fun shortLabelsKeepEqualWidthsAndUseAllPixels() {
        assertEquals(listOf(LibraryFilterLine(0, listOf(157, 156, 156))),
            libraryFilterLines(481, 6, listOf(72, 143, 127)))
    }

    @Test fun unevenLargeLabelsBorrowSpaceWithoutChangingOrder() {
        val result = libraryFilterLines(480, 6, listOf(80, 185, 149))
        assertEquals(listOf(LibraryFilterLine(0, listOf(98, 203, 167))), result)
    }

    @Test fun nearestFittingPairPacksWithoutReordering() {
        assertEquals(listOf(LibraryFilterLine(0, listOf(178, 296)), LibraryFilterLine(2, listOf(220))),
            libraryFilterLines(480, 6, listOf(125, 243, 220)))
        assertEquals(listOf(LibraryFilterLine(0, listOf(328)), LibraryFilterLine(1, listOf(237, 237))),
            libraryFilterLines(480, 6, listOf(328, 158, 163)))
    }

    @Test fun tightWindowsKeepTheWrapFriendlyColumn() {
        val result = libraryFilterLines(300, 6, listOf(210, 196, 180))
        assertEquals(listOf(LibraryFilterLine(0, listOf(300)), LibraryFilterLine(1, listOf(300)),
            LibraryFilterLine(2, listOf(300))), result)
        assertEquals(3, libraryFilterLines(300, 6, listOf(70, 100, 350)).size)
        assertEquals(3, libraryFilterLines(0, 6, listOf(72, 72, 72)).size)
    }

    @Test fun allocatedRowsNeverLoseOrClipAnOptionAsSpaceChanges() {
        val cases = listOf(listOf(72, 72, 72), listOf(85, 154, 144), listOf(120, 228, 260),
            listOf(285, 152, 165), listOf(130, 310, 272))
        for (minimums in cases) for (gap in listOf(0, 4, 6)) for (available in 72..800) {
            val rows = libraryFilterLines(available, gap, minimums)
            assertEquals(listOf(0, 1, 2), rows.flatMap { line -> line.widths.indices.map { line.first + it } })
            assertTrue(rows.all { it.widths.sum() + gap * (it.widths.size - 1) <= available })
            if (rows.size < 3) for (line in rows) {
                assertTrue(line.widths.withIndex().all { (index, width) -> width >= minimums[line.first + index] })
            }
        }
    }

    @Test fun navigationBorrowsOnlyWhatTheLongLabelNeeds() {
        assertEquals(listOf(137, 200, 137), fittedNavigationWidths(474, listOf(75, 200, 75)))
        assertEquals(listOf(127, 128, 220), fittedNavigationWidths(475, listOf(82, 82, 220)))
    }

    @Test fun navigationKeepsEqualSizesWhenTheyFitOrWrappingIsUnavoidable() {
        assertEquals(null, fittedNavigationWidths(474, listOf(112, 150, 145)))
        assertEquals(null, fittedNavigationWidths(474, listOf(160, 160, 160)))
        assertEquals(null, fittedNavigationWidths(180, listOf(72, 80, 73)))
        assertEquals(null, fittedNavigationWidths(0, listOf(48, 48, 48)))
    }

    @Test fun fittedNavigationUsesAllPixelsWithoutUndersizingAnyTarget() {
        for (available in 144..860) for (minimums in listOf(listOf(72, 194, 80), listOf(198, 84, 190))) {
            val widths = fittedNavigationWidths(available, minimums) ?: continue
            assertEquals(available, widths.sum())
            assertTrue(widths.indices.all { i -> widths[i] >= minimums[i] })
        }
    }
}
