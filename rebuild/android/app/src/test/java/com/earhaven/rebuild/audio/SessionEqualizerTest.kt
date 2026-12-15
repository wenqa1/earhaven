package com.earhaven.rebuild.audio

import org.junit.Assert.*
import org.junit.Test

class SessionEqualizerTest {
    private val centers = listOf(62_000, 250_000, 1_000_000, 4_000_000, 16_000_000)
    private class Fake(val centers: List<Int>, override val levelRangeMb: IntRange = -1500..1500) : EqualizerBackend {
        override var ownsControl = true
        override var enabled = false
        override val numBands: Int get() = centers.size
        var closed = 0
        var failEnable = false
        var wrongReadback = false
        var writeError = false
        private val levels = MutableList(centers.size) { 0 }
        val edits = mutableListOf<Pair<Int, Int>>()
        override fun centerMilliHz(band: Int) = centers[band]
        override fun writeBand(band: Int, levelMb: Int) {
            check(!enabled && !writeError)
            edits += band to levelMb
            levels[band] = levelMb
        }
        override fun readBand(band: Int) = if (wrongReadback) 1 else levels[band]
        override fun enable(enabled: Boolean): Boolean {
            if (!ownsControl || (enabled && failEnable)) return false
            this.enabled = enabled
            return true
        }
        override fun close() { closed++ }
    }

    @Test fun offAndInvalidSessionNeverInstantiateTheHardware() {
        val engine = SessionEqualizer { error("unexpected native factory") }
        assertEquals(EqAvailability.Bypassed, engine.configure(42, EqSelection.preset(EqPreset.Original)))
        for (id in listOf(0, -1, Int.MIN_VALUE)) {
            assertEquals(EqAvailability.Unavailable, engine.configure(id, EqSelection.preset(EqPreset.NearEar)))
        }
        assertEquals(EqAvailability.Bypassed, engine.configure(55, checkNotNull(EqSelection.manual(List(5) { 0 }))))
        assertEquals(1f, engine.outputCushion, 0f)
    }

    @Test fun verifiesActualSessionAndBandWritesThenReleasesInOrder() {
        val devices = mutableListOf<Fake>()
        val sessions = mutableListOf<Int>()
        val engine = SessionEqualizer { id -> sessions += id; Fake(centers).also(devices::add) }
        val shaped = EqSelection.preset(EqPreset.NearEar)
        assertEquals(EqAvailability.Applied, engine.configure(415, shaped))
        assertTrue(devices.single().enabled)
        assertEquals(eqBandLevels(centers, -1500..1500, shaped), devices[0].edits.map { it.second })
        assertEquals(EQ_OUTPUT_CUSHION, engine.outputCushion, 0f)
        assertEquals(EqAvailability.Applied, engine.configure(415, EqSelection.preset(EqPreset.VocalClarity)))
        assertFalse(devices[0].enabled)
        assertEquals(1, devices[0].closed)
        assertEquals(listOf(415, 415), sessions)
        assertEquals(EqAvailability.Bypassed, engine.configure(415, EqSelection.preset(EqPreset.Original)))
        assertEquals(listOf(1, 1), devices.map { it.closed })
        assertEquals(1f, engine.outputCushion, 0f)
    }

    @Test fun failuresNeverReportAppliedAndAlwaysReleasePartialEffects() {
        val configs: List<(Fake) -> Unit> = listOf(
            { it.ownsControl = false }, { it.failEnable = true }, { it.wrongReadback = true }, { it.writeError = true },
        )
        for (fail in configs) {
            val bad = Fake(centers).apply(fail)
            val eq = SessionEqualizer { bad }
            assertEquals(EqAvailability.Unavailable, eq.configure(9, EqSelection.preset(EqPreset.SoftSibilance)))
            assertFalse(bad.enabled)
            assertEquals(1, bad.closed)
            assertEquals(1f, eq.outputCushion, 0f)
        }
    }

    @Test fun controlLossDoesNotIncreaseVolumeMidTrackOrRetrySilently() {
        val fake = Fake(centers)
        val eq = SessionEqualizer { fake }
        assertEquals(EqAvailability.Applied, eq.configure(9, EqSelection.preset(EqPreset.LateNightBass)))
        fake.ownsControl = false
        assertTrue(eq.lostControl())
        assertFalse(eq.lostControl())
        assertEquals(1, fake.closed)
        assertEquals(EQ_OUTPUT_CUSHION, eq.outputCushion, 0f)
        eq.close()
        assertEquals(1f, eq.outputCushion, 0f)
    }

    @Test fun oemMappingIsBoundedInMillibelsAndManualCannotBoost() {
        for (preset in EqPreset.entries) {
            val cuts = checkNotNull(eqBandLevels(centers, -210..1300, EqSelection.preset(preset)))
            assertEquals(centers.size, cuts.size)
            assertTrue(cuts.all { it in -210..0 })
        }
        val mutable = mutableListOf(-6, -4, -3, -1, 0)
        val manual = checkNotNull(EqSelection.manual(mutable))
        mutable[0] = 500
        assertEquals(listOf(-6, -4, -3, -1, 0), manual.bands)
        assertNull(EqSelection.manual(listOf(-6, -4, -3, -1, 1)))
        assertNull(EqSelection.manual(listOf(-7, 0, 0, 0, 0)))
        assertNull(EqSelection.manual(listOf(0)))
        assertNull(eqBandLevels(centers.reversed(), -1500..1500, manual))
        assertNull(eqBandLevels(centers, 0..1500, manual))
        assertNull(eqBandLevels(listOf(250_000, 300_000, 440_000), -1500..1500, manual))
    }
}
