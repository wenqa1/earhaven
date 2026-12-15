package com.earhaven.rebuild.audio

import android.media.audiofx.AudioEffect
import android.media.audiofx.Equalizer

/** Never points at the system mix. The zero passed as priority is not the session ID. */
internal class AndroidEqualizerBackend(sessionId: Int) : EqualizerBackend {
    private val effect = Equalizer(0, sessionId.also { require(it > 0) })
    override val ownsControl: Boolean get() = effect.hasControl()
    override val enabled: Boolean get() = effect.enabled
    override val numBands: Int get() = effect.numberOfBands.toInt()
    override val levelRangeMb: IntRange get() {
        val limits = effect.bandLevelRange
        check(limits.size == 2)
        return limits[0].toInt()..limits[1].toInt()
    }
    override fun centerMilliHz(band: Int): Int = effect.getCenterFreq(band.toShort())
    override fun writeBand(band: Int, levelMb: Int) = effect.setBandLevel(band.toShort(), levelMb.toShort())
    override fun readBand(band: Int): Int = effect.getBandLevel(band.toShort()).toInt()
    override fun enable(enabled: Boolean): Boolean = effect.setEnabled(enabled) == AudioEffect.SUCCESS
    override fun close() = effect.release()
}
