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

    @Test fun homeUsesARealSidePanelOnlyWhenBothPanesFit() {
        assertTrue(ListeningWindow(680f, 160f, 1f).splitHome)
        assertTrue(ListeningWindow(800f, 230f, 1.49f).splitHome)
        assertTrue(ListeningWindow(1_280f, 740f, 1f).splitHome)
        assertTrue(!ListeningWindow(679f, 290f, 1f).splitHome)
        assertTrue(!ListeningWindow(800f, 159f, 1f).splitHome)
        assertTrue(!ListeningWindow(800f, 1_080f, 1f).splitHome)
        assertTrue(!ListeningWindow(1_280f, 900f, 1.5f).splitHome)
    }

    @Test fun tabletSettingsReflowBeforeTheWiderLibraryPreview() {
        val portrait = ListeningWindow(760f, 1_000f, 1.2f)
        assertTrue(portrait.splitSettings && !portrait.expanded)
        assertTrue(!ListeningWindow(759f, 1_000f, 1f).splitSettings)
        assertTrue(!ListeningWindow(760f, 1_000f, 1.21f).splitSettings)
        assertTrue(!ListeningWindow(1_280f, 519f, 1f).splitSettings)
        assertTrue(ListeningWindow(840f, 520f, 1.49f).splitSettings)
        assertTrue(!ListeningWindow(840f, 520f, 1.5f).splitSettings)
    }

    @Test fun dockUsesOneRowForWideAndShallowWindows() {
        assertEquals(ListeningDock(false, false, false), listeningDock(288f, 620f, 2f))
        assertEquals(ListeningDock(false, false, false), listeningDock(807f, 440f, 1f))
        assertEquals(ListeningDock(true, false, false), listeningDock(808f, 440f, 1f))
        assertEquals(ListeningDock(true, false, false), listeningDock(620f, 439f, 1f))
        assertEquals(ListeningDock(true, true, false), listeningDock(560f, 380f, 1f))
        assertEquals(ListeningDock(true, true, true), listeningDock(760f, 300f, 2f))
        assertEquals(ListeningDock(false, true, true), listeningDock(271f, 318f, 1f))
        assertEquals(ListeningDock(true, true, true), listeningDock(272f, 318f, 1f))
    }

    @Test fun resizingWithSafeInsetsAndLargeTextNeverForcesTwoPanes() {
        for (width in listOf(320, 360, 411, 600, 720, 800, 840, 960, 1_024, 1_280, 1_600)) {
            for (height in listOf(320, 360, 480, 600, 720, 800, 1_024, 1_280)) {
                for (insets in listOf(0, 24, 56)) for (font in listOf(1f, 1.2f, 1.49f, 1.5f, 2f)) {
                    val w = (width - insets).toFloat()
                    val h = (height - 24 - 48 - 86).toFloat()
                    val room = ListeningWindow(w, h, font)
                    assertEquals(w < 360, room.narrow)
                    assertEquals(w >= 840 && h >= 520 && font < 1.5f, room.expanded)
                    if (room.splitHome) assertTrue(w * .56f >= 380f && h >= 160f)
                    if (room.splitSettings) assertTrue((w - 40f) * .48f >= 345f && h >= 520f)
                    if (font >= 1.5f) assertTrue(!room.splitHome && !room.splitSettings && !room.expanded)
                }
            }
        }
    }

    @Test fun shallowDockAlwaysHasRoomForFiveActionsWhenInline() {
        for (w in 224..1_280) for (font in listOf(1f, 1.3f, 2f)) {
            if (!listeningDock(w.toFloat(), 316f, font).inline) continue
            val free = minOf(w, 960) - 1 // divider
            assertTrue(free * .42f >= 48 * 2 + 8 + 1)
            assertTrue(free * .58f >= 48 * 3 + 12)
        }
    }

    @Test fun invalidConstraintsDoNotPromoteAnySurface() {
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, 0f, -1f)) {
            for (room in listOf(ListeningWindow(bad, 900f, 1f), ListeningWindow(900f, bad, 1f),
                    ListeningWindow(900f, 900f, bad))) {
                assertTrue(!room.splitHome && !room.splitSettings && !room.expanded && !room.compactHeight)
                assertEquals(ListeningDock(false, false, false), listeningDock(room.widthDp, room.heightDp, room.fontScale))
            }
        }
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
