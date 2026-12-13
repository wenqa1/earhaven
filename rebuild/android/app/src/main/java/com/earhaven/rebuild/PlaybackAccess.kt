package com.earhaven.rebuild

/** Main-thread policy. Only a confirmed foreground service can outlive the last visible UI. */
internal class PlaybackAccess {
    private var screens = 0
    var serviceActive = false
        private set
    var window = 0L
        private set
    val visible get() = screens > 0
    val mayContinue get() = visible || serviceActive

    fun enter() {
        screens++
    }

    fun leave() {
        if (screens == 0) return
        if (--screens == 0) window++ // Invalidate slow imports, not an active queue.
    }

    fun setActive(active: Boolean) {
        serviceActive = active
    }
}
