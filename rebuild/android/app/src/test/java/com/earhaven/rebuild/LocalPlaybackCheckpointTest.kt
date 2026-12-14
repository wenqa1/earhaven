package com.earhaven.rebuild

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Test

class LocalPlaybackCheckpointTest {
    private val a = LocalTrackId.create()
    private val b = LocalTrackId.create()
    private val c = LocalTrackId.create()
    private val session = LocalPlaybackCheckpoint(listOf(a, b, c), b, 12_000L, 95_000L)
    private var stored: String? = null
    private var pending: String? = null
    private var writes = 0
    private val prefs = Proxy.newProxyInstance(javaClass.classLoader,
        arrayOf(SharedPreferences::class.java, SharedPreferences.Editor::class.java),
    ) { proxy, method, args ->
        when (method.name) {
            "contains" -> { assertEquals(LOCAL_PLAYBACK_KEY, args[0]); stored != null }
            "getString" -> { assertEquals(LOCAL_PLAYBACK_KEY, args[0]); stored ?: args[1] }
            "edit" -> proxy
            "putString" -> { assertEquals(LOCAL_PLAYBACK_KEY, args[0]); pending = args[1] as String; proxy }
            "remove" -> { assertEquals(LOCAL_PLAYBACK_KEY, args[0]); pending = null; proxy }
            "commit" -> { stored = pending; writes++; true }
            else -> error(method.name)
        }
    } as SharedPreferences

    @Test fun reopenKeepsOrderedOpaqueIdsAndCueWithoutSourceStrings() {
        assertNull(LocalPlaybackCheckpointStore(prefs).read())
        assertTrue(LocalPlaybackCheckpointStore(prefs).save(session))
        val raw = checkNotNull(stored)
        assertFalse(raw.contains("content://"))
        assertFalse(raw.contains("title"))
        assertEquals(session, LocalPlaybackCheckpointStore(prefs).read())
        assertTrue(LocalPlaybackCheckpointStore(prefs).save(null))
        assertNull(LocalPlaybackCheckpointStore(prefs).read())
    }

    @Test fun unavailableNeighborsPruneAndUnavailableCurrentCannotRebind() {
        assertEquals(session.copy(orderedIds = listOf(b, c)), session.forAvailable(setOf(b, c)))
        assertNull(session.forAvailable(setOf(a, c, LocalTrackId.create())))
    }

    @Test fun offsetRequiresComparableActualDurationAndIsNeverAtEnd() {
        assertEquals(12_000L, checkNotNull(session.verifiedPosition(95_700L)))
        assertNull(session.verifiedPosition(50_000L))
        assertNull(session.copy(positionMs = 94_500L).verifiedPosition(95_000L))
        assertEquals(0L, checkNotNull(session.copy(positionMs = 0L).verifiedPosition(95_000L)))
        assertNull(session.verifiedPosition(0L))
        assertFalse(session.copy(orderedIds = listOf(a, b, b)).valid())
        assertFalse(session.copy(positionMs = 95_000L).valid())
    }

    @Test fun malformedOrFutureStateCannotBeSilentlyOverwritten() {
        listOf("{", """{"version":2,"trackIds":[]}""", "X".repeat(CHECKPOINT_BYTES + 1)).forEach { invalid ->
            stored = invalid
            assertFalse(LocalPlaybackCheckpointStore(prefs).save(session))
            assertFalse(LocalPlaybackCheckpointStore(prefs).save(null))
            assertNull(LocalPlaybackCheckpointStore(prefs).read())
            assertEquals(invalid, stored)
        }
        assertEquals(0, writes)
    }

    @Test fun throttleCoalescesRunningProgressButKeepsUserBoundaries() {
        val t = LocalCheckpointThrottle()
        assertTrue(t.accept(session, 1_000L))
        assertFalse(t.accept(session.copy(positionMs = 13_000L), 15_999L))
        assertTrue(t.accept(session.copy(positionMs = 14_000L), 16_000L))
        assertTrue(t.accept(session.copy(positionMs = 14_500L), 16_500L, force = true))
        assertTrue(t.accept(session.copy(currentId = c, positionMs = 0L), 17_000L))
        assertTrue(t.accept(null, 17_001L, force = true))
        assertFalse(t.accept(null, 17_002L, force = true))
    }
}
