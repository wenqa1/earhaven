package com.lastwave.app.data.playlist

import android.content.Context
import android.content.SharedPreferences
import com.lastwave.app.data.generate.GeneratedTrack
import com.lastwave.app.data.generate.toStored
import com.lastwave.app.data.local.db.SavedPlaylistDao
import com.lastwave.app.data.local.db.SavedPlaylistEntity
import com.lastwave.app.data.localmusic.videoAudioDirectory
import com.lastwave.app.data.music.InnerTubeMusicApi
import com.lastwave.app.util.FileExportHelper
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Regression tests for the public-mirror fallback in
 * [PlaylistRepository.getAll] that served a stale Downloads JSON snapshot
 * whenever a Room read failed.
 *
 * Root cause: on ANY transient DAO failure the catch block fell through to
 * `loadPlaylistsFromPublicMirror()` (restoreIfDatabaseEmpty() returns 0 for a
 * non-empty database, which is the normal case), so callers that make
 * decisions from that list received a partial, lagging picture:
 *  - YtMusicSyncManager's orphan sweep deleted the user's YouTube mirrors for
 *    every playlist merely missing from the stale snapshot ("sometimes delete
 *    playlist"), then recreated them as duplicates;
 *  - ensureLikedSongs() created a second local Liked Songs row per stale read,
 *    each of which reconcile() then mirrored as its own remote playlist
 *    ("liking a song makes unlimited playlists");
 *  - save()/import dedupe saw "no existing playlist" and stacked siblings
 *    ("creating duplicate playlists");
 *  - merge baselines computed from the stale list pulled/pushed phantom songs
 *    ("it adds songs", "not syncing perfectly").
 *
 *  * A failed read must fail loudly (display callers already catch it) instead of
 * silently lying with lagging data.
 */
class PlaylistRepositoryReadFailureTest {

    @get:Rule val files = TemporaryFolder()

    private lateinit var dao: SavedPlaylistDao
    private lateinit var fileExportHelper: FileExportHelper
    private lateinit var publicMirror: PlaylistPublicMirror
    private lateinit var repository: PlaylistRepository

    private val playlistEntity = SavedPlaylistEntity(
        id = 1L,
        title = "Chill",
        subtitle = "Custom playlist",
        mode = "custom",
        tracksJson = "[]",
        createdAtMillis = 100L,
    )

    @Before
    fun setUp() {
        dao = mockk(relaxed = true)
        fileExportHelper = mockk(relaxed = true)
        every { fileExportHelper.playlistMirrorSigningSecret() } returns "test-install-secret"
        publicMirror = mockk(relaxed = true)
        repository = newRepository(publicMirror)
    }

    /** SharedPreferences that keeps writes in memory, so the install secret round-trips. */
    private fun memorySharedPreferences(): SharedPreferences {
        val values = mutableMapOf<String, String?>()
        val editor = mockk<SharedPreferences.Editor>(relaxed = true)
        every { editor.putString(any(), any()) } answers {
            values[firstArg()] = secondArg()
            editor
        }
        every { editor.remove(any()) } answers {
            values.remove(firstArg())
            editor
        }
        val prefs = mockk<SharedPreferences>(relaxed = true)
        every { prefs.getString(any(), any()) } answers { values[firstArg()] ?: secondArg() }
        every { prefs.edit() } returns editor
        return prefs
    }

    private fun newRepository(mirror: PlaylistPublicMirror): PlaylistRepository =
        PlaylistRepository(
            dao = dao,
            fileExportHelper = fileExportHelper,
            exportEvents = mockk(relaxed = true),
            publicMirror = mirror,
            innerTube = mockk<InnerTubeMusicApi>(relaxed = true),
            context = mockk<Context> { every { filesDir } returns files.root },
        )

    /** Transient failure (e.g. the locked database a sync write leaves behind)
     *  must surface as the real failure — never as a stale mirror snapshot. */
    @Test
    fun transientReadFailureThrowsInsteadOfServingStaleMirror() = runTest {
        coEvery { dao.getAll() } throws IllegalStateException("database locked")
        coEvery { fileExportHelper.readPlaylistRecoverySnapshot<PlaylistMirrorFile>(any(), any(), any()) } answers {
            Result.success(firstArg<(String) -> PlaylistMirrorFile?>()(STALE_MIRROR_JSON))
        }

        val failure = runCatching { repository.getAll() }.exceptionOrNull()

        assertTrue("expected the Room failure to surface", failure is IllegalStateException)
    }

    @Test
    fun videoArtworkRefreshKeepsPlaylistOrderAndUpdatesOnlyMatchingVideo() = runBlocking<Unit> {
        val video = GeneratedTrack("Clip", "Artist", url = "/private/clip.mp4", isVideo = true)
        val sameTitle = video.copy(url = "/private/another.mp4")
        val audio = video.copy(isVideo = false)
        val original = listOf(sameTitle, video.copy(url = "file://${video.url}"), audio, video)
        val current = playlistEntity.copy(mode = "local", tracksJson = Json.encodeToString(original.map { it.toStored() }))
        val updated = video.copy(artworkUrl = "file:///private/cover.jpg")
        val expected = listOf(sameTitle, original[1].copy(artworkUrl = updated.artworkUrl), audio, updated)
        coEvery { dao.getNewestByMode("local") } returns current
        coEvery { dao.getAll() } returns listOf(current)

        repository.saveLocalVideoCover(updated, addIfMissing = false)

        coVerify(exactly = 1) {
            dao.saveTrackLists(listOf(current to Json.encodeToString(expected.map { it.toStored() })), null)
        }
    }

    @Test
    fun clearingPlaylistsReplacesExistingPrivateRecoverySnapshots() = runBlocking {
        val directory = File(files.root, "playlist-mirror").apply { mkdirs() }
        val primary = File(directory, "lastwave-playlists.json").apply { writeText(STALE_MIRROR_JSON) }
        val recovery = File(directory, "lastwave-playlists-recovery.json").apply { writeText(STALE_MIRROR_JSON) }
        val exporter = FileExportHelper(
            mockk<Context> {
                every { filesDir } returns files.root
                every { getSharedPreferences(any(), any()) } returns memorySharedPreferences()
            },
        )
        val mirror = PlaylistPublicMirror(dao, exporter)
        coEvery { dao.getAll() } returns emptyList()
        coEvery { dao.clear() } returns Unit
        coEvery { dao.upsertAll(any()) } returns Unit

        assertEquals(1, mirror.restoreIfDatabaseEmpty())
        mirror.clearLibrary()
        assertEquals(0, mirror.playlistCount(primary.readText()))
        assertEquals(0, mirror.playlistCount(recovery.readText()))
        assertEquals(0, mirror.restoreIfDatabaseEmpty())
        coVerify(exactly = 1) { dao.clear() }
    }

    /** The live database is retried once before giving up on the read. */
    @Test
    fun transientReadFailureRetriesTheLiveReadOnce() = runTest {
        coEvery { dao.getAll() } throws IllegalStateException("database locked") andThen
            listOf(playlistEntity)

        val playlists = repository.getAll()

        assertEquals(1, playlists.size)
        assertEquals("Chill", playlists.single().title)
        coVerify(exactly = 2) { dao.getAll() }
    }

    /** save() must abort, not treat the failure as "no existing playlists"
     *  (which stacked a same-title sibling every time). */
    @Test
    fun saveAbortsWhenLocalReadFailsInsteadOfStackingDuplicate() = runTest {
        coEvery { dao.getAll() } throws IllegalStateException("database locked")
        val track = GeneratedTrack(
            name = "Song",
            artist = "Artist",
            url = "https://music.youtube.com/watch?v=dQw4w9WgXcQ",
        )

        val failure = runCatching {
            repository.save("Road Trip", "Custom playlist", "custom", listOf(track))
        }.exceptionOrNull()

        assertTrue("save must not proceed without a trustworthy read", failure is IllegalStateException)
        coVerify(exactly = 0) { dao.upsert(any()) }
    }

    @Test
    fun createCustomReportsAnUpsertFailureAndCanBeRetried() = runTest {
        coEvery { dao.getAll() } returns emptyList()
        coEvery { publicMirror.restoreIfDatabaseEmpty() } returns 0
        coEvery { publicMirror.writeFromDatabase() } returns Result.success(Unit)
        val writeFailure = IllegalStateException("database is read-only")
        coEvery { dao.upsert(any()) } throws writeFailure andThen Unit

        assertEquals(writeFailure, runCatching { repository.createCustom("Road Trip") }.exceptionOrNull())
        assertEquals("Road Trip", repository.createCustom("Road Trip").title)
        coVerify(exactly = 2) { dao.upsert(match { it.title == "Road Trip" }) }
    }

    @Test
    fun createCustomWithTrackOnlyCommitsAPlaylistThatIncludesTheTrack() = runBlocking {
        val track = GeneratedTrack(name = "Tone", artist = "QA", url = "/music/tone.mp3")
        coEvery { dao.getAll() } returns emptyList()
        coEvery { publicMirror.restoreIfDatabaseEmpty() } returns 0
        coEvery { publicMirror.writeFromDatabase() } returns Result.success(Unit)
        val failure = IllegalStateException("database is read-only")
        coEvery { dao.upsert(any()) } throws failure andThen Unit

        assertEquals(failure, runCatching { repository.createCustomWithTrack("Road Trip", track) }.exceptionOrNull())
        val playlist = repository.createCustomWithTrack("Road Trip", track).playlist
        assertEquals(track.url, playlist.tracks.single().url)
        coVerify(exactly = 2) { dao.upsert(match { it.tracksJson.contains(track.url) }) }
        coVerify(exactly = 0) { dao.upsert(match { it.tracksJson == "[]" }) }
    }

    @Test
    fun aSameTitleWriteCanBeRetriedWithoutCreatingAnotherPlaylist() = runBlocking {
        val track = GeneratedTrack(name = "Tone", artist = "QA", url = "/music/tone.mp3")
        coEvery { dao.getAll() } returns listOf(playlistEntity)
        coEvery { dao.getById(playlistEntity.id) } returns playlistEntity
        coEvery { publicMirror.restoreIfDatabaseEmpty() } returns 0
        val failure = IllegalStateException("database is read-only")
        coEvery { dao.upsert(any()) } throws failure andThen Unit

        assertEquals(failure, runCatching { repository.createCustomWithTrack("chill", track) }.exceptionOrNull())
        val updated = repository.createCustomWithTrack("chill", track).playlist
        assertEquals(playlistEntity.id, updated.id)
        assertEquals(track.url, updated.tracks.single().url)
        coVerify(exactly = 2) { dao.upsert(match { it.id == playlistEntity.id }) }
    }

    @Test
    fun sameVideoWithNewMetadataIsOnlyAppendedAfterConfirmation() = runBlocking {
        val original = GeneratedTrack(name = "Original title", artist = "Old artist", url = "QaTone12345")
        val renamed = original.copy(name = "New title", artist = "New artist")
        val existing = playlistEntity.copy(tracksJson = Json.encodeToString(listOf(original.toStored())))
        coEvery { dao.getAll() } returns listOf(existing)
        coEvery { dao.getById(existing.id) } returns existing
        coEvery { publicMirror.restoreIfDatabaseEmpty() } returns 0

        val skipped = repository.createCustomWithTrack("Chill", renamed)
        assertTrue(skipped.playlist.containsSong(renamed))
        assertFalse(skipped.added)
        assertEquals(listOf(original.name), skipped.playlist.tracks.map { it.name })
        coVerify(exactly = 0) { dao.upsert(any()) }

        val confirmed = checkNotNull(repository.addTrackWithResult(existing.id, renamed, allowDuplicate = true))
        assertTrue(confirmed.added)
        assertEquals(listOf(original.name, renamed.name), confirmed.playlist.tracks.map { it.name })
        coVerify(exactly = 1) { dao.upsert(match { it.id == existing.id }) }
    }

    @Test
    fun firstLikedSongIsSavedAndPinnedInTheSameWrite() = runBlocking {
        val track = GeneratedTrack(name = "Tone", artist = "QA", url = "/music/tone.mp3")
        coEvery { dao.getAll() } returns emptyList()
        coEvery { publicMirror.restoreIfDatabaseEmpty() } returns 0
        val failure = IllegalStateException("database is read-only")
        coEvery { dao.upsert(any()) } throws failure andThen Unit

        assertEquals(failure, runCatching { repository.createCustomWithTrack(LIKED_SONGS_TITLE, track) }.exceptionOrNull())
        val liked = repository.createCustomWithTrack(LIKED_SONGS_TITLE, track).playlist
        assertEquals(LIKED_SONGS_MODE, liked.mode)
        assertTrue(liked.isPinned)
        assertEquals(track.url, liked.tracks.single().url)
        coVerify(exactly = 2) { dao.upsert(match { it.isPinned && it.tracksJson.contains(track.url) }) }
        coVerify(exactly = 0) { dao.upsert(match { it.tracksJson == "[]" }) }
    }

    @Test
    fun savingFavoritesDuringImportAppendsToTheRestoredPlaylist() = runBlocking {
        val restoredTrack = GeneratedTrack(name = "Restored", artist = "QA", url = "/music/restored.mp3")
        val newTrack = GeneratedTrack(name = "New", artist = "QA", url = "/music/new.mp3")
        val restored = playlistEntity.copy(
            title = LIKED_SONGS_TITLE,
            mode = LIKED_SONGS_MODE,
            tracksJson = Json.encodeToString(listOf(restoredTrack.toStored())),
            isPinned = true,
        )
        val importStarted = CompletableDeferred<Unit>()
        val finishImport = CompletableDeferred<Unit>()
        var stored = emptyList<SavedPlaylistEntity>()
        coEvery { dao.getNewestByMode(LIKED_SONGS_MODE) } returns null
        coEvery { dao.getAll() } coAnswers { stored }
        coEvery { dao.getById(restored.id) } returns restored
        coEvery { publicMirror.restoreIfDatabaseEmpty() } returns 0
        coEvery { publicMirror.importAndMerge("backup") } coAnswers {
            importStarted.complete(Unit)
            finishImport.await()
            stored = listOf(restored)
            Result.success(1)
        }

        withTimeout(10_000) {
            val importing = async { repository.importPublicMirror("backup").getOrThrow() }
            importStarted.await()
            val saving = async(start = CoroutineStart.UNDISPATCHED) {
                repository.createCustomWithTrack(LIKED_SONGS_TITLE, newTrack)
            }
            finishImport.complete(Unit)

            assertEquals(1, importing.await())
            val liked = saving.await().playlist
            assertEquals(restored.id, liked.id)
            assertEquals(listOf(newTrack.url, restoredTrack.url), liked.tracks.map { it.url })
        }
        coVerify(exactly = 1) { dao.upsert(match { it.id == restored.id && it.isPinned }) }
        coVerify(exactly = 0) { dao.upsert(match { it.id != restored.id }) }
    }

    @Test
    fun aCustomPlaylistWithTheReservedTitleKeepsItsOwnTrack() = runBlocking {
        val track = GeneratedTrack(name = "Tone", artist = "QA", url = "/music/tone.mp3")
        val custom = playlistEntity.copy(title = LIKED_SONGS_TITLE)
        coEvery { dao.getAll() } returns listOf(custom)
        coEvery { dao.getById(custom.id) } returns custom
        coEvery { publicMirror.restoreIfDatabaseEmpty() } returns 0

        val updated = repository.createCustomWithTrack(LIKED_SONGS_TITLE, track).playlist

        assertEquals(custom.id, updated.id)
        assertEquals("custom", updated.mode)
        assertEquals(track.url, updated.tracks.single().url)
        coVerify(exactly = 0) { dao.upsert(match { it.mode == LIKED_SONGS_MODE }) }
    }

    @Test
    fun trackReferenceLeasePreventsConcurrentPlaylistAdd() = runBlocking {
        coEvery { dao.getAll() } returns listOf(playlistEntity)
        coEvery { publicMirror.writeFromDatabase() } returns Result.success(Unit)
        val localAudio = GeneratedTrack(name = "Converted", artist = "Artist", url = "/local/video-audio/converted.mp3")
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var observedUrls = emptyList<String>()
        val referenceRead = async {
            repository.withTrackUrls { urls ->
                observedUrls = urls.toList()
                entered.complete(Unit)
                release.await()
            }
        }
        entered.await()

        val add = async(start = CoroutineStart.UNDISPATCHED) {
            repository.save("Keep conversion", "", "custom", listOf(localAudio))
        }
        assertFalse("playlist add must wait until cleanup releases its reference lock", add.isCompleted)

        release.complete(Unit)
        referenceRead.await()
        assertTrue(observedUrls.isEmpty())
        assertEquals(localAudio.url, add.await().tracks.single().url)
        coVerify { dao.upsert(match { it.tracksJson.contains(localAudio.url) }) }
    }

    @Test
    fun queuedPlaylistAddRejectsAnAudioFileReclaimedByCleanup() = runBlocking {
        coEvery { dao.getAll() } returns listOf(playlistEntity)
        coEvery { dao.getById(playlistEntity.id) } returns playlistEntity
        val output = File(videoAudioDirectory(files.root).apply { mkdirs() }, "converted.mp3").apply { writeText("audio") }
        val track = GeneratedTrack(name = "Converted", artist = "Artist", url = "file://${output.absolutePath}")
        val entered = CompletableDeferred<Unit>()
        val reclaim = CompletableDeferred<Unit>()
        val cleanup = async {
            repository.withTrackUrls {
                entered.complete(Unit)
                reclaim.await()
                assertTrue(output.delete())
            }
        }
        entered.await()
        val add = async(start = CoroutineStart.UNDISPATCHED) {
            runCatching { repository.addTrack(playlistEntity.id, track) }
        }
        assertFalse(add.isCompleted)
        reclaim.complete(Unit)
        cleanup.await()
        assertTrue(add.await().exceptionOrNull() is FileNotFoundException)
        coVerify(exactly = 0) { dao.upsert(any()) }
    }

    @Test
    fun publicMirrorImportWaitsUntilTheLocalFileReferenceLeaseEnds() = runBlocking {
        coEvery { dao.getAll() } returns listOf(playlistEntity)
        coEvery { publicMirror.writeFromDatabase() } returns Result.success(Unit)
        coEvery { publicMirror.importAndMerge("external snapshot") } returns Result.success(1)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val referenceRead = async {
            repository.withTrackUrls {
                entered.complete(Unit)
                release.await()
            }
        }
        entered.await()

        val import = async(start = CoroutineStart.UNDISPATCHED) { repository.importPublicMirror("external snapshot") }
        assertFalse("playlist imports must wait while converted files are being reclaimed", import.isCompleted)

        release.complete(Unit)
        referenceRead.await()
        assertTrue(import.await().isSuccess)
        coVerify(exactly = 1) { publicMirror.importAndMerge("external snapshot") }
    }

    @Test
    fun syncPlaylistReplacementWaitsUntilTheLocalFileReferenceLeaseEnds() = runBlocking {
        coEvery { dao.getAll() } returns listOf(playlistEntity)
        coEvery { dao.getById(playlistEntity.id) } returns playlistEntity
        coEvery { dao.updateTracksIfUnchanged(playlistEntity.id, any(), any()) } returns 1
        coEvery { publicMirror.writeFromDatabase() } returns Result.success(Unit)
        val localAudio = GeneratedTrack(name = "Converted", artist = "Artist", url = "/local/video-audio/converted.mp3")
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val referenceRead = async {
            repository.withTrackUrls {
                entered.complete(Unit)
                release.await()
            }
        }
        entered.await()

        val replacement = async(start = CoroutineStart.UNDISPATCHED) {
            repository.replaceTracksForSync(playlistEntity.id, listOf(localAudio), emptyList())
        }
        assertFalse("sync replacement must wait before adding another converted-file reference", replacement.isCompleted)

        release.complete(Unit)
        referenceRead.await()
        assertEquals(localAudio.url, replacement.await()?.tracks?.single()?.url)
        coVerify(exactly = 1) { dao.updateTracksIfUnchanged(playlistEntity.id, any(), match { it.contains(localAudio.url) }) }
    }

    @Test
    fun publicExportCapturesRecoveredPlaylistsAndDoesNotHoldReferenceLeaseDuringWrite() = runBlocking {
        val recovering = CompletableDeferred<Unit>()
        val allowRecovery = CompletableDeferred<Unit>()
        val exported = CompletableDeferred<String>()
        val allowExport = CompletableDeferred<Unit>()
        var stored = emptyList<SavedPlaylistEntity>()
        coEvery { dao.getAll() } answers { stored }
        coEvery { dao.upsertAll(any()) } answers { stored = firstArg() }
        coEvery { fileExportHelper.readPlaylistRecoverySnapshot<PlaylistMirrorFile>(any(), any(), any()) } coAnswers {
            recovering.complete(Unit)
            allowRecovery.await()
            Result.success(firstArg<(String) -> PlaylistMirrorFile?>()(STALE_MIRROR_JSON))
        }
        coEvery { fileExportHelper.writePublicPlaylistMirrorToDownloads(any()) } coAnswers {
            exported.complete(firstArg())
            allowExport.await()
            Result.success(Unit)
        }
        val recoveringRepository = newRepository(PlaylistPublicMirror(dao, fileExportHelper))

        try {
            withTimeout(10_000) {
                recovering.await()
                val export = async(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                    recoveringRepository.exportPublicMirror()
                }
                assertFalse("export must wait for startup recovery", exported.isCompleted)
                allowRecovery.complete(Unit)
                val exportedContent = exported.await()
                assertTrue(exportedContent.contains("Stale Snapshot"))
                assertTrue(exportedContent.contains("\"type\": \"earhaven-playlists\""))
                recoveringRepository.withTrackUrls { assertTrue(it.isEmpty()) }
                allowExport.complete(Unit)
                assertTrue(export.await().isSuccess)
            }
        } finally {
            allowRecovery.complete(Unit)
            allowExport.complete(Unit)
        }
    }

    /** A failed re-read must not tear down the playlists flow (UI + the YT
     *  library projection collect it): keep serving the last good list. */
    @Test
    fun playlistsFlowKeepsLastGoodListWhenReReadFails() = runBlocking {
        coEvery { dao.getAll() } returns listOf(playlistEntity)
        coEvery { dao.getById(playlistEntity.id) } returns playlistEntity
        coEvery { publicMirror.writeFromDatabase() } returns Result.success(Unit)

        val emissions = mutableListOf<List<SavedPlaylist>>()
        val initialRead = CompletableDeferred<Unit>()
        val failedRead = CompletableDeferred<Unit>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            repository.playlists.collect {
                emissions += it
                initialRead.complete(Unit)
            }
        }
        try {
            withTimeout(10_000) { initialRead.await() }
            assertEquals("Chill", emissions.single().single().title)

            var readFailures = 0
            coEvery { dao.getAll() } coAnswers {
                if (++readFailures == 2) failedRead.complete(Unit)
                throw IllegalStateException("database locked")
            }
            repository.setPinned(playlistEntity.id, pinned = true)
            withTimeout(10_000) { failedRead.await() }
            coVerify(exactly = 3) { dao.getAll() }

            assertTrue("collector must survive a failed re-read", collector.isActive)
            assertEquals("no partial/empty list may be emitted", 1, emissions.size)
        } finally {
            collector.cancel()
        }
    }

    private companion object {
        /** A lagging-but-valid Downloads mirror snapshot. */
        const val STALE_MIRROR_JSON = """{"type":"lastwave-playlists","schemaVersion":4,"updatedAtMillis":1700000000000,"playlists":[{"id":42,"title":"Stale Snapshot","subtitle":"stale","mode":"custom","tracks":[],"createdAtMillis":1699999999999}]}"""
    }
}
