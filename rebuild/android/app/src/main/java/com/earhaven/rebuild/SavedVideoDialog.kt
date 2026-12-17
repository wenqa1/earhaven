package com.earhaven.rebuild

import android.content.Context
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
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
                layout, model.palette, ratio, title = model.displayTitle(track),
                header = {
                    VideoWatchHeader(false, R.string.player_layout_exit_video,
                        options = { choosingLayout = true }, close = listenOnly)
                },
                lyrics = {
                    PlayerLyricsSpotlight(model, track, state.confirmedPositionMs, lyricsRevision, openLyrics)
                },
                controls = {
                    VideoWatchTransport(
                        model, state.isPlaying, ready = true, listenOnly = listenOnly,
                        toggle = { if (model.audio.state.value.generation == state.generation) toggle() },
                        afterSeek = {
                            SeekBar(track, state) { position ->
                                if (model.audio.state.value.generation == state.generation) model.seek(position)
                            }
                        },
                    )
                },
                picture = {
                    AndroidView(factory = { texture }, modifier = Modifier.matchParentSize(),
                        update = { it.keepScreenOn = state.isPlaying })
                },
            )
            if (choosingLayout) PlayerLayoutPicker(layout) { choosingLayout = false }
        }
    }
}
