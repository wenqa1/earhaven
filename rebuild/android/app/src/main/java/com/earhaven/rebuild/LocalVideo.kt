package com.earhaven.rebuild

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.SurfaceTexture
import android.net.Uri
import android.os.Build
import android.view.Surface as VideoSurface
import android.view.TextureView
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.earhaven.rebuild.audio.AudioController
import com.earhaven.rebuild.audio.AudioState

private class LocalMp4Picker : ActivityResultContracts.GetContent() {
    override fun createIntent(context: Context, input: String): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

@Composable
internal fun rememberLocalVideoPicker(model: ListeningModel): () -> Unit {
    val picker = rememberLauncherForActivityResult(remember { LocalMp4Picker() }) { uri ->
        if (uri != null) model.showLocalVideo(uri)
    }
    return {
        try {
            picker.launch("video/mp4")
        } catch (_: ActivityNotFoundException) {
            model.notice = R.string.video_unavailable
        } catch (_: SecurityException) {
            model.notice = R.string.video_unavailable
        }
    }
}

/**
 * Only in process memory. The transient URI is never added to the library, queue,
 * checkpoint, system session, log or saved instance state. Only the UI owns a texture.
 */
internal class LocalVideoClip(
    private val uri: Uri, private var sleepDeadline: Long?, private val gain: ListeningGain,
) {
    var engine by mutableStateOf<AudioController?>(null)
        private set
    private var position = 0L
    private var dismissed = false

    fun attach(context: Context, surface: VideoSurface): AudioController? {
        if (dismissed) return null
        engine?.let { park(it) }
        val decoder = AudioController(context.applicationContext, gain, surface, position)
        decoder.setSleepDeadline(sleepDeadline)
        engine = decoder
        decoder.open(uri, "")
        return decoder
    }

    private fun park(decoder: AudioController) {
        decoder.pause()
        val state = decoder.state.value
        if (!state.preparing && !state.error && state.durationMs > 0) position = state.positionMs
    }

    fun detach(decoder: AudioController) {
        if (engine === decoder) {
            park(decoder)
            engine = null
        }
    }

    fun pause() { engine?.pause() }

    fun sleepExpired() {
        sleepDeadline?.let { engine?.consumeSleepDeadline(it) }
        sleepDeadline = null
        pause()
    }

    fun dismiss() {
        dismissed = true
        pause()
    }
}

private class VideoTexture(context: Context, private val clip: LocalVideoClip, private val lifecycle: Lifecycle) :
    TextureView(context), TextureView.SurfaceTextureListener, DefaultLifecycleObserver {
    private var binding: Pair<AudioController, VideoSurface>? = null

    init {
        alpha = 0f
        surfaceTextureListener = this
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        lifecycle.addObserver(this)
    }

    override fun onDetachedFromWindow() {
        lifecycle.removeObserver(this)
        alpha = 0f
        super.onDetachedFromWindow()
    }

    // Hide the texture synchronously, leaving the neutral black backing. In particular
    // don't wait for Compose to recompose or for a slow decoder to finish pausing.
    override fun onPause(owner: LifecycleOwner) {
        alpha = 0f
        keepScreenOn = false
    }

    override fun onResume(owner: LifecycleOwner) { alpha = 1f }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        val surface = VideoSurface(texture)
        val player = clip.attach(context, surface)
        if (player == null) surface.release() else binding = player to surface
    }

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        val (player, surface) = binding ?: return true
        binding = null
        clip.detach(player)
        // The worker may still be unwinding a provider read. Do not recycle the
        // surface while the decoder is using it, or block the main thread waiting.
        player.closeAfterRelease {
            surface.release()
            texture.release()
        }
        return false
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
}

/** Only suppress the OS task snapshot, not foreground screenshots or screen sharing. */
@Composable
internal fun VideoRecentsPrivacy() {
    if (Build.VERSION.SDK_INT < 33) return
    val activity = LocalActivity.current ?: return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(activity, lifecycle) {
        var presented = true
        val observer = object : DefaultLifecycleObserver {
            override fun onResume(owner: LifecycleOwner) {
                if (Build.VERSION.SDK_INT >= 33) activity.setRecentsScreenshotEnabled(!presented)
                if (!presented) owner.lifecycle.removeObserver(this)
            }
        }
        activity.setRecentsScreenshotEnabled(false)
        lifecycle.addObserver(observer)
        onDispose {
            // A watch sheet may dismiss on pause. Keep the task redacted until the
            // host next resumes rather than enabling capture mid-transition.
            presented = false
            if (lifecycle.currentState == Lifecycle.State.RESUMED) {
                lifecycle.removeObserver(observer)
                if (Build.VERSION.SDK_INT >= 33) activity.setRecentsScreenshotEnabled(true)
            }
        }
    }
}

@Composable
internal fun LocalVideoDialog(
    model: ListeningModel, clip: LocalVideoClip, layout: PlayerLayoutPreference, close: () -> Unit,
) {
    VideoRecentsPrivacy()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var choosingLayout by remember { mutableStateOf(false) }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val decoder = clip.engine
        val state = decoder?.state?.collectAsStateWithLifecycle()?.value ?: AudioState(preparing = true)
        var scrub by remember(decoder) { mutableStateOf<Float?>(null) }
        Surface(Modifier.fillMaxSize(), color = PlayerInk, contentColor = PlayerIvory) {
            PlayerVideoLayout(
                layout,
                header = {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.video_title), modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.titleMedium)
                        PlayerLayoutIcon { choosingLayout = true }
                        AppVolumeButton(model, tint = PlayerMuted)
                        IconButton(onClick = close, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.Default.Close, stringResource(R.string.video_close))
                        }
                    }
                },
                lyrics = { PlayerLyricsSpotlight(model, null, 0L, 0) },
                picture = {
                    // No preset key: in-place geometry changes keep this transient decoder bound.
                    AndroidView(factory = { VideoTexture(it, clip, lifecycle) },
                        update = { it.keepScreenOn = state.isPlaying && lifecycle.currentState == Lifecycle.State.RESUMED },
                        modifier = Modifier.aspectRatio(state.pictureRatio ?: (16f / 9f)))
                    if (state.preparing) CircularProgressIndicator(color = PlayerAmber)
                    if (state.error) Text(stringResource(R.string.video_unavailable),
                        modifier = Modifier.background(Color.Black).padding(20.dp), color = Color.White)
                },
                controls = {
                    if (!state.error) {
                        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                val ready = decoder != null && state.pictureRatio != null && !state.preparing
                                FilledIconButton(
                                    onClick = {
                                        if (state.isPlaying) decoder?.pause()
                                        else if (lifecycle.currentState == Lifecycle.State.RESUMED && clip.engine === decoder) {
                                            decoder?.play(deliberateStart = true)
                                        }
                                    },
                                    enabled = ready, modifier = Modifier.size(48.dp),
                                    colors = IconButtonDefaults.filledIconButtonColors(
                                        containerColor = PlayerAmber, contentColor = PlayerInk,
                                    ),
                                ) {
                                    Icon(if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                        stringResource(if (state.isPlaying) R.string.pause else R.string.play))
                                }
                                val seek = stringResource(R.string.seek)
                                val duration = state.durationMs.coerceAtLeast(1)
                                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                                    PlayerScrubber(
                                        value = scrub ?: (state.positionMs.toFloat() / duration).coerceIn(0f, 1f),
                                        onValueChange = { scrub = it },
                                        onValueChangeFinished = {
                                            scrub?.let { decoder?.seekTo((it * duration).toLong()) }
                                            scrub = null
                                        },
                                        enabled = ready,
                                        modifier = Modifier.fillMaxWidth().semantics { contentDescription = seek },
                                    )
                                    Text(timeLabel(scrub?.let { (it * duration).toLong() } ?: state.positionMs) +
                                        " / " + timeLabel(state.durationMs),
                                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"))
                                }
                            }
                            Text(stringResource(R.string.video_hint), modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                                style = MaterialTheme.typography.labelMedium, color = PlayerMuted)
                        }
                    }
                },
            )
            if (choosingLayout) PlayerLayoutPicker(layout) { choosingLayout = false }
        }
    }
}
