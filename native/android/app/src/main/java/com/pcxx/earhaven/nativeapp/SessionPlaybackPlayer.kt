package com.pcxx.earhaven.nativeapp

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.pcxx.earhaven.nativeapp.domain.AudioItem
import com.pcxx.earhaven.nativeapp.domain.PlaybackStatus
import java.io.File

internal fun playbackMetadata(item: AudioItem): MediaMetadata = MediaMetadata.Builder()
    .setTitle(item.title)
    .setArtist(item.artist.takeIf(String::isNotBlank))
    .setArtworkUri(item.artworkPath?.let { Uri.fromFile(File(it)) })
    .build()

/** Presents the service queue to MediaSession. ExoPlayer opens only the source resolved for the selection. */
@UnstableApi
internal class SessionPlaybackPlayer(player: Player, private val engine: AndroidPlaybackEngine) :
    ForwardingSimpleBasePlayer(player) {
    private var cachedQueue = emptyList<AudioItem>()
    private var cachedPlaylist = emptyList<MediaItemData>()

    fun refresh() = invalidateState()

    override fun getState(): State {
        val underlying = super.getState()
        val snapshot = engine.snapshot
        val currentIndex = snapshot.queue.indexOfFirst { it.id == snapshot.current?.id }
        val canNavigate = currentIndex >= 0 && !engine.waitingForSource
        val seekCurrent = snapshot.canSeek
        val commands = Player.Commands.Builder()
            .addAllReadOnlyCommands()
            .addAll(Player.COMMAND_PLAY_PAUSE, Player.COMMAND_STOP, Player.COMMAND_RELEASE)
            .addIf(Player.COMMAND_CHANGE_MEDIA_ITEMS, snapshot.canEditQueue)
            .addIf(Player.COMMAND_SEEK_TO_DEFAULT_POSITION, seekCurrent)
            .addIf(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, seekCurrent)
            .addIf(Player.COMMAND_SEEK_TO_PREVIOUS, canNavigate && currentIndex > 0)
            .addIf(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, canNavigate && currentIndex > 0)
            .addIf(Player.COMMAND_SEEK_TO_NEXT, canNavigate && currentIndex < snapshot.queue.lastIndex)
            .addIf(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, canNavigate && currentIndex < snapshot.queue.lastIndex)
            .build()
        val state = underlying.buildUpon()
            .setAvailableCommands(commands)
            .setMaxSeekToPreviousPositionMs(Long.MAX_VALUE)
        if (currentIndex < 0) {
            return state.setPlaylist(emptyList())
                .setCurrentMediaItemIndex(C.INDEX_UNSET)
                .setPlaybackState(Player.STATE_IDLE)
                .setPlayWhenReady(snapshot.playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                .setIsLoading(false)
                .build()
        }

        if (cachedQueue != snapshot.queue) {
            cachedQueue = snapshot.queue
            cachedPlaylist = snapshot.queue.map(::mediaItemData)
        }
        val current = snapshot.queue[currentIndex]
        val playlist = if (!snapshot.preparing && snapshot.durationMs > 0L && snapshot.durationMs != current.durationMs) {
            cachedPlaylist.toMutableList().apply { this[currentIndex] = mediaItemData(current, snapshot.durationMs) }
        } else {
            cachedPlaylist
        }
        state.setPlaylist(playlist).setCurrentMediaItemIndex(currentIndex)
        if (engine.waitingForSource) {
            state.setPlaybackState(Player.STATE_BUFFERING)
                .setPlayWhenReady(snapshot.playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                .setPlayerError(null)
                .setIsLoading(true)
                .setContentPositionMs(snapshot.positionMs)
        } else if (snapshot.status == PlaybackStatus.ENDED) {
            state.setPlaybackState(Player.STATE_ENDED).setIsLoading(false)
        }
        return state.build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        engine.setPlaying(playWhenReady)
        return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> {
        engine.stop()
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        when {
            seekCommand == Player.COMMAND_SEEK_TO_PREVIOUS ||
                seekCommand == Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> engine.step(-1)
            seekCommand == Player.COMMAND_SEEK_TO_NEXT ||
                seekCommand == Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> engine.step(1)
            seekCommand == Player.COMMAND_SEEK_TO_DEFAULT_POSITION -> engine.seek(0L)
            seekCommand == Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM -> engine.seek(positionMs)
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleMoveMediaItems(fromIndex: Int, toIndex: Int, newIndex: Int): ListenableFuture<*> {
        engine.move(fromIndex, toIndex, newIndex)
        return Futures.immediateVoidFuture()
    }

    override fun handleSetMediaItems(mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long) =
        Futures.immediateVoidFuture()

    override fun handleAddMediaItems(index: Int, mediaItems: List<MediaItem>) = Futures.immediateVoidFuture()

    override fun handleReplaceMediaItems(fromIndex: Int, toIndex: Int, mediaItems: List<MediaItem>) =
        Futures.immediateVoidFuture()

    override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int) = Futures.immediateVoidFuture()

    private fun mediaItemData(item: AudioItem, durationMs: Long = item.durationMs): MediaItemData =
        MediaItemData.Builder(item.id)
            .setMediaItem(MediaItem.Builder().setMediaId(item.id).setMediaMetadata(playbackMetadata(item)).build())
            .setDurationUs(if (durationMs > 0L) Util.msToUs(durationMs) else C.TIME_UNSET)
            .setIsSeekable(true)
            .build()
}
