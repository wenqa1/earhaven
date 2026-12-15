package com.earhaven.rebuild

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalVideoStartGateTest {
    private val gate = LocalVideoStartGate()

    @Test fun pauseAndReturnDoNotReviveAnOldTap() {
        val first = gate.request(setOf(8))
        gate.cancel()
        assertFalse(gate.permits(first, setOf(8)))
        val second = gate.request(setOf(8))
        assertFalse(gate.permits(first, setOf(8)))
        assertTrue(gate.permits(second, setOf(8)))
    }

    @Test fun anyHeadsetRemovalDuringFocusRejectsThePendingTap() {
        val connected = mutableSetOf(8, 9)
        val first = gate.request(connected)
        connected.remove(8)
        assertFalse(gate.permits(first, connected))
        assertFalse(gate.permits(first, emptySet()))
        assertFalse(gate.permits(first, setOf(10)))
    }

    @Test fun observingOutputsFailedIsNotAnExplicitSpeakerRequest() {
        val first = gate.request(emptySet())
        assertFalse(gate.permits(first, null))
        assertFalse(gate.permits(gate.request(null), emptySet()))
        assertFalse(gate.permits(first, emptySet()))
    }

    @Test fun foregroundSpeakerChoiceRequiresANewTapAfterUnplug() {
        val initial = gate.request(setOf(7))
        assertFalse(gate.permits(initial, emptySet()))
        assertTrue(gate.permits(gate.request(emptySet()), emptySet()))
    }
}
