package com.earhaven.rebuild

import java.util.concurrent.atomic.AtomicReference

/** Main-thread pause invalidates a start even while the decoder is acquiring focus. */
internal class LocalVideoStartGate {
    class Ticket(val outputs: Set<Int>)
    private val pending = AtomicReference<Ticket?>()

    fun request(outputs: Set<Int>?): Ticket? =
        outputs?.let { Ticket(it.toSet()) }.also { pending.set(it) }

    fun cancel() { pending.set(null) }

    // Connected devices are a conservative guard, not proof of the actual audio route.
    // Don't switch to a speaker on a stale tap if a headset disappeared during startup.
    fun permits(ticket: Ticket?, outputs: Set<Int>?): Boolean =
        ticket != null && outputs != null && outputs.containsAll(ticket.outputs) && pending.get() === ticket
}
