package com.earhaven.rebuild

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Test

class LocalPlaylistStoreTest {
    private var disk: String? = null
    private var memory: String? = null
    private var staged: String? = null
    private var fail = false
    private var writes = 0
    private val prefs = Proxy.newProxyInstance(
        javaClass.classLoader,
        arrayOf(SharedPreferences::class.java, SharedPreferences.Editor::class.java),
    ) { proxy, method, args ->
        when (method.name) {
            "contains" -> { assertEquals(LOCAL_PLAYLIST_KEY, args[0]); memory != null }
            "getString" -> { assertEquals(LOCAL_PLAYLIST_KEY, args[0]); memory ?: args[1] }
            "edit" -> proxy
            "putString" -> { assertEquals(LOCAL_PLAYLIST_KEY, args[0]); staged = args[1] as String; proxy }
            "commit" -> { memory = checkNotNull(staged); writes++; if (!fail) disk = memory; !fail }
            else -> error(method.name)
        }
    } as SharedPreferences

    @Test fun namesAreBoundedAndUseNfcAndRootCase() {
        val initial = LocalPlaylistRules.create(emptyList(), "  Café　du soir  ") as LocalPlaylistEdit.Accepted
        assertEquals("Café du soir", initial.playlists.single().name)
        assertEquals(LocalPlaylistEdit.Rejected(LocalPlaylistIssue.DuplicateName),
            LocalPlaylistRules.create(initial.playlists, "CAFE\u0301 DU SOIR"))
        val rename = LocalPlaylistRules.rename(initial.playlists, initial.id, "CAFÉ DU SOIR") as LocalPlaylistEdit.Accepted
        assertEquals(initial.id, rename.id)
        assertEquals("CAFÉ DU SOIR", rename.playlists.single().name)
        assertTrue(LocalPlaylistRules.create(initial.playlists, "Cafe du soir") is LocalPlaylistEdit.Accepted)
        assertTrue(LocalPlaylistRules.create(initial.playlists, "Ｃafé du soir") is LocalPlaylistEdit.Accepted)
        for (invalid in listOf("  ", "夜\u202E航", "夜\u2028航", "\u200D", "🎧".repeat(81))) {
            assertNull(playlistDisplayName(invalid))
        }
        assertNotNull(playlistDisplayName("🎧".repeat(80)))
    }

    @Test fun sharedMembershipAndTemporaryTracksAreIndependent() {
        val track = LocalTrackId.create()
        val first = LocalPlaylist(LocalPlaylistId.create(), "First")
        val second = LocalPlaylist(LocalPlaylistId.create(), "Second", listOf(track))
        val rows = listOf(first, second)
        assertEquals(LocalPlaylistEdit.Rejected(LocalPlaylistIssue.TrackNotSaved),
            LocalPlaylistRules.add(rows, first.id, track, retained = false))
        val added = LocalPlaylistRules.add(rows, first.id, track, retained = true) as LocalPlaylistEdit.Accepted
        assertEquals(LocalPlaylistEdit.Rejected(LocalPlaylistIssue.AlreadyMember),
            LocalPlaylistRules.add(added.playlists, first.id, track, retained = true))
        val removed = LocalPlaylistRules.remove(added.playlists, first.id, track) as LocalPlaylistEdit.Accepted
        assertEquals(emptyList<LocalTrackId>(), removed.playlists[0].trackIds)
        assertEquals(listOf(track), removed.playlists[1].trackIds)
    }

    @Test fun reopenKeepsOrderAndOrphansAndQueueIsASnapshot() {
        val a = LocalTrackId.create()
        val b = LocalTrackId.create()
        val list = LocalPlaylist(LocalPlaylistId.create(), "Ordered", listOf(a, b))
        assertEquals(emptyList<LocalPlaylist>(), LocalPlaylistStore(prefs).read())
        assertEquals(0, writes)
        assertTrue(LocalPlaylistStore(prefs).save(listOf(list)))
        memory = disk
        val loaded = checkNotNull(LocalPlaylistStore(prefs).read()).single()
        assertEquals(list, loaded)
        val snapshot = checkNotNull(PlaybackQueue.from(loaded.trackIds, a))
        val changed = LocalPlaylistRules.remove(listOf(loaded), list.id, b) as LocalPlaylistEdit.Accepted
        assertEquals(b, snapshot.next)
        assertEquals(listOf(a), changed.playlists.single().trackIds)
        assertFalse(LocalTrackId.create() in loaded.trackIds)
    }

    @Test fun futureAndOversizedSnapshotsCannotBeOverwritten() {
        listOf("""{"version":2,"playlists":[]}""", "{", "x".repeat(MAX_LOCAL_PLAYLIST_BYTES + 1)).forEach { input ->
            disk = input
            memory = disk
            val store = LocalPlaylistStore(prefs)
            assertNull(store.read())
            assertFalse(store.save(emptyList()))
            assertEquals(input, disk)
        }
        assertEquals(0, writes)
    }

    @Test fun failedCommitBlocksWritesAndCanReopenTheLastDiskSnapshot() {
        val original = listOf(LocalPlaylist(LocalPlaylistId.create(), "Original"))
        val store = LocalPlaylistStore(prefs)
        assertTrue(store.save(original))
        fail = true
        assertFalse(store.save(emptyList()))
        assertNull(store.read())
        assertNotEquals(memory, disk)
        fail = false
        assertFalse(store.save(original))
        memory = disk
        assertEquals(original, LocalPlaylistStore(prefs).read())
    }

    @Test fun playlistAndMemberCapacityAreBounded() {
        val rows = List(MAX_LOCAL_PLAYLISTS) { LocalPlaylist(LocalPlaylistId.create(), "Playlist " + it) }
        assertEquals(LocalPlaylistEdit.Rejected(LocalPlaylistIssue.Limit), LocalPlaylistRules.create(rows, "Overflow"))
        val full = rows[0].copy(trackIds = List(MAX_LOCAL_PLAYLIST_MEMBERS) { LocalTrackId.create() })
        assertEquals(LocalPlaylistEdit.Rejected(LocalPlaylistIssue.Limit),
            LocalPlaylistRules.add(listOf(full), full.id, LocalTrackId.create(), retained = true))
    }
}
