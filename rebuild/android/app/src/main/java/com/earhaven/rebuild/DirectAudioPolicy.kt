package com.earhaven.rebuild

import kotlinx.coroutines.CancellationException

internal enum class DirectAudioAccess { Retained, SessionOnly, Unavailable }

/** The single-file and batch pickers must make the same read-only admission decision. */
internal object DirectAudioPolicy {
    data class Opened(val title: String?)

    /** A missing label is recoverable. An unopenable file must not replace the playing queue. */
    fun inspect(openForRead: () -> Boolean, displayName: () -> String?): Opened? {
        if (providerResult(openForRead) != true) return null
        val title = providerResult(displayName)?.trim()?.take(4096)?.takeIf { it.isNotBlank() }
        return Opened(title)
    }

    /** Only an observed, exact persisted read can make a document survive cold start. */
    fun confirmAccess(
        previouslyRetained: Boolean,
        hasExactRead: () -> Boolean,
        takeRead: () -> Unit,
    ): DirectAudioAccess {
        val confirmed = providerResult {
            if (hasExactRead()) true else {
                takeRead()
                hasExactRead()
            }
        }
        return when {
            confirmed == true -> DirectAudioAccess.Retained
            // Do not overwrite or play a saved entry as though its access had been repaired.
            previouslyRetained -> DirectAudioAccess.Unavailable
            else -> DirectAudioAccess.SessionOnly
        }
    }

    private inline fun <T> providerResult(read: () -> T): T? = try {
        read()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}
