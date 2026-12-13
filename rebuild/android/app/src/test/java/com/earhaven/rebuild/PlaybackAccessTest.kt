package com.earhaven.rebuild

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackAccessTest {
    @Test fun coldStartAndUnconfirmedRequestCannotPlayInBackground() {
        val access = PlaybackAccess()
        assertFalse(access.mayContinue)
        access.enter()
        assertTrue(access.mayContinue)
        assertFalse(access.serviceActive)
        access.leave()
        assertFalse(access.mayContinue)
        access.setActive(false)
        assertFalse(access.mayContinue)
    }

    @Test fun confirmedPromotionAllowsContinuationUntilServiceIsLost() {
        val access = PlaybackAccess()
        access.enter()
        val importWindow = access.window
        access.setActive(true)
        access.leave()
        assertFalse(access.visible)
        assertTrue(access.mayContinue)
        assertTrue(access.window != importWindow)
        access.setActive(false)
        assertFalse(access.mayContinue)
    }

    @Test fun lifecycleTracksAllWindowsAndPreservesForegroundFallback() {
        val access = PlaybackAccess()
        access.enter()
        access.enter()
        access.leave()
        assertTrue(access.visible)
        assertEquals(0L, access.window)
        access.setActive(true)
        access.setActive(false)
        assertTrue(access.mayContinue)
        access.leave()
        access.leave()
        assertFalse(access.mayContinue)
        assertEquals(1L, access.window)
    }
}
