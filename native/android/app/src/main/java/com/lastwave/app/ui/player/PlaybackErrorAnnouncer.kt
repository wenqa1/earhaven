package com.lastwave.app.ui.player

/**
 * The single gate between playback errors and TalkBack.
 *
 * PlayerHost owns one instance and one collector for every player surface. The
 * full player and the mini player can both be composed while the sheet morphs
 * open or closed, and the full player's error card is not the only surface that
 * can be on screen; keeping the decision here means the announcement count never
 * depends on how many surfaces happen to be in the tree.
 *
 * [consume] returns the message only the first time that exact error is seen, and
 * null while it stays the same. A cleared error (null) re-arms the gate, so a
 * later failure with the same message is announced again as a new event.
 */
internal class PlaybackErrorAnnouncer {
    private var announced: String? = null

    fun consume(error: String?): String? {
        if (error == null) {
            announced = null
            return null
        }
        if (error == announced) return null
        announced = error
        return error
    }
}
