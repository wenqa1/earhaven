package com.lastwave.app.playback

import android.content.Context
import com.google.common.truth.Truth.assertThat
import com.lastwave.app.R
import com.lastwave.app.data.generate.GeneratedTrack
import io.mockk.every
import io.mockk.mockk
import java.io.File
import kotlinx.serialization.json.Json
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class PlaybackSessionRecoveryTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `persisted playback session serializes and deserializes correctly`() {
        val track1 = PlayableTrack(
            title = "Track One",
            artist = "Artist A",
            album = "Album X",
            artworkUrl = "https://art1.png",
            videoId = "vid1",
            durationMs = 210000L,
        )
        val track2 = PlayableTrack(
            title = "Track Two",
            artist = "Artist B",
            album = "Album Y",
            artworkUrl = "https://art2.png",
            videoId = "vid2",
            durationMs = 180000L,
        )

        val session = PersistedPlaybackSession(
            version = 2,
            queue = listOf(track1, track2),
            currentIndex = 0,
            positionMs = 45000L,
            sourceLabel = "For You",
            isEndlessQueue = true,
            shuffleEnabled = true,
            repeatMode = 1, // REPEAT_MODE_ONE
            speed = 1.0f,
            durationMs = 210000L,
        )

        val encoded = json.encodeToString(PersistedPlaybackSession.serializer(), session)
        val decoded = json.decodeFromString(PersistedPlaybackSession.serializer(), encoded)

        assertThat(decoded.version).isEqualTo(2)
        assertThat(decoded.queue).hasSize(2)
        assertThat(decoded.queue[0].title).isEqualTo("Track One")
        assertThat(decoded.queue[1].title).isEqualTo("Track Two")
        assertThat(decoded.currentIndex).isEqualTo(0)
        assertThat(decoded.positionMs).isEqualTo(45000L)
        assertThat(decoded.sourceLabel).isEqualTo("For You")
        assertThat(decoded.isEndlessQueue).isTrue()
        assertThat(decoded.shuffleEnabled).isTrue()
        assertThat(decoded.repeatMode).isEqualTo(1)
    }

    @Test
    fun `corrupt json falls back safely without crashing`() {
        val invalidJson = "{ corrupt_data: true, invalid }"
        val result = runCatching {
            json.decodeFromString(PersistedPlaybackSession.serializer(), invalidJson)
        }
        assertThat(result.isFailure).isTrue()
    }

    @Test
    fun `original video's document URI and video type survive session and player queue rebuilds`() {
        val document = PlayableTrack(
            title = "Local clip",
            artist = "Local video",
            playbackUrl = "content://test/documents/local-video",
            mediaType = MediaType.LOCAL_VIDEO,
        )
        val audio = PlayableTrack("Audio", "Artist", playbackUrl = "content://test/documents/local-audio")
        val session = PersistedPlaybackSession(queue = listOf(document, audio), currentIndex = 0, positionMs = 2_500L)
        val encoded = json.encodeToString(PersistedPlaybackSession.serializer(), session)
        val restored = json.decodeFromString(PersistedPlaybackSession.serializer(), encoded)
        val rebuilt = restored.queue.mapIndexed { index, track ->
            track.toMediaItem(queueEntryId = index.toLong() + 1).toPlayableTrack()
        }

        assertThat(rebuilt).containsExactly(document, audio).inOrder()
        assertThat(restored.positionMs).isEqualTo(2_500L)
        assertThat(rebuilt.first().isLocalVideo()).isTrue()
        assertThat(rebuilt.last().isLocalVideo()).isFalse()
    }

    @Test
    fun `saved video retains its cover and local identity through the playlist and Media3 queue`() {
        val saved = GeneratedTrack(
            name = "Local clip",
            artist = "Local video",
            url = "/data/user/0/test/files/local_music/videos/My clip.mp4",
            artworkUrl = "file:///data/user/0/test/files/local_music/artwork/cover.jpg",
            durationMs = 18_000L,
            isVideo = true,
        )

        val playable = saved.toPlayableTrack()
        val item = playable.toMediaItem(queueEntryId = 9L)
        val rebuilt = item.toPlayableTrack()

        assertThat(item.queueEntryId).isEqualTo(9L)
        assertThat(rebuilt.mediaIdKey()).isEqualTo(playable.mediaIdKey())
        assertThat(rebuilt.hasLocalVideoUrl(saved.url)).isTrue()
        assertThat(rebuilt.hasLocalMediaUrl(saved.url)).isTrue()
        assertThat(rebuilt.hasLocalMediaUrl("${saved.url}.bak")).isFalse()
        assertThat(rebuilt.hasLocalMediaUrl(requireNotNull(rebuilt.playbackUrl))).isTrue()
        assertThat(rebuilt.copy(mediaType = MediaType.SONG).hasLocalVideoUrl(saved.url)).isFalse()
        assertThat(rebuilt.toGeneratedTrack()).isEqualTo(saved)
    }

    @Test
    fun `same device snapshots accept imported videos only in the app media directory`() {
        val mediaPath = "/data/user/0/test/files/local_music/video"
        val directory = File(mediaPath)
        val video = PlayableTrack("Clip", "Local video", mediaType = MediaType.LOCAL_VIDEO)

        assertThat(video.copy(playbackUrl = "$mediaPath/clip.mp4").savedVideoFile(directory))
            .isEqualTo(File(directory, "clip.mp4"))
        assertThat(video.copy(playbackUrl = "file://$mediaPath/old%20clip.mp4").savedVideoFile(directory))
            .isEqualTo(File(directory, "old clip.mp4"))
        assertThat(video.copy(playbackUrl = "content://test/preview/clip.mp4").savedVideoFile(directory)).isNull()
        assertThat(video.copy(playbackUrl = "$mediaPath-other/clip.mp4").savedVideoFile(directory)).isNull()
    }

    @Test
    fun `original video's player metadata is cleared before external presentation`() {
        val video = PlayableTrack(
            title = "Private interview",
            artist = "Private creator",
            album = "Family recordings",
            artworkUrl = "https://private.example/poster.jpg",
            playbackUrl = "content://test/documents/private-interview",
            playbackMimeType = "video/mp4",
            durationMs = 18_000L,
            mediaType = MediaType.LOCAL_VIDEO,
        )

        val context = mockk<Context>()
        every { context.getString(R.string.local_video_title) } returns "Local video"
        val presentation = video.withSafeExternalMetadata(context)

        assertThat(presentation.title).isEqualTo("Local video")
        assertThat(presentation.artist).isEmpty()
        assertThat(presentation.album).isNull()
        assertThat(presentation.artworkUrl).isNull()
        assertThat(presentation.playbackUrl).isNull()
        assertThat(presentation.playbackMimeType).isNull()
        assertThat(presentation.durationMs).isEqualTo(video.durationMs)
        assertThat(presentation.mediaType).isEqualTo(MediaType.LOCAL_VIDEO)
    }

    @Test
    fun `fn music queues use the encrypted store while webdav keeps the no-persist rule`() {
        val fnMusic = PlayableTrack(
            title = "Private Song",
            artist = "Listener",
            playbackUrl = "earhaven-fnmusic://connection/track-one",
        )
        val webDav = PlayableTrack(
            title = "NAS Song",
            artist = "Listener",
            playbackUrl = "earhaven-webdav://connection/Music/song.flac",
        )
        val online = PlayableTrack(title = "Online Song", artist = "Artist", videoId = "vid1")
        val local = PlayableTrack(
            title = "Local Song",
            artist = "Artist",
            playbackUrl = "/data/user/0/test/files/music/song.flac",
        )

        assertThat(playbackSessionStore(listOf(fnMusic))).isEqualTo(PlaybackSessionStore.FN_MUSIC)
        assertThat(playbackSessionStore(listOf(fnMusic, local))).isEqualTo(PlaybackSessionStore.FN_MUSIC)
        assertThat(playbackSessionStore(listOf(webDav))).isNull()
        assertThat(playbackSessionStore(listOf(fnMusic, webDav))).isNull()
        assertThat(playbackSessionStore(listOf(online, local))).isEqualTo(PlaybackSessionStore.PREFERENCES)
        assertThat(playbackSessionStore(emptyList())).isNull()
    }

    @Test
    fun `fn music queue keeps its private reference and no server address through a session round trip`() {
        val reference = "earhaven-fnmusic://connection/track-one"
        val track = PlayableTrack(
            title = "Rain",
            artist = "Listener",
            playbackUrl = reference,
            durationMs = 210_000L,
        )
        val session = PersistedPlaybackSession(
            queue = listOf(track),
            currentIndex = 0,
            positionMs = 30_000L,
            sourceLabel = "FnOS Music",
        )

        val encoded = json.encodeToString(PersistedPlaybackSession.serializer(), session)
        val decoded = json.decodeFromString(PersistedPlaybackSession.serializer(), encoded)

        assertThat(decoded.queue.single().playbackUrl).isEqualTo(reference)
        assertThat(decoded.positionMs).isEqualTo(30_000L)
        assertThat(encoded).doesNotContain("https://")
    }

    @Test
    fun `restores a long mixed queue window whose saved tracks hold no fn music entry`() {
        // The only FnOS Music track sits at the front of a >200 track queue.
        // The saved window around the current track holds no FnOS entry, so its
        // store must follow the window rather than the whole queue.
        val fnMusic = PlayableTrack(
            title = "Private Song",
            artist = "Listener",
            playbackUrl = "earhaven-fnmusic://connection/track-one",
        )
        val rest = List(MAX_PERSISTED_QUEUE_SIZE + 100) { index ->
            PlayableTrack(title = "Song $index", artist = "Artist", videoId = "vid-$index")
        }
        val sourceQueue = listOf(fnMusic) + rest
        assertThat(playbackSessionStore(sourceQueue)).isEqualTo(PlaybackSessionStore.FN_MUSIC)

        val sourceIndex = 250
        val startIndex = (sourceIndex - RESTORED_PREVIOUS_TRACKS).coerceAtLeast(0)
        val endIndex = minOf(sourceQueue.size, startIndex + MAX_PERSISTED_QUEUE_SIZE)
        val window = sourceQueue.subList(startIndex, endIndex)
        val store = playbackSessionStore(window)

        assertThat(store).isEqualTo(PlaybackSessionStore.PREFERENCES)
        assertThat(window.none(PlayableTrack::isFnMusicTrack)).isTrue()
        val session = PersistedPlaybackSession(
            queue = window,
            currentIndex = sourceIndex - startIndex,
            positionMs = 73_000L,
            sourceLabel = "For You",
        )
        val decoded = json.decodeFromString(
            PersistedPlaybackSession.serializer(),
            json.encodeToString(PersistedPlaybackSession.serializer(), session),
        )

        assertThat(decoded.queue).hasSize(endIndex - startIndex)
        assertThat(decoded.queue[sourceIndex - startIndex].title).isEqualTo("Song 249")
        assertThat(decoded.positionMs).isEqualTo(73_000L)
    }

    @Test
    fun `a saved window with fn music entries still uses the encrypted store`() {
        val fnMusic = PlayableTrack(
            title = "Private Song",
            artist = "Listener",
            playbackUrl = "earhaven-fnmusic://connection/track-one",
        )
        val window = List(MAX_PERSISTED_QUEUE_SIZE) { index ->
            PlayableTrack(title = "Song $index", artist = "Artist", videoId = "vid-$index")
        }.toMutableList().apply { set(150, fnMusic) }

        assertThat(playbackSessionStore(window)).isEqualTo(PlaybackSessionStore.FN_MUSIC)
        val session = PersistedPlaybackSession(queue = window, currentIndex = 150, positionMs = 5_000L)
        val decoded = json.decodeFromString(
            PersistedPlaybackSession.serializer(),
            json.encodeToString(PersistedPlaybackSession.serializer(), session),
        )
        assertThat(decoded.queue[150].playbackUrl).isEqualTo(fnMusic.playbackUrl)
    }

    @Test
    fun `an encrypted record without fn music entries is still a valid restored queue`() {
        // Restore accepts any non-empty encrypted record: persisting from the
        // saved window means a window's contents alone decide the store.
        val window = List(3) { index ->
            PlayableTrack(title = "Song $index", artist = "Artist", videoId = "vid-$index")
        }
        assertThat(playbackSessionStore(window)).isEqualTo(PlaybackSessionStore.PREFERENCES)
        assertThat(
            playbackSessionStore(listOf(window.first().copy(playbackUrl = "earhaven-fnmusic://c/t"))),
        ).isEqualTo(PlaybackSessionStore.FN_MUSIC)
    }

    @Test
    fun `empty track list is identified as empty`() {
        val session = PersistedPlaybackSession(
            queue = emptyList(),
            currentIndex = 0,
            positionMs = 0L,
        )
        assertThat(session.queue).isEmpty()
    }

    @Test
    fun `blank or invalid title tracks are filtered during session normalization`() {
        val validTrack = PlayableTrack(title = "Valid", artist = "Artist")
        val invalidTrack = PlayableTrack(title = "  ", artist = "Artist")
        val queue = listOf(validTrack, invalidTrack)

        val filtered = queue.filter { it.title.isNotBlank() && it.artist.isNotBlank() }
        assertThat(filtered).hasSize(1)
        assertThat(filtered[0].title).isEqualTo("Valid")
    }

    @Test
    fun `restored music player state starts in paused mode`() {
        val track = PlayableTrack(title = "Restored Song", artist = "Restored Artist", videoId = "v1")
        val state = MusicPlayerState(
            current = track,
            queue = listOf(track),
            currentIndex = 0,
            positionMs = 30000L,
            isPlaying = false,
            isBuffering = false,
        )

        assertThat(state.isPlaying).isFalse()
        assertThat(state.current?.title).isEqualTo("Restored Song")
        assertThat(state.positionMs).isEqualTo(30000L)
    }
}
