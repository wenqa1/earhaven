package com.earhaven.rebuild

import kotlin.math.roundToInt

/** UI writes one integer; both decoder threads sample it without touching Compose or storage. */
internal class ListeningGain(storedPercent: Int = 100) {
    // A first install keeps native output. A corrupt saved level must never become full volume.
    @Volatile
    var percent: Int = storedPercent.takeIf { it in 0..100 } ?: 0
        private set

    fun preview(fraction: Float): Boolean {
        if (!fraction.isFinite() || fraction !in 0f..1f) return false
        val next = (fraction * 100).roundToInt()
        if (next == percent) return false
        percent = next
        return true
    }

    /** Called only by the audio worker. Use one sample for both channels, even mid-drag. */
    fun apply(active: Boolean, permitted: Boolean, write: (Float, Float) -> Unit) {
        if (!active) return
        val scale = if (permitted) percent / 100f else 0f
        write(scale, scale)
    }
}
