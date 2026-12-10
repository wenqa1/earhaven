package com.lastwave.app.ui.player

import android.content.Context
import android.graphics.Canvas
import android.os.Build
import android.view.SurfaceControl
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.window.SurfaceSyncGroup
import androidx.annotation.OptIn
import androidx.annotation.RequiresApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import com.lastwave.app.R
import com.lastwave.app.playback.MusicPlayer
import com.lastwave.app.playback.PlayableTrack
import com.lastwave.app.playback.queueEntryId

@OptIn(UnstableApi::class)
@Composable
internal fun LocalVideoSurface(
    track: PlayableTrack,
    entryId: Long,
    musicPlayer: MusicPlayer,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
) {
    val deck by musicPlayer.localPlaybackDeck.collectAsStateWithLifecycle()
    val failedEntry by musicPlayer.localVideoPictureFailure.collectAsStateWithLifecycle()
    LaunchedEffect(musicPlayer, entryId) { musicPlayer.initializeLocalVideoDeck(entryId) }
    Box(modifier.background(Color.Black), contentAlignment = Alignment.Center) {
        val player = deck
        if (failedEntry == entryId) {
            UnavailableVideoPicture(track)
        } else if (player == null) {
            PlayerArtwork(track, Modifier.fillMaxSize(), corner = 0.dp)
        } else key(player, entryId) {
            var isCurrentEntry by remember { mutableStateOf(player.currentMediaItem?.queueEntryId == entryId) }
            var videoAspect by remember { mutableFloatStateOf(player.videoSize.displayAspect()) }
            var videoUnavailable by remember {
                mutableStateOf(isCurrentEntry && (player.playerError != null || player.currentTracks.cannotShowVideo()))
            }
            var hasPicture by remember { mutableStateOf(false) }
            DisposableEffect(player, entryId) {
                val listener = object : Player.Listener {
                    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                        isCurrentEntry = mediaItem?.queueEntryId == entryId
                        if (!isCurrentEntry) {
                            hasPicture = false
                            videoUnavailable = false
                        }
                    }

                    override fun onVideoSizeChanged(videoSize: VideoSize) {
                        videoAspect = videoSize.displayAspect()
                    }

                    override fun onTracksChanged(tracks: Tracks) {
                        if (player.currentMediaItem?.queueEntryId == entryId) {
                            videoUnavailable = tracks.cannotShowVideo()
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        if (player.currentMediaItem?.queueEntryId == entryId) videoUnavailable = true
                    }

                    override fun onRenderedFirstFrame() {
                        if (player.currentMediaItem?.queueEntryId == entryId) hasPicture = true
                    }
                }
                player.addListener(listener)
                onDispose { player.removeListener(listener) }
            }
            if (isCurrentEntry && videoUnavailable) {
                UnavailableVideoPicture(track)
            } else if (isCurrentEntry) {
                AndroidView(
                    factory = { context ->
                        val view = if (Build.VERSION.SDK_INT == Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                            Android14VideoSurface(context)
                        } else {
                            SurfaceView(context)
                        }
                        view.also { musicPlayer.setLocalVideoSurface(player, entryId, it) }
                    },
                    modifier = Modifier.aspectRatio(videoAspect),
                    onRelease = musicPlayer::clearLocalVideoSurface,
                    update = { it.keepScreenOn = isPlaying && hasPicture },
                )
                if (!hasPicture) PlayerArtwork(track, Modifier.fillMaxSize(), corner = 0.dp)
            }
        }
    }
}

@Composable
private fun UnavailableVideoPicture(track: PlayableTrack) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        PlayerArtwork(track, Modifier.fillMaxSize(), corner = 0.dp)
        Text(
            stringResource(R.string.local_video_picture_unavailable),
            modifier = Modifier.background(Color.Black.copy(alpha = 0.80f)).padding(12.dp),
            color = Color.White,
            textAlign = TextAlign.Center,
        )
    }
}

private fun VideoSize.displayAspect(): Float =
    (width * pixelWidthHeightRatio / height).takeIf { it.isFinite() && it > 0f } ?: (16f / 9f)

@OptIn(UnstableApi::class)
private fun Tracks.cannotShowVideo(): Boolean = !isEmpty && !isTypeSupported(C.TRACK_TYPE_VIDEO)

// Keep SurfaceView size changes in sync with Compose on Android 14 (androidx/media#1237).
@RequiresApi(34)
private class Android14VideoSurface(context: Context) : SurfaceView(context), SurfaceHolder.Callback {
    private var pendingSync: SurfaceSyncGroup? = null
    private val finishPendingSync = Runnable { finishSync() }

    init {
        holder.addCallback(this)
    }

    override fun surfaceCreated(holder: SurfaceHolder) = Unit

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        post {
            if (!isAttachedToWindow || !holder.surface.isValid || pendingSync != null) return@post
            val root = rootSurfaceControl ?: return@post
            val group = SurfaceSyncGroup("EarHaven video resize")
            if (!group.add(root) {}) {
                group.markSyncReady()
                return@post
            }
            pendingSync = group
            if (root.applyTransactionOnDraw(SurfaceControl.Transaction())) {
                postDelayed(finishPendingSync, 500L)
                invalidate()
            } else {
                finishSync()
            }
        }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        finishSync()
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        finishSync()
    }

    override fun onDetachedFromWindow() {
        finishSync()
        super.onDetachedFromWindow()
    }

    private fun finishSync() {
        if (pendingSync == null) return
        removeCallbacks(finishPendingSync)
        pendingSync?.markSyncReady()
        pendingSync = null
    }
}
