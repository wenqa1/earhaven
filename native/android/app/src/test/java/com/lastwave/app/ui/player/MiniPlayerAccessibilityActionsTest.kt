package com.lastwave.app.ui.player

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MiniPlayerAccessibilityActionsTest {
    @Test
    fun `swipe gestures become labelled actions that report success`() {
        var previousCalls = 0
        var closeCalls = 0

        val actions = miniPlayerAccessibilityActions(
            previousLabel = "Previous track",
            closeLabel = "Close mini player",
            onPrevious = { previousCalls++ },
            onClose = { closeCalls++ },
        )

        assertThat(actions.map { it.label }).containsExactly("Previous track", "Close mini player").inOrder()
        assertThat(actions.map { it.action() }).containsExactly(true, true).inOrder()
        assertThat(previousCalls).isEqualTo(1)
        assertThat(closeCalls).isEqualTo(1)
    }
}