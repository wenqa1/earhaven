package com.earhaven.rebuild.audio

import android.content.BroadcastReceiver
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Surface
import com.earhaven.rebuild.CountdownFade
import com.earhaven.rebuild.ListeningGain
import com.earhaven.rebuild.LocalVideoPolicy
import com.earhaven.rebuild.LocalVideoStartGate
import com.earhaven.rebuild.LocalPlaybackCheckpoint
import com.earhaven.rebuild.SleepPlaybackGate
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import com.earhaven.rebuild.SavedPictureRoute
import com.earhaven.rebuild.SavedVideoPolicy
import com.earhaven.rebuild.inspectSavedVideo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val PROGRESS_INTERVAL_MS = 400L

data class AudioState(
    val title: String? = null,
    val isPlaying: Boolean = false,
    val durationMs: Long = 0,
    val positionMs: Long = 0,
    val error: Boolean = false,
    val preparing: Boolean = false,
    val generation: Long = 0,
    val resumeRejected: Boolean = false,
    val confirmedPositionMs: Long = 0L,
    val pictureRatio: Float? = null,
)

/** Process-local playback of picker-selected content. The owner gates background use. */
class AudioController internal constructor(
    context: Context,
    private val gain: ListeningGain,
    private val picture: Surface? = null,
    private val videoStartMs: Long = 0L,
) : Closeable {
    private val app = context.applicationContext
    private val audio = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()
    private val thread = HandlerThread("EarHavenAudio").apply { start() }
    private val worker = Handler(thread.looper)
    private val closed = AtomicBoolean(false)
    private val sleepGate = SleepPlaybackGate(SystemClock::elapsedRealtime)

    fun setSleepDeadline(deadline: Long?) {
        sleepGate.setDeadline(deadline)
        refreshGain()
    }

    fun consumeSleepDeadline(deadline: Long) = sleepGate.consumeDeadline(deadline)
    private val source = AtomicReference<CancellationSignal?>()
    private val output = MutableStateFlow(AudioState())
    val state: StateFlow<AudioState> = output.asStateFlow()

    private var requestedEq = EqSelection.preset(EqPreset.Original)
    private val eqOutput = MutableStateFlow(EqReading())
    internal val equalizerState: StateFlow<EqReading> = eqOutput.asStateFlow()

    internal fun selectEqualizer(expectedGeneration: Long, selection: EqSelection) =
        command { chooseEqualizer(expectedGeneration, selection) }

    // MediaPlayer, its listeners, provider I/O and all mutable session data live on one looper.
    private var session: Session? = null
    private val unplugged = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) pause()
        }
    }

    private val videoGate = LocalVideoStartGate()

    private fun headphoneOutputs(): Set<Int> = observedHeadphones().orEmpty()

    private fun observedHeadphones(): Set<Int>? = runCatching {
        audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).asSequence().filter { device ->
            device.type in setOf(
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID,
            ) || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                device.type in setOf(AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER))
        }.map { it.id }.toSet()
    }.getOrNull()

    /** Called on the audio worker after publishing a natural end, once per uninterrupted finish. */
    internal fun open(
        uri: Uri, label: String, deliberateStart: Boolean = false,
        generation: Long = 0, checkpoint: LocalPlaybackCheckpoint? = null,
        savedVideo: Boolean = false,
        onCompleted: (() -> Unit)? = null,
    ) {
        if (closed.get()) return
        val token = if (deliberateStart) sleepGate.tokenForDeliberateStart() else null
        val restoredOutputs = if (checkpoint != null || savedVideo) headphoneOutputs() else emptySet()
        val signal = CancellationSignal()
        source.getAndSet(signal)?.cancel()
        // Publish before a service can observe an old error/paused state during a retry.
        output.value = AudioState(title = label, preparing = true, generation = generation)
        worker.post {
            if (closed.get() || signal.isCanceled) return@post
            release()
            token?.let(sleepGate::permitDeliberateStart)
            output.value = AudioState(title = label, preparing = true, generation = generation)
            try {
                require(uri.scheme == ContentResolver.SCHEME_CONTENT && !uri.authority.isNullOrBlank())
                val next = Session(label, signal, generation, checkpoint, restoredOutputs, savedVideo, onCompleted)
                session = next
                next.publishEqualizerStandby()
                next.prepare(uri)
            } catch (_: Exception) {
                if (!signal.isCanceled) fail(label, generation)
            }
        }
    }

    fun play(deliberateStart: Boolean = false) {
        val videoTicket = if (picture == null) null else {
            if (!deliberateStart) return
            videoGate.request(observedHeadphones()) ?: return
        }
        val token = if (deliberateStart) sleepGate.tokenForDeliberateStart() else null
        command {
            if (picture != null && (!plan.ready || !picture.isValid)) return@command
            token?.let(sleepGate::permitDeliberateStart)
            if (!sleepGate.permitsAudio()) {
                pauseForSleep()
                return@command
            }
            val previousPosition = plan.positionMs
            if (!plan.play()) return@command
            if (plan.positionMs != previousPosition) player.seekTo(plan.positionMs, MediaPlayer.SEEK_CLOSEST)
            applyPlayback(videoTicket)
        }
    }

    /** Unlike toggle, a lifecycle pause always suppresses a pending autoplay. */
    fun pause() {
        if (picture != null) videoGate.cancel()
        command {
            plan.pause()
            applyPlayback()
        }
    }

    fun seekTo(positionMs: Long) = command { userSeek(positionMs) }

    // Never call applyPlayback here: a volume gesture is not a request for focus or playback.
    internal fun refreshGain() = command { applyGain() }

    /** Release a removed source, but leave the process engine available for the next selection. */
    fun stop() {
        if (closed.get()) return
        source.getAndSet(null)?.cancel()
        output.value = AudioState()
        worker.post {
            release()
            if (source.get() == null) output.value = AudioState()
        }
    }

    override fun close() = closeAfterRelease {}

    internal fun closeAfterRelease(afterRelease: () -> Unit) {
        if (!closed.compareAndSet(false, true)) return
        source.getAndSet(null)?.cancel()
        worker.post {
            release()
            output.value = AudioState()
            afterRelease()
            thread.quitSafely()
        }
    }

    /** No open(), seek(), focus acquisition or playback intent when toggling the picture. */
    internal fun showSavedPicture(generation: Long, target: Surface) = command {
        attachPicture(generation, target)
    }

    internal fun hideSavedPicture(target: Surface, afterDetach: () -> Unit) {
        val queued = worker.post {
            try {
                // Even a cancelled session may still own this surface until release() runs.
                session?.detachPicture(target)
            } finally {
                afterDetach()
            }
        }
        if (!queued) afterDetach()
    }

    private fun command(action: Session.() -> Unit) {
        if (!closed.get()) worker.post { session?.handle(action) }
    }

    private fun release() {
        val previous = session ?: return
        session = null
        previous.clearRestoreTimeout()
        previous.abandonFocus()
        previous.player.release()
        eqOutput.value = EqReading(selection = requestedEq, availability = if (requestedEq.bypass)
            EqAvailability.Bypassed else EqAvailability.WaitingForPlay)
    }

    private fun fail(label: String, generation: Long) {
        release()
        // Never put provider URIs, file paths or decoder diagnostics into the UI.
        output.value = AudioState(title = label, error = true, generation = generation)
    }

    private inner class Session(
        val label: String,
        val signal: CancellationSignal,
        private val generation: Long,
        private val checkpoint: LocalPlaybackCheckpoint?,
        private val restoredOutputs: Set<Int>,
        private val savedVideo: Boolean,
        private val onCompleted: (() -> Unit)?,
    ) {
        // A new video surface is not a play request, even after rotation.
        val plan = PlaybackPlan(initiallyRequested = picture == null)
        val player = MediaPlayer()
        private val equalizer = SessionEqualizer(::AndroidEqualizerBackend)
        private val localAudioForEq: Boolean get() = generation > 0L && picture == null && !savedVideo
        private var focus: AudioFocusRequest? = null
        private var confirmedPositionMs = 0L
        private var awaitingRestore = false
        private var firstStart = true
        private var pictureRatio: Float? = null
        private val route = SavedPictureRoute<Surface>(generation)

        fun attachPicture(request: Long, target: Surface) {
            if (!savedVideo || !plan.ready || resumeRejected || awaitingRestore || !target.isValid) return
            if (route.attach(request, target)) player.setSurface(target)
        }

        fun detachPicture(target: Surface) {
            if (!route.detach(target)) return
            try {
                player.setSurface(null)
            } catch (_: Exception) {
                // A broken decoder must release its target before the UI recycles it.
                if (closed.get() || signal.isCanceled) release() else fail(label, generation)
            }
        }

        private var resumeRejected = false
        private val restoreTimeout = Runnable { handle { if (awaitingRestore) rejectResume() } }

        fun clearRestoreTimeout() { worker.removeCallbacks(restoreTimeout) }

        private fun rejectResume() {
            awaitingRestore = false
            clearRestoreTimeout()
            resumeRejected = true
            plan.pause()
            plan.seek(0L)
            publish()
        }

        fun userSeek(position: Long) {
            if (awaitingRestore || resumeRejected || (checkpoint != null && !plan.ready)) return
            plan.seek(position)
            if (plan.atEnd) applyPlayback()
            else if (plan.ready && plan.durationMs > 0) {
                player.seekTo(plan.positionMs, MediaPlayer.SEEK_CLOSEST)
                publish()
            }
        }

        private val fade = CountdownFade()
        private val fadeTick = Runnable {
            handle {
                if (!sleepGate.permitsAudio()) pauseForSleep() else applyGain()
            }
        }

        private val progress = object : Runnable {
            override fun run() {
                val tick = this
                handle {
                    if (plan.isPlaying) {
                        if (!sleepGate.permitsAudio()) {
                            pauseForSleep()
                            return@handle
                        }
                        // Handler delays use uptime; catch up after suspension using elapsed time.
                        if (equalizer.lostControl()) {
                            eqOutput.value = EqReading(generation, requestedEq, EqAvailability.Unavailable)
                        }
                        if (fade.isDue(SystemClock.elapsedRealtime())) applyGain()
                        updatePosition()
                        worker.postDelayed(tick, PROGRESS_INTERVAL_MS)
                    }
                }
            }
        }

        fun handle(action: Session.() -> Unit) {
            // A released player can still have callbacks queued when a different file opens.
            if (session !== this || closed.get() || signal.isCanceled) return
            try {
                action()
            } catch (_: Exception) {
                fail(label, generation)
            }
        }

        fun prepare(uri: Uri) {
            if (picture != null || savedVideo) {
                check(LocalVideoPolicy.accepts(app.contentResolver.getType(uri)))
                signal.throwIfCanceled()
                if (picture != null) player.setSurface(picture)
            }
            player.setAudioAttributes(attributes)
            player.setOnErrorListener { _, _, _ ->
                handle { fail(label, generation) }
                true
            }
            player.setOnPreparedListener {
                handle {
                    val duration = player.duration.toLong()
                    plan.prepared(duration)
                    if (savedVideo) {
                        // A player prepared without a picture can report zero video dimensions.
                        // The aspect comes from the same descriptor inspected before preparation.
                        val streams = checkNotNull(player.trackInfo)
                        check(duration > 0L && pictureRatio != null &&
                            streams.any { it.trackType == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_VIDEO } &&
                            streams.any { it.trackType == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO })
                    }
                    if (picture != null) {
                        val tracks = checkNotNull(player.trackInfo)
                        pictureRatio = checkNotNull(LocalVideoPolicy.aspect(
                            player.videoWidth, player.videoHeight, duration,
                            tracks.any { it.trackType == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_VIDEO },
                            tracks.any { it.trackType == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO },
                        ))
                        plan.seek(LocalVideoPolicy.resumeAt(videoStartMs, duration))
                        if (!plan.atEnd) player.seekTo(plan.positionMs, MediaPlayer.SEEK_CLOSEST)
                    }
                    if (checkpoint != null) {
                        val position = checkpoint.verifiedPosition(duration)
                        if (position == null) {
                            rejectResume()
                            return@handle
                        }
                        if (position > 0L) {
                            plan.seek(position)
                            awaitingRestore = true
                            player.seekTo(position, MediaPlayer.SEEK_CLOSEST)
                            worker.postDelayed(restoreTimeout, 5_000L)
                            return@handle
                        }
                    } else if (picture == null && !plan.atEnd && plan.positionMs > 0) {
                        player.seekTo(plan.positionMs, MediaPlayer.SEEK_CLOSEST)
                    }
                    applyPlayback()
                }
            }
            player.setOnSeekCompleteListener {
                handle {
                    if (resumeRejected) return@handle
                    if (awaitingRestore) {
                        val actual = player.currentPosition.toLong()
                        if (actual <= 0L || actual >= plan.durationMs - 1_000L ||
                            kotlin.math.abs(actual - plan.positionMs) > 1_000L) {
                            rejectResume()
                            return@handle
                        }
                        awaitingRestore = false
                        clearRestoreTimeout()
                        plan.progress(actual)
                        confirmedPositionMs = plan.positionMs
                        applyPlayback()
                    } else updatePosition()
                }
            }
            player.setOnCompletionListener {
                // Give already-queued pause, seek and error events priority. A decoder can
                // also deliver an old EOF after a seek restarted this same player.
                val revision = plan.revision
                worker.post {
                    handle {
                        if (awaitingRestore || resumeRejected || !plan.isPlaying || player.isPlaying || !plan.complete(revision)) return@handle
                        confirmedPositionMs = plan.positionMs
                        abandonFocus()
                        publish()
                        if (!closed.get() && !signal.isCanceled) onCompleted?.invoke()
                    }
                }
            }

            // Use a descriptor only: never fall back to treating the URI as a path or URL.
            checkNotNull(app.contentResolver.openAssetFileDescriptor(uri, "r", signal)).use { file ->
                signal.throwIfCanceled()
                if (savedVideo) pictureRatio = inspectSavedVideo(file, signal)
                if (file.declaredLength < 0) {
                    player.setDataSource(file.fileDescriptor)
                } else {
                    player.setDataSource(file.fileDescriptor, file.startOffset, file.declaredLength)
                }
            }
            if (!signal.isCanceled) player.prepareAsync()
        }

        fun pauseForSleep() {
            plan.pause()
            if (plan.ready && focus != null) {
                if (player.isPlaying) player.pause()
                abandonFocus()
            }
            if (plan.ready) publish()
        }

        fun publishEqualizerStandby() {
            val status = when {
                requestedEq.bypass -> EqAvailability.Bypassed
                !localAudioForEq -> EqAvailability.Unavailable
                else -> EqAvailability.WaitingForPlay
            }
            eqOutput.value = EqReading(generation, requestedEq, status)
        }

        fun chooseEqualizer(expectedGeneration: Long, selection: EqSelection) {
            if (expectedGeneration != generation || !localAudioForEq || resumeRejected) return
            requestedEq = selection
            if (plan.isPlaying && focus != null && sleepGate.permitsAudio()) configureEqualizer()
            else publishEqualizerStandby()
        }

        private fun configureEqualizer() {
            val selection = requestedEq
            if (!localAudioForEq || selection.bypass || !sleepGate.permitsAudio()) {
                equalizer.close()
                publishEqualizerStandby()
                applyGain()
                return
            }
            // If there is already audio, turn it down before attaching the cut-only effect.
            // MediaPlayer's output volume is not a digital preamp inside the OEM processor.
            applyGain(EQ_OUTPUT_CUSHION)
            val id = try { player.audioSessionId } catch (_: RuntimeException) { 0 }
            val status = equalizer.configure(id, selection)
            eqOutput.value = EqReading(generation, selection, status)
            if (status != EqAvailability.Applied) applyGain()
        }

        fun applyGain(cushion: Float = 1f) {
            worker.removeCallbacks(fadeTick)
            gain.apply(plan.isPlaying && focus != null, sleepGate.permitsAudio()) { left, right ->
                val frame = fade.sample(SystemClock.elapsedRealtime(), sleepGate.gainDeadline)
                val scale = frame.factor * minOf(cushion, equalizer.outputCushion)
                player.setVolume(left * scale, right * scale)
                frame.delayMs?.let { worker.postDelayed(fadeTick, it) }
            }
        }

        fun applyPlayback(videoTicket: LocalVideoStartGate.Ticket? = null) {
            if (!plan.ready || awaitingRestore || resumeRejected) return
            if (plan.isPlaying) {
                if (!sleepGate.permitsAudio()) {
                    pauseForSleep()
                    return
                }
                if (takeFocus()) {
                    // Apply session EQ and current gain before the first frame, then recheck
                    // the existing sleep and output-route guards immediately before start.
                    configureEqualizer()
                    if (!sleepGate.permitsAudio()) {
                        pauseForSleep()
                        return
                    }
                    // A saved movie can spend time in the provider and two metadata readers.
                    // Do not begin on the speaker if the route was lost during that work.
                    if (firstStart && savedVideo && checkpoint == null &&
                        !SavedVideoPolicy.allowsFirstPlay(restoredOutputs, headphoneOutputs())
                    ) {
                        abandonFocus()
                        plan.pause()
                        firstStart = false // a subsequent explicit Play may use the new route
                        publish()
                        return
                    }
                    if (firstStart && restoredOutputs.isNotEmpty() && headphoneOutputs().none { it in restoredOutputs }) {
                        abandonFocus()
                        rejectResume()
                        return
                    }
                    if (picture != null && (!picture.isValid || closed.get() || signal.isCanceled ||
                        !videoGate.permits(videoTicket, observedHeadphones()))) {
                        plan.pause()
                        abandonFocus()
                        publish()
                        return
                    }
                    player.start()
                    firstStart = false
                    worker.postDelayed(progress, PROGRESS_INTERVAL_MS)
                } else {
                    plan.pause()
                }
            } else if (focus != null) {
                player.pause()
                abandonFocus()
            }
            publish()
        }

        private fun takeFocus(): Boolean {
            lateinit var request: AudioFocusRequest
            request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attributes)
                .setWillPauseWhenDucked(true)
                .setOnAudioFocusChangeListener({ change ->
                    // Explicit resume only: never restart behind a call or after leaving the app.
                    if (change < 0 && focus === request) handle {
                        plan.pause()
                        applyPlayback()
                    }
                }, worker)
                .build()
            if (audio.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
            focus = request
            val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            if (Build.VERSION.SDK_INT >= 33) {
                app.registerReceiver(unplugged, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                app.registerReceiver(unplugged, filter)
            }
            return true
        }

        fun abandonFocus() {
            worker.removeCallbacks(progress)
            worker.removeCallbacks(fadeTick)
            fade.reset()
            equalizer.close()
            publishEqualizerStandby()
            val request = focus ?: return
            focus = null
            try {
                app.unregisterReceiver(unplugged)
            } catch (_: IllegalArgumentException) {
                // Registration may itself have failed immediately after obtaining focus.
            }
            try {
                audio.abandonAudioFocusRequest(request)
            } catch (_: RuntimeException) {
                // An unavailable audio service must not prevent releasing the decoder.
            }
        }

        private fun updatePosition() {
            if (!plan.atEnd) {
                plan.progress(player.currentPosition.toLong())
                confirmedPositionMs = plan.positionMs
            }
            publish()
        }

        fun publish() {
            output.value = AudioState(label, plan.isPlaying && !awaitingRestore && !resumeRejected,
                plan.durationMs, plan.positionMs, preparing = awaitingRestore, generation = generation,
                resumeRejected = resumeRejected, confirmedPositionMs = confirmedPositionMs,
                pictureRatio = pictureRatio)
        }
    }
}

/** Control intent stays separate from decoder readiness so pause/seek survive asynchronous open. */
internal class PlaybackPlan(initiallyRequested: Boolean = true) {
    private var requested = initiallyRequested
    var revision = 0L
        private set
    var atEnd = false
        private set
    var ready = false
        private set
    var durationMs = 0L
        private set
    var positionMs = 0L
        private set
    val isPlaying get() = ready && requested

    fun prepared(duration: Long) {
        ready = true
        durationMs = duration.coerceAtLeast(0)
        if (durationMs > 0) seek(positionMs) else positionMs = 0
    }

    fun pause() {
        revision++
        requested = false
    }

    /** Repeated media-button PLAY events must not pause or restart a running session. */
    fun play(): Boolean {
        if (requested) return false
        toggle()
        return true
    }

    fun toggle() {
        revision++
        requested = !requested
        if (isPlaying && atEnd) {
            atEnd = false
            positionMs = 0
        }
    }

    fun seek(position: Long) {
        if (!ready) {
            positionMs = position.coerceAtLeast(0)
        } else if (durationMs > 0) {
            revision++
            positionMs = position.coerceIn(0, durationMs)
            atEnd = positionMs == durationMs
            if (atEnd) requested = false
        }
    }

    fun progress(position: Long) {
        // Late position/seek-complete events must not move a parked playhead.
        if (!atEnd) positionMs = position.coerceIn(0, durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE)
    }

    fun complete(expectedRevision: Long = revision): Boolean {
        if (!isPlaying || revision != expectedRevision) return false
        pause()
        atEnd = true
        positionMs = durationMs
        return true
    }
}
