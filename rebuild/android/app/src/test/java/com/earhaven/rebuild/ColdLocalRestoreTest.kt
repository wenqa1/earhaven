package com.earhaven.rebuild

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** JVM-only cold reopen of the rebuild's own stores. No Android process, decoder or SAF grant. */
class ColdLocalRestoreTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun coldReopenKeepsStableFavoritesPlaylistAndAnUnplayedSevenSecondCue() {
        val fixture = Fixture(temp.newFolder().toPath())
        val original = fixture.seed()
        val baseline = fixture.hashes()
        assertNotEquals(baseline[0], baseline[1]) // Same filename, different WAV bytes.

        val cold = fixture.reopen()
        val library = checkNotNull(cold.library.read())
        val playlist = checkNotNull(cold.playlists.read()).single()
        val checkpoint = checkNotNull(cold.checkpoint.read())
        assertEquals(original, library)
        assertEquals(setOf(library.tracks[0].id), library.favorites)
        assertEquals(fixture.playlist, playlist)
        assertEquals(fixture.cue, checkpoint)
        assertEquals(2, fixture.allocated) // A reopened catalog must not mint replacement IDs.

        val available = library.retainedIdsWithReadGrants(setOf(fixture.firstUri, fixture.secondUri))
        val offer = checkNotNull(checkpoint.forAvailable(available))
        assertEquals(7_000L, offer.verifiedPosition(12_000L))
        // This is only the data an explicit Restore action can present, not an opened audio session.
        val order = checkNotNull(PlaybackQueue.from(offer.orderedIds, offer.currentId))
        assertEquals(playlist.trackIds, order.orderedIds)
        assertEquals(playlist.trackIds[0], order.current)
        assertEquals(playlist.trackIds[1], order.next)
        assertEquals(setOf("version", "trackIds", "currentId", "positionMs", "durationMs"),
            JSONObject(Files.readString(fixture.checkpointFile)).keys().asSequence().toSet())

        val onlyFirst = library.retainedIdsWithReadGrants(setOf(fixture.firstUri))
        val onlySecond = library.retainedIdsWithReadGrants(setOf(fixture.secondUri))
        assertEquals(listOf(playlist.trackIds[0]), checkpoint.forAvailable(onlySecond)?.orderedIds)
        assertNull(checkpoint.forAvailable(onlyFirst))
        assertNull(checkpoint.verifiedPosition(10_000L))
        assertEquals(baseline, fixture.hashes()) // Read alone never rewrites any store or media.
    }

    @Test fun unsupportedCatalogIsRejectedWithoutFallingBackOrChangingPeers() {
        val fixture = Fixture(temp.newFolder().toPath())
        val original = fixture.seed()
        val validCatalog = Files.readAllBytes(fixture.catalogFile)
        Files.writeString(fixture.catalogFile, """{"version":4,"tracks":[],"favorites":[],"trees":[]}""")
        val damaged = fixture.hashes()

        val cold = fixture.reopen()
        assertNull(cold.library.read()) // Incompatible persisted state must win over the v0 seed.
        assertFalse(cold.library.save(LocalLibrarySnapshot()))
        assertEquals(2, fixture.allocated)
        assertEquals(listOf(fixture.playlist), cold.playlists.read())
        val checkpoint = checkNotNull(cold.checkpoint.read())
        assertEquals(fixture.cue, checkpoint)
        assertNull(checkpoint.forAvailable(emptySet())) // A healthy cue cannot select an unproved track.
        assertEquals(damaged, fixture.hashes())

        // Explicit fixture repair, not application rollback: only a fresh set of stores can reopen it.
        Files.write(fixture.catalogFile, validCatalog)
        assertNull(cold.library.read())
        assertEquals(original, fixture.reopen().library.read())
        assertEquals(2, fixture.allocated)
    }

    private class Fixture(root: Path) {
        val firstUri = "content://eh.rehearsal.one/document/first"
        val secondUri = "content://eh.rehearsal.two/document/second"
        private val firstWave = wave(Files.createDirectory(root.resolve("a")), 900)
        private val secondWave = wave(Files.createDirectory(root.resolve("b")), 1_600)
        val catalogFile = root.resolve("catalog.json")
        private val playlistFile = root.resolve("playlists.json")
        val checkpointFile = root.resolve("checkpoint.json")
        private val legacy = mapOf(
            "tracks" to JSONArray().apply {
                listOf(firstUri, secondUri).forEach { put(JSONObject().put("uri", it).put("title", "same.wav")) }
            }.toString(),
            "favoriteTrackIds" to setOf(firstUri, "content://eh.rehearsal.unknown/document/orphan"),
        )
        var allocated = 0
            private set
        lateinit var playlist: LocalPlaylist
            private set
        lateinit var cue: LocalPlaybackCheckpoint
            private set

        fun reopen() = Stores(
            LocalLibraryStore(preferences(catalogFile, LOCAL_LIBRARY_KEY), preferences(seed = legacy)) {
                checkNotNull(LocalTrackId.parse(UUID(0, (++allocated).toLong()).toString()))
            },
            LocalPlaylistStore(preferences(playlistFile, LOCAL_PLAYLIST_KEY)),
            LocalPlaybackCheckpointStore(preferences(checkpointFile, LOCAL_PLAYBACK_KEY)),
        )

        fun seed(): LocalLibrarySnapshot {
            val stores = reopen()
            val catalog = checkNotNull(stores.library.read())
            val ids = catalog.tracks.map { it.id }
            assertEquals(listOf(firstUri, secondUri), catalog.tracks.map { it.directUri })
            assertEquals(2, ids.distinct().size)
            assertEquals(1, JSONObject(Files.readString(catalogFile)).getInt("version"))
            playlist = LocalPlaylist(LocalPlaylistId.create(), "Synthetic rehearsal", ids.reversed())
            cue = LocalPlaybackCheckpoint(playlist.trackIds, playlist.trackIds.first(), 7_000, 12_000)
            assertTrue(stores.playlists.save(listOf(playlist)))
            assertTrue(stores.checkpoint.save(cue))
            return catalog
        }

        fun hashes() = listOf(firstWave, secondWave, catalogFile, playlistFile, checkpointFile).map { file ->
            MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)).toList()
        }
    }

    private data class Stores(
        val library: LocalLibraryStore,
        val playlists: LocalPlaylistStore,
        val checkpoint: LocalPlaybackCheckpointStore,
    )

    companion object {
        // Same JVM SharedPreferences proxy pattern as the store tests, except a new
        // proxy reads the committed bytes from disk rather than sharing a memory map.
        private fun preferences(
            path: Path? = null, key: String? = null, seed: Map<String, Any> = emptyMap(),
        ): SharedPreferences {
            var current = path?.takeIf { Files.isRegularFile(it) }?.let { Files.readString(it) }
            var staged: String? = null
            return Proxy.newProxyInstance(
                ColdLocalRestoreTest::class.java.classLoader,
                arrayOf(SharedPreferences::class.java, SharedPreferences.Editor::class.java),
            ) { proxy, method, args ->
                fun value(): Any? = if (args[0] == key) current else seed[args[0]]
                when (method.name) {
                    "contains" -> value() != null
                    "getString", "getStringSet" -> value() ?: args[1]
                    "edit" -> proxy
                    "putString" -> { require(path != null && args[0] == key); staged = args[1] as String; proxy }
                    "commit" -> {
                        val destination = checkNotNull(path)
                        val next = checkNotNull(staged)
                        val scratch = destination.resolveSibling(destination.fileName.toString() + ".pending")
                        Files.writeString(scratch, next)
                        Files.move(scratch, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                        current = next
                        staged = null
                        true
                    }
                    else -> error("Unexpected preference operation: " + method.name)
                }
            } as SharedPreferences
        }

        private fun wave(folder: Path, amplitude: Int): Path {
            val samples = 8_000 * 12
            val dataSize = samples * 2
            val bytes = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray()).putInt(36 + dataSize).put("WAVEfmt ".toByteArray())
                putInt(16).putShort(1).putShort(1).putInt(8_000).putInt(16_000).putShort(2).putShort(16)
                put("data".toByteArray()).putInt(dataSize)
                repeat(samples) { putShort((if (it % 24 < 12) amplitude else -amplitude).toShort()) }
            }
            return Files.write(folder.resolve("same.wav"), bytes.array())
        }
    }
}
