package com.earhaven.rebuild

import java.io.IOException
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DirectAudioPolicyTest {
    @Test fun unreadableSingleOrBatchItemDoesNotEvenRequestItsName() {
        assertNull(DirectAudioPolicy.inspect({ false }, { throw AssertionError("unexpected query") }))
        assertNull(DirectAudioPolicy.inspect({ throw SecurityException() }, { throw AssertionError("unexpected query") }))
        assertNull(DirectAudioPolicy.inspect({ throw IOException() }, { throw AssertionError("unexpected query") }))
    }

    @Test fun missingLabelDoesNotDiscardAnOpenableDocument() {
        val opened = DirectAudioPolicy.Opened(null)
        assertEquals(opened, DirectAudioPolicy.inspect({ true }, { throw SecurityException() }))
        assertEquals(opened, DirectAudioPolicy.inspect({ true }, { "  " }))
        assertEquals(opened, DirectAudioPolicy.inspect({ true }, { null }))
        assertEquals("雨音", DirectAudioPolicy.inspect({ true }, { " 雨音 " })?.title)
    }

    @Test fun exactExistingReadDoesNotTakeANewGrant() {
        for (saved in listOf(false, true)) {
            assertEquals(DirectAudioAccess.Retained,
                DirectAudioPolicy.confirmAccess(saved, { true }, { throw AssertionError("duplicate take") }))
        }
    }

    @Test fun takeIsFollowedByAnExactRecheckEvenForAnExistingDocument() {
        for (saved in listOf(false, true)) {
            var taken = false
            val calls = mutableListOf<String>()
            val result = DirectAudioPolicy.confirmAccess(saved,
                hasExactRead = { calls += "read"; taken },
                takeRead = { calls += "take"; taken = true })
            assertEquals(DirectAudioAccess.Retained, result)
            assertEquals(listOf("read", "take", "read"), calls)
        }
    }

    @Test fun revokedReselectionNeverMasqueradesAsSuccessfulRepair() {
        for (saved in listOf(false, true)) {
            val expected = if (saved) DirectAudioAccess.Unavailable else DirectAudioAccess.SessionOnly
            assertEquals(expected, DirectAudioPolicy.confirmAccess(saved, { false }, {}))
            assertEquals(expected, DirectAudioPolicy.confirmAccess(saved, { false }, { throw SecurityException() }))
            var taken = false
            assertEquals(expected, DirectAudioPolicy.confirmAccess(saved,
                { if (taken) throw IllegalStateException() else false }, { taken = true }))
        }
    }

    @Test fun indeterminateInitialReadDoesNotClaimAnotherGrant() {
        var takes = 0
        for (saved in listOf(false, true)) {
            assertEquals(if (saved) DirectAudioAccess.Unavailable else DirectAudioAccess.SessionOnly,
                DirectAudioPolicy.confirmAccess(saved, { throw SecurityException() }, { takes++ }))
        }
        assertEquals(0, takes)
    }

    @Test fun throwingTakeNeverReportsARepairedGrantFromALaterRead() {
        var reads = 0
        val result = DirectAudioPolicy.confirmAccess(true,
            hasExactRead = { ++reads > 1 },
            takeRead = { throw SecurityException() })
        assertEquals(DirectAudioAccess.Unavailable, result)
        assertEquals(1, reads)
    }

    @Test(expected = CancellationException::class)
    fun cancellationIsNotASessionOnlyImport() {
        DirectAudioPolicy.confirmAccess(false, { false }, { throw CancellationException() })
    }
}
