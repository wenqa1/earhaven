/*
 * Copyright (C) 2026 LastWave Authors (https://github.com/Clash-Projects/LastWave-Native)
 *
 * SPDX-License-Identifier: GPL-3.0-only
 *
 * Originally part of LastWave, modified for EarHaven.
 *
 * Modifications: added sleep-timer fade-out before pause 2026-12
 *
 * LastWave is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, version 3 of the License.
 *
 * LastWave is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with LastWave. If not, see <https://www.gnu.org/licenses/>.
 */

package com.lastwave.app.playback

/**
 * Fade-out that precedes a sleep-timer countdown's pause.
 *
 * The fade is one gain multiplier that [MusicPlayer.localPlaybackVolume]
 * multiplies into the existing in-app volume. It therefore composes with the
 * user's slider, audio-focus ducking, the crossfade blend and AutoMix instead
 * of writing any of them, and it never touches the system stream volume.
 *
 * Ten seconds is long enough to be heard as a fade rather than a cut, and
 * short enough that even a 10-minute preset spends less than 2% of its
 * runtime fading. Tests inject their own window through
 * [SleepFadeController]'s constructor.
 */
internal object SleepFade {
    /** Last milliseconds of a countdown that ramp the in-app volume down. */
    const val DEFAULT_FADE_OUT_MS = 10_000L

    /** Ticker period while the fade runs: 200 steps over the default window. */
    const val TICK_MS = 50L

    /**
     * Amplitude multiplier for [remainingMs] left on a countdown.
     *
     * Unity until the fade window opens, then [curve] down to exact silence
     * at the deadline. A non-positive [fadeOutMs] means "no window": the
     * countdown cuts to silence only when it actually expires.
     */
    fun gainFor(remainingMs: Long, fadeOutMs: Long = DEFAULT_FADE_OUT_MS): Float {
        if (fadeOutMs <= 0L) return if (remainingMs > 0L) 1f else 0f
        if (remainingMs >= fadeOutMs) return 1f
        val elapsedMs = fadeOutMs - remainingMs.coerceAtLeast(0L)
        return curve(elapsedMs.toFloat() / fadeOutMs.toFloat())
    }

    /**
     * Linear amplitude ramp.
     *
     * An equal-power curve keeps the level almost untouched through the first
     * half of the window and then collapses in the last second or two, which
     * reads as a cut with a preamble. Linear amplitude recedes at a steady
     * rate and reaches exact zero at the deadline, so the pause never clips a
     * still-audible tail.
     */
    fun curve(progress: Float): Float = 1f - progress.coerceIn(0f, 1f)
}

/**
 * Owns the sleep fade's gain multiplier.
 *
 * Deliberately free of Android and player types so the transitions that must
 * never leave a half volume behind — cancel, timer replacement and switching
 * between countdown and queue-end — are unit-tested.
 */
internal class SleepFadeController(
    private val fadeOutMs: Long = SleepFade.DEFAULT_FADE_OUT_MS,
) {
    var gain: Float = 1f
        private set

    val isFading: Boolean get() = gain < 1f

    /** Applies the countdown's remaining time. Returns true when [gain] changed. */
    fun onTick(remainingMs: Long): Boolean {
        val next = SleepFade.gainFor(remainingMs, fadeOutMs)
        if (next == gain) return false
        gain = next
        return true
    }

    /**
     * A timer was cancelled, replaced or switched to queue-end. Every one of
     * those ends whatever fade was running and restores the user's volume
     * immediately.
     */
    fun onTimerChanged(previous: SleepTimer?, next: SleepTimer?): Boolean =
        if (previous == next) false else reset()

    /** Drops back to the pre-fade level. Returns true when [gain] changed. */
    fun reset(): Boolean {
        if (gain == 1f) return false
        gain = 1f
        return true
    }
}

/**
 * Gain the local output path has to apply: the persisted in-app volume,
 * audio-focus ducking and the sleep fade compose multiplicatively. A focus
 * regain or a crossfade that lands mid-fade therefore scales that path
 * instead of overriding the fade (or being overridden by it).
 */
internal fun localPlaybackGain(appVolume: Float, focusDucked: Boolean, sleepFadeGain: Float): Float {
    val focused = if (focusDucked) appVolume * AudioFocusPolicy.DUCK_VOLUME else appVolume
    return (focused * sleepFadeGain).coerceIn(0f, 1f)
}
