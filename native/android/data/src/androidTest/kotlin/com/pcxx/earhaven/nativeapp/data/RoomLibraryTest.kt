package com.pcxx.earhaven.nativeapp.data

import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.platform.app.InstrumentationRegistry
import com.pcxx.earhaven.nativeapp.data.db.LibraryDatabase
import com.pcxx.earhaven.nativeapp.data.db.MIGRATION_1_2
import com.pcxx.earhaven.nativeapp.data.db.PlaybackProgressEntity
import com.pcxx.earhaven.nativeapp.data.db.PlayerStateEntity
import com.pcxx.earhaven.nativeapp.domain.AudioItem
import com.pcxx.earhaven.nativeapp.domain.AudioLocation
import com.pcxx.earhaven.nativeapp.domain.AudioOrigin
import com.pcxx.earhaven.nativeapp.domain.AudioTag
import com.pcxx.earhaven.nativeapp.domain.Cover
import com.pcxx.earhaven.nativeapp.domain.CoverMode
import com.pcxx.earhaven.nativeapp.domain.Creator
import com.pcxx.earhaven.nativeapp.domain.ImportJob
import com.pcxx.earhaven.nativeapp.domain.ImportStage
import com.pcxx.earhaven.nativeapp.domain.MediaSource
import com.pcxx.earhaven.nativeapp.domain.PlaybackProgress
import com.pcxx.earhaven.nativeapp.domain.Playlist
import com.pcxx.earhaven.nativeapp.domain.PlaylistEntry
import com.pcxx.earhaven.nativeapp.domain.Settings
import com.pcxx.earhaven.nativeapp.domain.Tag
import com.pcxx.earhaven.nativeapp.domain.Theme
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoomLibraryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "a2-test-${UUID.randomUUID()}.db"
    private val timestamp = 1_790_000_000_000L

    @After
    fun deleteFixture() {
        context.deleteDatabase(name)
    }

    @Test
    fun allTablesKeepStoredValuesAfterReopening() {
        runBlocking {
            val creator = Creator(id(), "Fixture creator", timestamp)
            val audio = item("Fixture audio", creator.id)
            val source = MediaSource(id(), "Fixture server", "fixture-key-reference", timestamp)
            val local = AudioLocation(id(), audio.id, localPath = "sample-audio", createdAt = timestamp)
            val remote = AudioLocation(id(), audio.id, webDavUrl = "https://example.invalid/audio.wav",
                sourceId = source.id, isAvailable = false, createdAt = timestamp)
            val tag = Tag(id(), "Rain", timestamp)
            val link = AudioTag(id(), audio.id, tag.id, timestamp)
            val playlist = Playlist(id(), "Fixture list", timestamp)
            val entry = PlaylistEntry(id(), playlist.id, audio.id, 2, timestamp)
            val cover = Cover(id(), audio.id, CoverMode.FRAME, "fixture-cover.jpg", 4_093, true, timestamp)
            val job = ImportJob(id(), "Fixture video", ImportStage.CONFIRMING, 0.85, listOf(12, 16, 100), timestamp)
            val sleep = Settings(25, timestamp)
            val theme = Theme(id(), "Fixture theme", "glass", "dark", "#7658F8", "home.jpg", "player.jpg", "compact", timestamp)
            val localProgress = PlaybackProgress(local.id, 4_217, timestamp)
            val remoteProgress = PlaybackProgress(remote.id, 5_317, timestamp + 1)

            open().useDatabase { db ->
                val repositories = RoomRepositories(db, context.cacheDir)
                repositories.creators.save(creator)
                repositories.audio.save(audio)
                repositories.mediaSources.save(source)
                repositories.audio.saveLocation(local)
                repositories.audio.saveLocation(remote)
                repositories.tags.save(tag)
                repositories.tags.saveLink(link)
                repositories.playlists.save(playlist)
                repositories.playlists.replaceEntries(playlist.id, listOf(entry))
                repositories.progress.save(localProgress)
                repositories.progress.save(remoteProgress)
                repositories.covers.save(cover)
                repositories.importJobs.save(job)
                repositories.settings.save(sleep)
                repositories.themes.save(theme)
                db.libraryDao().upsertPlayerState(PlayerStateEntity(1, audio.id, remote.id))
                db.libraryDao().replaceQueue(listOf(audio.id))
            }

            open().useDatabase { db ->
                val repositories = RoomRepositories(db, context.cacheDir)
                assertEquals(audio.copy(coverMode = CoverMode.FRAME), repositories.audio.get(audio.id))
                val edited = audio.copy(title = "Edited fixture title")
                repositories.audio.save(edited)
                assertEquals(edited.copy(coverMode = CoverMode.FRAME), repositories.audio.get(audio.id))
                assertEquals(setOf(local, remote), repositories.audio.locations(audio.id).toSet())
                assertEquals(creator, repositories.creators.get(creator.id))
                assertEquals(source, repositories.mediaSources.get(source.id))
                assertEquals(tag, repositories.tags.get(tag.id))
                assertEquals(listOf(link), repositories.tags.linksForAudio(audio.id))
                assertEquals(playlist, repositories.playlists.get(playlist.id))
                assertEquals(listOf(entry), repositories.playlists.entries(playlist.id))
                assertEquals(localProgress, repositories.progress.get(local.id))
                assertEquals(remoteProgress, repositories.progress.get(remote.id))
                assertEquals(cover, repositories.covers.get(cover.id))
                assertEquals(job, repositories.importJobs.get(job.id))
                assertEquals(sleep, repositories.settings.get())
                assertEquals(theme, repositories.themes.get(theme.id))
                assertEquals(PlayerStateEntity(1, audio.id, remote.id), db.libraryDao().readPlayerState())
                assertEquals(listOf(audio.id), db.libraryDao().readQueue())
                assertTrue(runCatching { repositories.audio.saveLocation(local.copy(id = id())) }.isFailure)
                assertEquals(setOf(local, remote), repositories.audio.locations(audio.id).toSet())
                assertTrue(runCatching { repositories.mediaSources.remove(source.id) }.isFailure)
                assertEquals(source, repositories.mediaSources.get(source.id))
                assertEquals(remoteProgress, repositories.progress.get(remote.id))
                db.openHelper.readableDatabase.query("PRAGMA table_info(media_source)").use { columns ->
                    val names = buildSet { while (columns.moveToNext()) add(columns.getString(1)) }
                    assertEquals(setOf("id", "name", "credentialRef", "createdAt"), names)
                }
                assertForeignKeys(db)
            }
        }
    }

    @Test
    fun legacyMigrationRetainsMetadataOrderAndProgressForEachLocation() {
        val alphaHash = "a".repeat(64)
        val betaHash = "b".repeat(64)
        createLegacy().use { legacy ->
            legacy.execSQL("INSERT INTO audio VALUES (?, 'Alpha', 'Fixture one', 180000, ?, ?)",
                arrayOf<Any>(alphaHash, "$alphaHash.jpg", timestamp))
            legacy.execSQL("INSERT INTO audio VALUES (?, 'Beta', 'Fixture two', 150000, NULL, ?)",
                arrayOf<Any>(betaHash, timestamp))
            legacy.execSQL("INSERT INTO playback_progress VALUES (?, 16004, ?)", arrayOf<Any>(alphaHash, timestamp))
            legacy.execSQL("INSERT INTO playback_progress VALUES (?, 66006, ?)", arrayOf<Any>(betaHash, timestamp + 1))
            legacy.execSQL("INSERT INTO player_state VALUES (1, ?)", arrayOf(betaHash))
            legacy.execSQL("INSERT INTO play_queue VALUES (2, ?)", arrayOf(betaHash))
            legacy.execSQL("INSERT INTO play_queue VALUES (7, ?)", arrayOf(alphaHash))
        }
        open().useDatabase { db ->
            val dao = db.libraryDao()
            val (alpha, beta) = dao.listAudio()
            assertEquals(listOf(alphaHash, betaHash), listOf(alpha.dedupeKey, beta.dedupeKey))
            assertEquals(alpha.id, UUID.fromString(alpha.id).toString())
            assertNotEquals(alphaHash, alpha.id)
            assertEquals("Alpha", alpha.title)
            assertEquals("Fixture one", alpha.artist)
            assertEquals(180_000L, alpha.durationMs)
            assertEquals(timestamp, alpha.createdAt)
            assertNull(alpha.creatorId)
            val alphaLocation = requireNotNull(dao.localLocation(alpha.id))
            val betaLocation = requireNotNull(dao.localLocation(beta.id))
            assertEquals(alphaLocation.id, UUID.fromString(alphaLocation.id).toString())
            assertEquals(alphaHash, alphaLocation.localPath)
            assertEquals(betaHash, betaLocation.localPath)
            assertEquals("$alphaHash.jpg", dao.selectedCover(alpha.id)?.path)
            assertNull(dao.selectedCover(beta.id))
            assertEquals(PlaybackProgressEntity(alphaLocation.id, 16_004, timestamp), dao.readProgress(alphaLocation.id))
            assertEquals(PlaybackProgressEntity(betaLocation.id, 66_006, timestamp + 1), dao.readProgress(betaLocation.id))
            assertEquals(PlayerStateEntity(1, beta.id, betaLocation.id), dao.readPlayerState())
            assertEquals(listOf(beta.id, alpha.id), dao.readQueue())
            db.openHelper.readableDatabase.query("SELECT position FROM play_queue ORDER BY position").use { positions ->
                val ordered = buildList { while (positions.moveToNext()) add(positions.getInt(0)) }
                assertEquals(listOf(2, 7), ordered)
            }
            assertEquals(3, db.openHelper.readableDatabase.version)
            assertForeignKeys(db)
        }
    }

    @Test
    fun roomTwoUpgradeBindsCurrentTrackToItsPreviouslySelectedLocation() {
        val oldHash = "d".repeat(64)
        createLegacy().use { legacy ->
            legacy.execSQL("INSERT INTO audio VALUES (?, 'Fixture', 'Test', 90000, NULL, ?)",
                arrayOf<Any>(oldHash, timestamp))
            legacy.execSQL("INSERT INTO playback_progress VALUES (?, 27000, ?)", arrayOf<Any>(oldHash, timestamp))
            legacy.execSQL("INSERT INTO player_state VALUES (1, ?)", arrayOf(oldHash))
        }
        val roomTwo = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(name)
            .callback(object : SupportSQLiteOpenHelper.Callback(2) {
                override fun onCreate(db: SupportSQLiteDatabase) = error("The v1 fixture should already exist")
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
                    check(oldVersion == 1 && newVersion == 2)
                    MIGRATION_1_2.migrate(db)
                }
            })
            .build()
        val alternateLocationId = id()
        val originalLocationId = FrameworkSQLiteOpenHelperFactory().create(roomTwo).use { helper ->
            val db = helper.writableDatabase
            val (audioId, locationId) = db.query("SELECT audioId, id FROM audio_location").use { locations ->
                check(locations.moveToFirst())
                locations.getString(0) to locations.getString(1)
            }
            db.execSQL("INSERT INTO audio_location VALUES (?, ?, 'other-copy', NULL, NULL, 1, ?)",
                arrayOf<Any>(alternateLocationId, audioId, timestamp + 1))
            db.execSQL("INSERT INTO playback_progress VALUES (?, 12000, ?)",
                arrayOf<Any>(alternateLocationId, timestamp + 1))
            assertEquals(2, db.version)
            locationId
        }
        open().useDatabase { db ->
            val dao = db.libraryDao()
            val audio = dao.listAudio().single()
            assertEquals(PlayerStateEntity(1, audio.id, originalLocationId), dao.readPlayerState())
            assertEquals(27_000L, dao.readProgress(originalLocationId)?.positionMs)
            assertEquals(12_000L, dao.readProgress(alternateLocationId)?.positionMs)
            dao.upsertPlayerState(PlayerStateEntity(1, audio.id, alternateLocationId))
            dao.deleteLocation(alternateLocationId)
            assertEquals(PlayerStateEntity(1, audio.id), dao.readPlayerState())
            assertEquals(27_000L, dao.readProgress(originalLocationId)?.positionMs)
            assertForeignKeys(db)
        }
    }

    @Test
    fun invalidLegacyReferenceRollsBackMigration() {
        createLegacy().use { legacy ->
            legacy.setForeignKeyConstraintsEnabled(false)
            legacy.execSQL("INSERT INTO play_queue VALUES (0, ?)", arrayOf("c".repeat(64)))
        }
        open().useDatabase { db -> assertTrue(runCatching { db.libraryDao().readQueue() }.isFailure) }
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { legacy ->
            assertEquals(1, legacy.version)
            legacy.rawQuery("SELECT audio_id FROM play_queue", null).use { queue ->
                assertTrue(queue.moveToFirst())
                assertEquals("c".repeat(64), queue.getString(0))
            }
        }
    }

    @Test
    fun removingCreatorKeepsAudioAndTagMergeUnionsOverlappingLinks() {
        runBlocking {
            open().useDatabase { db ->
                val repositories = RoomRepositories(db, context.cacheDir)
                val creator = Creator(id(), "Fixture creator", timestamp)
                val first = item("First", creator.id)
                val second = item("Second", creator.id)
                val source = Tag(id(), "Source", timestamp)
                val target = Tag(id(), "Target", timestamp)
                val unrelated = Tag(id(), "Unrelated", timestamp)
                repositories.creators.save(creator)
                repositories.audio.save(first)
                repositories.audio.save(second)
                listOf(source, target, unrelated).forEach { repositories.tags.save(it) }
                val targetLink = AudioTag(id(), first.id, target.id, timestamp)
                val sourceOnlyLink = AudioTag(id(), second.id, source.id, timestamp)
                val extraLink = AudioTag(id(), second.id, unrelated.id, timestamp)
                val duplicate = AudioTag(id(), first.id, source.id, timestamp)
                listOf(duplicate, targetLink, sourceOnlyLink, extraLink).forEach { repositories.tags.saveLink(it) }
                assertFalse(repositories.tags.merge(source.id, id()))
                assertFalse(repositories.tags.merge(source.id, source.id))
                assertEquals(setOf(duplicate, targetLink), repositories.tags.linksForAudio(first.id).toSet())
                assertTrue(repositories.tags.merge(source.id, target.id))
                assertNull(repositories.tags.get(source.id))
                assertEquals(listOf(targetLink), repositories.tags.linksForAudio(first.id))
                assertEquals(setOf(sourceOnlyLink.copy(tagId = target.id), extraLink), repositories.tags.linksForAudio(second.id).toSet())
                repositories.creators.remove(creator.id)
                assertNull(repositories.creators.get(creator.id))
                assertEquals(first.copy(creatorId = null), repositories.audio.get(first.id))
                assertEquals(second.copy(creatorId = null), repositories.audio.get(second.id))
                assertForeignKeys(db)
            }
        }
    }

    @Test
    fun playlistReplacementOrdersEntriesAndRollsBackOnInvalidAudio() {
        runBlocking {
            open().useDatabase { db ->
                val repositories = RoomRepositories(db, context.cacheDir)
                val first = item("First")
                val second = item("Second")
                val playlist = Playlist(id(), "Fixture list", timestamp)
                repositories.audio.save(first)
                repositories.audio.save(second)
                repositories.playlists.save(playlist)
                val earlier = PlaylistEntry(id(), playlist.id, first.id, 1, timestamp)
                val later = PlaylistEntry(id(), playlist.id, second.id, 4, timestamp)
                repositories.playlists.replaceEntries(playlist.id, listOf(later, earlier))
                assertEquals(listOf(earlier, later), repositories.playlists.entries(playlist.id))
                val failed = runCatching {
                    repositories.playlists.replaceEntries(playlist.id, listOf(earlier.copy(audioId = id())))
                }
                assertTrue(failed.isFailure)
                assertEquals(listOf(earlier, later), repositories.playlists.entries(playlist.id))
                assertForeignKeys(db)
            }
        }
    }

    private fun open(): LibraryDatabase = LibraryDatabase.create(context, name)

    private fun createLegacy(): SQLiteDatabase {
        val file = context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        return SQLiteDatabase.openOrCreateDatabase(file, null).apply {
            setForeignKeyConstraintsEnabled(true)
            execSQL("CREATE TABLE audio (id TEXT PRIMARY KEY, title TEXT NOT NULL, artist TEXT NOT NULL, " +
                "duration_ms INTEGER NOT NULL DEFAULT 0 CHECK(duration_ms >= 0), artwork_name TEXT, imported_at INTEGER NOT NULL)")
            execSQL("CREATE TABLE playback_progress (audio_id TEXT PRIMARY KEY REFERENCES audio(id) ON DELETE CASCADE, " +
                "position_ms INTEGER NOT NULL CHECK(position_ms >= 0), updated_at INTEGER NOT NULL)")
            execSQL("CREATE TABLE player_state (singleton INTEGER PRIMARY KEY CHECK(singleton = 1), " +
                "audio_id TEXT REFERENCES audio(id) ON DELETE SET NULL)")
            execSQL("CREATE TABLE play_queue (position INTEGER PRIMARY KEY CHECK(position >= 0), " +
                "audio_id TEXT NOT NULL UNIQUE REFERENCES audio(id) ON DELETE CASCADE)")
            version = 1
        }
    }

    private fun assertForeignKeys(db: LibraryDatabase) {
        db.openHelper.readableDatabase.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
    }

    private fun item(title: String, creatorId: String? = null) = AudioItem(
        id(), title, "Fixture artist", 180_000, origin = AudioOrigin.VIDEO,
        dedupeKey = id(), creatorId = creatorId, createdAt = timestamp,
    )

    private fun id(): String = UUID.randomUUID().toString()
}

private inline fun LibraryDatabase.useDatabase(block: (LibraryDatabase) -> Unit) {
    try {
        block(this)
    } finally {
        close()
    }
}
