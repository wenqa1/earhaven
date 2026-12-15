package com.earhaven.rebuild

/** Claim only the exact, validated document; a provider's title is not identity. */
internal enum class VideoAdmission { New, Existing, Conflict, Full, Invalid }

internal object SavedVideoPolicy {
    fun admission(locator: String, prior: LocalAudioSource?, count: Int): VideoAdmission = when {
        !validLocalAudioReference(locator) || validLocalTreeGrant(locator) -> VideoAdmission.Invalid
        prior != null -> if (prior is LocalAudioSource.Direct && prior.uri == locator && prior.video != null)
            VideoAdmission.Existing else VideoAdmission.Conflict
        count >= MAX_LOCAL_TRACKS -> VideoAdmission.Full
        else -> VideoAdmission.New
    }

    // Call on the I/O worker while serializing library mutations. Never take a
    // grant on a failed validation, adopt an unknown grant, or accept a transient one.
    fun retain(
        prior: VideoReadGrant?, validated: Boolean, readable: Boolean, persistable: Boolean,
        hasExactRead: () -> Boolean?, takeRead: () -> Unit,
    ): VideoReadGrant? {
        if (!validated || !readable) return null
        return try {
            when (hasExactRead()) {
                null -> null
                true -> prior ?: VideoReadGrant.Adopted
                false -> {
                    if (!persistable) return null
                    takeRead()
                    if (hasExactRead() == true) VideoReadGrant.Acquired else null
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    fun allowsFirstPlay(requested: Set<Int>, available: Set<Int>): Boolean =
        available.containsAll(requested)

    fun displayAspect(
        container: String?, width: Int, height: Int, rotation: Int,
        durationMs: Long, video: Boolean, audio: Boolean,
    ): Float? {
        if (!LocalVideoPolicy.accepts(container) || rotation !in setOf(0, 90, 180, 270) ||
            durationMs !in 1L..Int.MAX_VALUE.toLong()
        ) return null
        return if (rotation == 90 || rotation == 270) {
            LocalVideoPolicy.aspect(height, width, durationMs, video, audio)
        } else LocalVideoPolicy.aspect(width, height, durationMs, video, audio)
    }
}

/** Serialized on the player worker. Retiring a stale texture must not blank its replacement. */
internal class SavedPictureRoute<T : Any>(private val generation: Long) {
    private var bound: T? = null

    fun attach(request: Long, target: T): Boolean {
        if (request != generation || bound === target) return false
        bound = target
        return true
    }

    fun detach(target: T): Boolean {
        if (bound !== target) return false
        bound = null
        return true
    }
}
