package com.earhaven.rebuild

internal enum class QueueEndEventKind { NaturalEof, Seek, ManualSkip }
internal data class QueueEndEvent<T : Any>(
    val kind: QueueEndEventKind, val queueIdentity: PlaybackQueueIdentity, val generation: Long, val trackId: T,
)
internal sealed interface FinishQueueDecision<out T : Any> {
    data object Ignore : FinishQueueDecision<Nothing>
    data object Pause : FinishQueueDecision<Nothing>
    data class Advance<T : Any>(val target: PlaybackQueue<T>) : FinishQueueDecision<T>
}

/** Capture the committed identity at open, not from whichever queue exists when the callback arrives. */
internal class QueueDecoderBinding<T : Any>(committed: PlaybackQueue<T>, val generation: Long) {
    private val identity = committed.identity
    private val trackId = committed.current

    fun confirms(committed: PlaybackQueue<T>?, readyGeneration: Long): Boolean =
        generation > 0L && readyGeneration == generation &&
            committed != null && committed.identity === identity && committed.current == trackId

    fun naturalEof() = QueueEndEvent(QueueEndEventKind.NaturalEof, identity, generation, trackId)
}

/** Pure, process-only policy. The transport still owns completion validation and callback deduplication. */
internal class FinishQueueTimer private constructor(
    private val queueIdentity: PlaybackQueueIdentity, private val generation: Long,
) {
    fun keepFor(committed: PlaybackQueue<*>?): FinishQueueTimer? = takeIf { committed?.identity === queueIdentity }

    /** Only after a successfully opened decoder in the same lineage. */
    fun retarget(committed: PlaybackQueue<*>?, newGeneration: Long): FinishQueueTimer? {
        if (keepFor(committed) == null) return null
        return if (newGeneration > generation) FinishQueueTimer(queueIdentity, newGeneration) else this
    }

    fun manualMode(committed: PlaybackQueue<*>?, configured: PlaybackMode): PlaybackMode =
        if (keepFor(committed) != null) PlaybackMode.InOrder else configured

    fun <T : Any> observe(committed: PlaybackQueue<T>?, event: QueueEndEvent<T>): FinishQueueDecision<T> {
        if (committed == null || committed.identity !== queueIdentity ||
            event.kind != QueueEndEventKind.NaturalEof || event.queueIdentity !== queueIdentity ||
            event.generation != generation || event.trackId != committed.current
        ) return FinishQueueDecision.Ignore
        val next = committed.step(1, PlaybackMode.InOrder)
        return if (next == null) FinishQueueDecision.Pause else FinishQueueDecision.Advance(next)
    }

    companion object {
        fun arm(committed: PlaybackQueue<*>?, generation: Long): FinishQueueTimer? =
            if (committed == null || generation <= 0L) null else FinishQueueTimer(committed.identity, generation)
    }
}
