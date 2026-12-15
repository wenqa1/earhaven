package com.earhaven.rebuild

import android.content.Context
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.earhaven.rebuild.audio.AudioController
import com.earhaven.rebuild.audio.AudioState

/** A picture output for the current decoder, not another player or playback session. */
private class SavedVideoTexture(
    context: Context, private val audio: AudioController, private val generation: Long,
) : TextureView(context), TextureView.SurfaceTextureListener {
    private var surface: Surface? = null

    init { surfaceTextureListener = this }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        val target = Surface(texture)
        surface = target
        audio.showSavedPicture(generation, target)
    }

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        val target = surface ?: return true
        surface = null
        audio.hideSavedPicture(target) {
            target.release()
            texture.release()
        }
        return false
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
}

@Composable
internal fun SavedVideoDialog(
    model: ListeningModel, track: Track, state: AudioState, ratio: Float,
    toggle: () -> Unit, layout: PlayerLayoutPreference, lyricsRevision: Int,
    openLyrics: () -> Unit, listenOnly: () -> Unit,
) {
    VideoRecentsPrivacy()
    val context = LocalContext.current
    val texture = remember(context, model.audio, state.generation) {
        SavedVideoTexture(context, model.audio, state.generation)
    }
    var choosingLayout by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        // Leave background audio to the existing lifecycle, service, focus and sleep gates.
        texture.alpha = 0f
        texture.keepScreenOn = false
        listenOnly()
    }
    Dialog(onDismissRequest = listenOnly, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = PlayerInk, contentColor = PlayerIvory) {
            PlayerVideoLayout(
                layout,
                header = {
                    SavedVideoHeader(model.displayTitle(track), layoutOptions = { choosingLayout = true }, listenOnly = listenOnly)
                },
                lyrics = {
                    PlayerLyricsSpotlight(model, track, state.confirmedPositionMs, lyricsRevision, openLyrics)
                },
                controls = {
                    SavedVideoTransport(model, track, state, toggle, listenOnly)
                },
                picture = {
                    AndroidView(factory = { texture }, modifier = Modifier.aspectRatio(ratio),
                        update = { it.keepScreenOn = state.isPlaying })
                },
            )
            if (choosingLayout) PlayerLayoutPicker(layout) { choosingLayout = false }
        }
    }
}


private val WatchControls = Color(0xFF141E2B)
private val WatchCapsule = RoundedCornerShape(24.dp)

@Composable
private fun SavedVideoHeader(title: String, layoutOptions: () -> Unit, listenOnly: () -> Unit) {
    val largeText = LocalDensity.current.fontScale >= 1.35f
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f).padding(vertical = 3.dp)) {
            Text(stringResource(R.string.video_title), color = PlayerMuted,
                style = MaterialTheme.typography.labelSmall, letterSpacing = .4.sp)
            Text(title, Modifier.semantics { heading() }, color = PlayerIvory,
                style = MaterialTheme.typography.titleMedium, fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Medium, maxLines = if (largeText) 2 else 1, overflow = TextOverflow.Ellipsis)
        }
        Row(Modifier.background(WatchControls, WatchCapsule)) {
            PlayerLayoutIcon(layoutOptions)
            IconButton(onClick = listenOnly, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Default.Close, stringResource(R.string.player_layout_exit_video), tint = PlayerIvory)
            }
        }
    }
}

@Composable
private fun SavedVideoTransport(
    model: ListeningModel, track: Track, state: AudioState, toggle: () -> Unit, listenOnly: () -> Unit,
) {
    Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), contentAlignment = Alignment.Center) {
        Surface(
            modifier = Modifier.widthIn(max = 680.dp).fillMaxWidth(),
            shape = WatchCapsule,
            color = WatchControls,
            contentColor = PlayerIvory,
            border = BorderStroke(1.dp, PlayerIvory.copy(alpha = .14f)),
        ) {
            Column(
                Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilledIconButton(
                        onClick = {
                            if (model.audio.state.value.generation == state.generation) toggle()
                        },
                        modifier = Modifier.size(48.dp),
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = PlayerAmber, contentColor = PlayerInk,
                        ),
                    ) {
                        Icon(if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            stringResource(if (state.isPlaying) R.string.pause else R.string.play))
                    }
                    Box(Modifier.weight(1f)) {
                        SeekBar(track, state) { position ->
                            if (model.audio.state.value.generation == state.generation) model.seek(position)
                        }
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    AppVolumeButton(model, tint = PlayerMuted)
                    OutlinedButton(
                        onClick = listenOnly,
                        modifier = Modifier.heightIn(min = 48.dp),
                        border = BorderStroke(1.dp, PlayerAmber.copy(alpha = .42f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = PlayerAmber),
                    ) {
                        Icon(Icons.Default.Headphones, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.video_listen))
                    }
                }
            }
        }
    }
}
