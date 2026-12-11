package com.lastwave.app.playback

import com.lastwave.app.data.local.ScrobblerSettings

/**
 * When a listen counts as a scrobble: [ScrobblerSettings.scrobblePercent] of the
 * track (a 3-minute fallback while streaming duration is still unknown), capped
 * at 4 minutes and never under 30 seconds.
 *
 * Shared by the live detector and the deferred/queued submissions so every path
 * applies the same rule — a track skipped before its threshold must never enter
 * the listening history just because playback moved on.
 */
internal fun scrobbleThresholdMs(durationMs: Long, settings: ScrobblerSettings): Long {
    val effectiveDuration = if (durationMs > 0) durationMs else 180_000L
    val percent = if (settings.scrobblePercent in 25..90) settings.scrobblePercent else 50
    return minOf(effectiveDuration * percent / 100, 4 * 60_000L).coerceAtLeast(30_000L)
}

/**
 * Identifies one listen of one track within the service, used to tell whether a
 * queued or deferred submission still belongs to the current play.
 */
internal data class ScrobbleListen(
    val artist: String,
    val track: String,
    val album: String?,
    val startedAtSec: Long,
)