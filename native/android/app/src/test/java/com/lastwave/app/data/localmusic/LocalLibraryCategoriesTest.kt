package com.lastwave.app.data.localmusic

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalLibraryCategoriesTest {
    private val moon = "content://test/audio/moon"
    private val aurora = "content://test/audio/aurora"
    private val creator = "creator-1"
    private val other = "creator-2"
    private val whisper = "whispering"
    private val ambience = "ambience"

    @Test
    fun `an existing offline library keeps likes and playlist order when categories are saved`() {
        val legacy = """
            {
                "likedUrls":["$moon"],
                "playlists":[{"id":"offline_test","name":"Sleep","trackUrls":["$aurora","$moon"],
                              "createdAtMs":100,"updatedAtMs":200}]
            }
        """.trimIndent()
        val snapshot = Json.decodeFromString<LocalOfflineRepository.StoreSnapshot>(legacy)
        val updated = snapshot.copy(categories = snapshot.categories
            .create(creator, LocalCategoryKind.CREATOR, "Quiet Studio")
            .editTracks(listOf(moon), LocalCategoryEdit(true, creator, mapOf(whisper to true))))

        val restored = Json.decodeFromString<LocalOfflineRepository.StoreSnapshot>(Json.encodeToString(updated))
        assertEquals(listOf(moon), restored.likedUrls)
        assertEquals(snapshot.playlists, restored.playlists)
        assertEquals(listOf(aurora, moon), restored.playlists.single().trackUrls)
        assertEquals(LocalTrackCategories(creator, setOf(whisper)), restored.categories.tracks[moon])
    }

    @Test
    fun `a batch edit changes selected fields and preserves other creators and tags`() {
        val fileUrl = "/local/quiet.wav"
        val initial = LocalLibraryCategories()
            .create(creator, LocalCategoryKind.CREATOR, "Quiet Studio")
            .create(other, LocalCategoryKind.CREATOR, "Other Studio")
            .editTracks(listOf(moon), LocalCategoryEdit(true, creator, mapOf(whisper to true)))
            .editTracks(listOf("file://$fileUrl"), LocalCategoryEdit(true, other, mapOf(ambience to true)))
        val batch = initial.editTracks(
            listOf(moon, fileUrl, "file://$fileUrl"),
            LocalCategoryEdit(false, null, mapOf(whisper to true)),
        )

        assertEquals(LocalTrackCategories(creator, setOf(whisper)), batch.tracks[moon])
        assertEquals(LocalTrackCategories(other, setOf(whisper, ambience)), batch.tracks[fileUrl])
        assertEquals(2, batch.tracks.size)
        assertTrue(batch.matchesTags("file://$fileUrl", setOf(ambience, whisper), requireAll = true))
        assertFalse(batch.matchesTags(moon, setOf(ambience, whisper), requireAll = true))
        assertTrue(batch.matchesTags(moon, setOf(ambience, whisper), requireAll = false))
        assertFalse(batch.matchesTags(aurora, setOf(ambience, whisper), requireAll = false))
    }

    @Test
    fun `reselecting the same SAF document through a different parent keeps one assignment`() {
        val parent = "content://test.provider/tree/primary%3AMusic/document/primary%3AMusic%2FArtist%2FMoon.mp3"
        val child = "content://test.provider/tree/primary%3AMusic%2FArtist/document/primary%3AMusic%2FArtist%2FMoon.mp3"
        val otherProvider = child.replace("test.provider", "another.provider")
        val initial = LocalLibraryCategories().editTracks(listOf(parent, child), LocalCategoryEdit(false, null, mapOf(whisper to true)))
        assertEquals(1, initial.tracks.size)
        assertTrue(initial.matchesTags(child, setOf(whisper), requireAll = true))
        assertFalse(initial.matchesTags(otherProvider, setOf(whisper), requireAll = true))
    }

    @Test
    fun `relinking a scanned URI retains a song's place in playlists and favorites`() {
        val replacement = "content://test/audio/alternate-moon"
        val categoryState = LocalLibraryCategories().editTracks(listOf(moon), LocalCategoryEdit(false, null, mapOf(whisper to true)))
        val snapshot = LocalOfflineRepository.StoreSnapshot(
            likedUrls = listOf(moon),
            playlists = listOf(LocalOfflineRepository.OfflinePlaylist("offline_test", "Sleep", listOf(moon, aurora, replacement))),
            categories = categoryState,
        )
        val relinked = snapshot.relinkTracks(mapOf(moon to replacement))
        assertEquals(listOf(replacement), relinked.likedUrls)
        assertEquals(listOf(replacement, aurora), relinked.playlists.single().trackUrls)
        assertTrue(relinked.categories.matchesTags(replacement, setOf(whisper), requireAll = true))
    }

    @Test
    fun `large batch updates can remove one tag without replacing other assignments`() {
        val urls = (0 until 5_000).map { "content://test/audio/$it" }
        val initial = LocalLibraryCategories().create(creator, LocalCategoryKind.CREATOR, "Quiet Studio")
        val tagged = initial.editTracks(urls, LocalCategoryEdit(true, creator, mapOf(whisper to true, ambience to true)))
        val edited = tagged.editTracks(urls, LocalCategoryEdit(false, null, mapOf(whisper to false)))
        assertEquals(5_000, edited.tracks.size)
        assertTrue(edited.tracks.values.all { it.creatorId == creator && it.tagIds == setOf(ambience) })
    }

    @Test
    fun `renames retain identity and rejects another group with the same name`() {
        val initial = LocalLibraryCategories()
            .create(creator, LocalCategoryKind.CREATOR, "Quiet Studio")
            .create(other, LocalCategoryKind.CREATOR, "Other Studio")
            .editTracks(listOf(moon), LocalCategoryEdit(true, creator, emptyMap()))
        assertThrows(IllegalArgumentException::class.java) { initial.rename(creator, " other studio ") }
        assertThrows(IllegalArgumentException::class.java) {
            initial.editTracks(listOf(aurora), LocalCategoryEdit(true, "deleted-creator", emptyMap()))
        }
        val renamed = initial.rename(creator, " Night Studio ")
        assertEquals("Night Studio", renamed.groups.first { it.id == creator }.name)
        assertEquals(creator, renamed.tracks[moon]?.creatorId)
    }

    @Test
    fun `merging tags preserves coverage and deleting a creator leaves tags intact`() {
        val initial = LocalLibraryCategories()
            .create(creator, LocalCategoryKind.CREATOR, "Quiet Studio")
            .editTracks(listOf(moon, aurora), LocalCategoryEdit(true, creator, mapOf(whisper to true)))
            .editTracks(listOf(aurora), LocalCategoryEdit(false, null, mapOf(ambience to true)))
        val merged = initial.mergeTags(whisper, ambience)
        assertFalse(merged.groups.any { it.id == whisper })
        assertEquals(setOf(ambience), merged.tracks[moon]?.tagIds)
        assertEquals(setOf(ambience), merged.tracks[aurora]?.tagIds)

        val deleted = merged.delete(creator)
        assertNull(deleted.tracks[moon]?.creatorId)
        assertEquals(setOf(ambience), deleted.tracks[moon]?.tagIds)
        assertNotNull(merged.tracks[aurora]?.creatorId)
        assertTrue(deleted.delete(ambience).tracks.isEmpty())
    }

    @Test
    fun `playlist reorder keeps every entry and rejects a stale edit`() {
        val unavailable = "content://test/audio/unavailable"
        val original = listOf(moon, unavailable, aurora)
        val playlist = LocalOfflineRepository.OfflinePlaylist("offline_test", "Sleep", original)
        val reordered = playlist.reordered(original, listOf(aurora, unavailable, moon))
        assertEquals(listOf(aurora, unavailable, moon), reordered.trackUrls)
        assertEquals(playlist.id, reordered.id)
        assertEquals(playlist.createdAtMs, reordered.createdAtMs)
        assertThrows(IllegalArgumentException::class.java) { playlist.reordered(original, listOf(aurora, moon)) }
        assertThrows(IllegalArgumentException::class.java) { reordered.reordered(original, original) }
    }
}
