package com.lastwave.app.playback

import androidx.media3.common.Player
import com.google.common.truth.Truth.assertThat
import com.lastwave.app.data.generate.GeneratedTrack
import org.junit.Test

/**
 * The OriginOS music card only knows three loop modes and only notices a new
 * track by its media id; each test pins one rule of that translation.
 */
class OriginOsMusicCardTest {

    private val song = PlayableTrack(title = "Song", artist = "Artist", videoId = "abcdefghijk")
    private val salt = "test-install-salt"
    private val localFile = PlayableTrack(
        title = "Private file title",
        artist = "Private artist",
        playbackUrl = "content://media/external/audio/media/42",
        durationMs = 90_000L,
    )

    // --- loop mode ---------------------------------------------------------------

    @Test
    fun shuffleShowsAsRandomWhateverTheRepeatMode() {
        assertThat(OriginOsMusicCard.loopModeOf(shuffleEnabled = true, repeatMode = Player.REPEAT_MODE_ONE))
            .isEqualTo(OriginOsMusicCard.LOOP_MODE_RANDOM)
    }

    @Test
    fun repeatOneShowsAsSingle() {
        assertThat(OriginOsMusicCard.loopModeOf(shuffleEnabled = false, repeatMode = Player.REPEAT_MODE_ONE))
            .isEqualTo(OriginOsMusicCard.LOOP_MODE_SINGLE)
    }

    @Test
    fun repeatAllAndRepeatOffShowAsList() {
        assertThat(OriginOsMusicCard.loopModeOf(shuffleEnabled = false, repeatMode = Player.REPEAT_MODE_ALL))
            .isEqualTo(OriginOsMusicCard.LOOP_MODE_LIST)
        assertThat(OriginOsMusicCard.loopModeOf(shuffleEnabled = false, repeatMode = Player.REPEAT_MODE_OFF))
            .isEqualTo(OriginOsMusicCard.LOOP_MODE_LIST)
    }

    @Test
    fun everyLoopModeOfTheCardRoundTrips() {
        listOf(
            OriginOsMusicCard.LOOP_MODE_LIST,
            OriginOsMusicCard.LOOP_MODE_SINGLE,
            OriginOsMusicCard.LOOP_MODE_RANDOM,
        ).forEach { loopMode ->
            val (shuffleEnabled, repeatMode) = OriginOsMusicCard.playModesOf(loopMode)!!
            assertThat(OriginOsMusicCard.loopModeOf(shuffleEnabled, repeatMode)).isEqualTo(loopMode)
        }
    }

    @Test
    fun anUnknownLoopModeChangesNothing() {
        assertThat(OriginOsMusicCard.playModesOf(0)).isNull()
        assertThat(OriginOsMusicCard.playModesOf(4)).isNull()
    }

    // --- media ids ---------------------------------------------------------------

    @Test
    fun aNewQueueStartingAtTheSameIndexStillChangesTheMediaId() {
        val other = song.copy(title = "Other song", videoId = "kjihgfedcba")
        assertThat(OriginOsMusicCard.mediaIdOf(0, song, salt))
            .isNotEqualTo(OriginOsMusicCard.mediaIdOf(0, other, salt))
        val otherFile = localFile.copy(playbackUrl = "content://media/external/audio/media/43")
        assertThat(OriginOsMusicCard.mediaIdOf(0, localFile, salt))
            .isNotEqualTo(OriginOsMusicCard.mediaIdOf(0, otherFile, salt))
    }

    @Test
    fun aMediaIdOfTheCardPlaysTheQueueEntryAtItsIndex() {
        assertThat(OriginOsMusicCard.queueMediaIdOf(OriginOsMusicCard.mediaIdOf(12, song, salt))).isEqualTo("queue:12")
        assertThat(OriginOsMusicCard.queueMediaIdOf(OriginOsMusicCard.mediaIdOf(12, localFile, salt))).isEqualTo("queue:12")
    }

    @Test
    fun remoteTracksKeepTheirExistingMediaId() {
        assertThat(OriginOsMusicCard.mediaIdOf(0, song, salt))
            .isEqualTo("queue:0:${Integer.toHexString("abcdefghijk".hashCode())}")
    }

    @Test
    fun theSameLocalEntryKeepsTheSameMediaIdAcrossCalls() {
        assertThat(OriginOsMusicCard.mediaIdOf(3, localFile, salt))
            .isEqualTo(OriginOsMusicCard.mediaIdOf(3, localFile.copy(), salt))
    }

    @Test
    fun unresolvedRemoteEntriesAtTheSameIndexGetDifferentMediaIds() {
        val first = GeneratedTrack(name = "First unresolved", artist = "Shared artist").toPlayableTrack()
        val second = GeneratedTrack(name = "Second unresolved", artist = "Shared artist").toPlayableTrack()

        assertThat(first.videoId).isNull()
        assertThat(OriginOsMusicCard.mediaIdOf(0, first, salt))
            .isNotEqualTo(OriginOsMusicCard.mediaIdOf(0, second, salt))
        assertThat(OriginOsMusicCard.mediaIdOf(0, first, salt))
            .isEqualTo(OriginOsMusicCard.mediaIdOf(0, first.copy(), salt))
    }

    @Test
    fun localMediaIdsDoNotLeakTheLegacyTitleArtistHash() {
        val legacyHash = Integer.toHexString("Private file title|Private artist".hashCode())
        val mediaId = OriginOsMusicCard.mediaIdOf(0, localFile, salt)
        assertThat(mediaId).isNotEqualTo("queue:0:$legacyHash")
        assertThat(mediaId).doesNotContain("Private file title")
        assertThat(mediaId).doesNotContain("Private artist")
    }

    @Test
    fun localMediaIdsChangeWithTheInstallSalt() {
        assertThat(OriginOsMusicCard.mediaIdOf(0, localFile, salt))
            .isNotEqualTo(OriginOsMusicCard.mediaIdOf(0, localFile, "another-install-salt"))
    }

    @Test
    fun otherMediaIdsArePlayedAsTheyAre() {
        assertThat(OriginOsMusicCard.queueMediaIdOf("queue:3")).isEqualTo("queue:3")
        assertThat(OriginOsMusicCard.queueMediaIdOf("playlist:42")).isEqualTo("playlist:42")
        assertThat(OriginOsMusicCard.queueMediaIdOf("download:7")).isEqualTo("download:7")
    }

    // --- lyrics ------------------------------------------------------------------

    @Test
    fun lyricsOfTheLyricsScreenAreMatchedToTheTrackWhereverItIsInTheQueue() {
        assertThat(OriginOsMusicCard.trackKeyOf(song)).isEqualTo(OriginOsMusicCard.trackKeyOf(song.copy()))
        assertThat(OriginOsMusicCard.trackKeyOf(song))
            .isNotEqualTo(OriginOsMusicCard.trackKeyOf(song.copy(videoId = "kjihgfedcba")))
        assertThat(OriginOsMusicCard.trackKeyOf(song.copy(videoId = null))).isEqualTo("Song|Artist")
    }

    @Test
    fun syncedLinesBecomeWholeSongLrc() {
        val lines = listOf(
            com.lastwave.app.data.lyrics.LyricLine(timeMs = 5_230L, text = "First line"),
            com.lastwave.app.data.lyrics.LyricLine(timeMs = 65_004L, text = "Second\nline"),
        )
        assertThat(OriginOsMusicCard.lrcOf(lines))
            .isEqualTo("[00:05.23]First line\n[01:05.00]Second line")
    }

    @Test
    fun unsyncedLyricsAreNotSentAsLrc() {
        val plain = listOf(
            com.lastwave.app.data.lyrics.LyricLine(timeMs = 0L, text = "a"),
            com.lastwave.app.data.lyrics.LyricLine(timeMs = 0L, text = "b"),
        )
        assertThat(OriginOsMusicCard.lrcOf(plain)).isNull()
        assertThat(OriginOsMusicCard.lrcOf(emptyList())).isNull()
    }

    @Test
    fun cardLyricsOnlyOnVivoAndIqoo() {
        assertThat(OriginOsMusicCard.isSupportedDevice("vivo")).isTrue()
        assertThat(OriginOsMusicCard.isSupportedDevice("iQOO")).isTrue()
        assertThat(OriginOsMusicCard.isSupportedDevice("samsung")).isFalse()
    }
}
