package com.earhaven.rebuild.audio

import java.io.Closeable
import kotlin.math.ln
import kotlin.math.roundToInt

/** Local OEM cut-only alternatives, not the parametric reference plugin curves. */
internal enum class EqPreset(val wireId: String, val cutsDb: List<Int>) {
    Original("flat", listOf(0, 0, 0, 0, 0)),
    NearEar("asmr-near-ear-detail", listOf(-4, -3, -1, 0, -2)),
    SoftSibilance("soft-sibilance", listOf(-1, 0, 0, -2, -6)),
    LateNightBass("late-night-warm-bass", listOf(-1, 0, -3, -4, -5)),
    VocalClarity("vocal-clarity", listOf(-6, -4, -1, 0, -3)),
    Manual("manual", listOf(0, 0, 0, 0, 0)),
}

internal class EqSelection private constructor(val preset: EqPreset, private val db: IntArray) {
    val bypass: Boolean get() = db.all { it == 0 }
    val bands: List<Int> get() = db.toList()

    companion object {
        fun preset(kind: EqPreset): EqSelection = EqSelection(kind, kind.cutsDb.toIntArray())
        fun manual(levels: List<Int>): EqSelection? =
            if (levels.size == 5 && levels.all { it in -6..0 }) EqSelection(EqPreset.Manual, levels.toIntArray())
            else null
    }
}

internal enum class EqAvailability { Bypassed, WaitingForPlay, Applied, Unavailable }

internal data class EqReading(
    val generation: Long = 0,
    val selection: EqSelection = EqSelection.preset(EqPreset.Original),
    val availability: EqAvailability = EqAvailability.Bypassed,
)

/** This 1 dB output cushion composes with app volume and sleep fade. It is not a DSP preamp. */
internal const val EQ_OUTPUT_CUSHION = .8912509f

internal interface EqualizerBackend : Closeable {
    val ownsControl: Boolean
    val enabled: Boolean
    val numBands: Int
    val levelRangeMb: IntRange
    fun centerMilliHz(band: Int): Int
    fun writeBand(band: Int, levelMb: Int)
    fun readBand(band: Int): Int
    fun enable(enabled: Boolean): Boolean
}

/** The reported OEM frequency centers are millihertz. Reject unusable layouts without guessing. */
internal fun eqBandLevels(centers: List<Int>, levelRangeMb: IntRange, selection: EqSelection): List<Int>? {
    if (centers.size !in 3..32 || centers.any { it !in 1_000..48_000_000 } ||
        centers.zipWithNext().any { (a, b) -> a >= b } ||
        centers.first() > 250_000 || centers.last() < 4_000_000 ||
        levelRangeMb.first !in -9_600..-1 || levelRangeMb.last !in 0..9_600) return null
    val offsets = listOf(60_000, 250_000, 1_000_000, 4_000_000, 12_000_000)
    val cuts = selection.bands
    return centers.map { mb ->
        val hi = offsets.indexOfFirst { it >= mb }
        val db = when (hi) {
            -1 -> cuts.last().toDouble()
            0 -> cuts.first().toDouble()
            else -> {
                val lo = hi - 1
                val fraction = ln(mb.toDouble() / offsets[lo]) / ln(offsets[hi].toDouble() / offsets[lo])
                cuts[lo] + fraction * (cuts[hi] - cuts[lo])
            }
        }
        (db * 100).roundToInt().coerceIn(maxOf(-600, levelRangeMb.first), 0)
    }
}

/** Disposable object held by one decoder session; called only on its owner looper. */
internal class SessionEqualizer(private val create: (Int) -> EqualizerBackend) : Closeable {
    private var backend: EqualizerBackend? = null
    private var holdCushionAfterLoss = false
    val outputCushion: Float get() = if (backend != null || holdCushionAfterLoss) EQ_OUTPUT_CUSHION else 1f

    fun configure(sessionId: Int, selection: EqSelection): EqAvailability {
        close()
        if (selection.bypass) return EqAvailability.Bypassed
        if (sessionId <= 0) return EqAvailability.Unavailable
        var candidate: EqualizerBackend? = null
        try {
            val device = create(sessionId).also { candidate = it }
            if (!device.ownsControl || !device.enable(false) || device.enabled) return EqAvailability.Unavailable
            val n = device.numBands
            if (n !in 3..32) return EqAvailability.Unavailable
            val levels = eqBandLevels(List(n, device::centerMilliHz), device.levelRangeMb, selection)
                ?: return EqAvailability.Unavailable
            if (levels.none { it < 0 }) return EqAvailability.Unavailable
            levels.forEachIndexed(device::writeBand)
            if (levels.indices.any { device.readBand(it) != levels[it] }) return EqAvailability.Unavailable
            if (!device.enable(true) || !device.ownsControl || !device.enabled) return EqAvailability.Unavailable
            backend = device
            candidate = null
            return EqAvailability.Applied
        } catch (_: RuntimeException) {
            return EqAvailability.Unavailable
        } finally {
            candidate?.let(::dispose)
        }
    }

    /** Checked on existing progress ticks, with no listener or independent polling. */
    fun lostControl(): Boolean {
        val active = backend ?: return false
        val stillActive = try { active.ownsControl && active.enabled } catch (_: RuntimeException) { false }
        if (!stillActive) {
            close()
            // Do not raise output mid-track just because the system interrupted EQ.
            holdCushionAfterLoss = true
        }
        return !stillActive
    }

    override fun close() {
        backend?.let(::dispose)
        backend = null
        holdCushionAfterLoss = false
    }

    private fun dispose(device: EqualizerBackend) {
        try {
            if (device.ownsControl) device.enable(false)
        } catch (_: RuntimeException) {
            // The audio service may already be gone. Still release our handle.
        } finally {
            try { device.close() } catch (_: RuntimeException) { /* safe bypass */ }
        }
    }
}
