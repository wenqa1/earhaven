package com.earhaven.rebuild

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LocalLibraryStoreTest {
    private val original = "content://provider.one/document/%E9%9B%AA.mp3"
    private val sameName = "content://provider.two/document/%E9%9B%AA.mp3"
    private val orphan = "content://provider.other/document/%E9%9B%AA.mp3"
    private val disk = mutableMapOf<String, Any>()
    private val memory = mutableMapOf<String, Any>()
    private var pending: Pair<String, Any>? = null
    private var failCommit = false
    private var commits = 0
    private val prefs = Proxy.newProxyInstance(
        javaClass.classLoader,
        arrayOf(SharedPreferences::class.java, SharedPreferences.Editor::class.java),
    ) { proxy, method, args ->
        when (method.name) {
            "contains" -> args[0] in memory
            "getString" -> (memory[args[0]] ?: args[1]) as String?
            "getStringSet" -> (memory[args[0]] ?: args[1]) as Set<*>?
            "edit" -> proxy
            "putString" -> { pending = (args[0] as String) to (args[1] as String); proxy }
            "commit" -> {
                val (key, value) = checkNotNull(pending)
                pending = null
                commits++
                memory[key] = value // Failed disk writes can still change the process map.
                if (!failCommit) disk[key] = value
                !failCommit
            }
            else -> error("Unexpected preference operation: ${method.name}")
        }
    } as SharedPreferences

    private fun legacy(vararg locators: String) = JSONArray().apply {
        locators.forEach { put(JSONObject().put("title", "雪.mp3").put("uri", it)) }
    }.toString()

    private fun seed(key: String, value: Any) { disk[key] = value; memory[key] = value }
    private fun restart() { memory.clear(); memory.putAll(disk) }

    @Test fun exactFavoritesOnlyAndIdsSurviveRestart() {
        val old = legacy(original, sameName)
        seed("tracks", old)
        seed("favoriteTrackIds", setOf(original, orphan))
        val saved = checkNotNull(LocalLibraryStore(prefs).read())
        val (first, second) = saved.tracks
        assertEquals(listOf(original, sameName), saved.tracks.map { it.directUri })
        assertNotEquals(first.id, second.id)
        assertFalse(first.id.value.contains("provider"))
        assertEquals(setOf(first.id), saved.favorites)
        assertEquals(old, disk["tracks"])
        assertEquals(setOf(original, orphan), disk["favoriteTrackIds"])
        restart()
        assertEquals(saved, LocalLibraryStore(prefs).read())
        assertEquals(1, commits)
    }

    @Test fun onceMigratedEmptyListCannotResurrectLegacyTracks() {
        seed("tracks", legacy(original))
        val store = LocalLibraryStore(prefs)
        val saved = checkNotNull(store.read())
        assertEquals(1, saved.tracks.size)
        assertTrue(store.save(LocalLibrarySnapshot()))
        restart()
        assertEquals(LocalLibrarySnapshot(), LocalLibraryStore(prefs).read())
        assertEquals(legacy(original), disk["tracks"])
    }

    @Test fun malformedAndFutureSnapshotsDoNotFallBackOrGetOverwritten() {
        seed("tracks", legacy(original))
        listOf("not json", """{"version":2,"tracks":[],"favorites":[]}""", 7).forEach { invalid ->
            seed(LOCAL_LIBRARY_KEY, invalid)
            val store = LocalLibraryStore(prefs)
            assertNull(store.read())
            assertFalse(store.save(LocalLibrarySnapshot()))
            assertEquals(invalid, disk[LOCAL_LIBRARY_KEY])
        }
        assertEquals(0, commits)
    }

    @Test fun unsuccessfulCommitDoesNotPublishIdsOrRewriteUntilRestart() {
        seed("tracks", legacy(original))
        failCommit = true
        val store = LocalLibraryStore(prefs)
        assertNull(store.read())
        assertTrue(LOCAL_LIBRARY_KEY in memory)
        assertFalse(LOCAL_LIBRARY_KEY in disk)
        failCommit = false
        assertNull(store.read())
        assertFalse(store.save(LocalLibrarySnapshot()))
        assertEquals(1, commits)
        restart()
        assertEquals(original, LocalLibraryStore(prefs).read()?.tracks?.single()?.directUri)
    }

    @Test fun capacityIsPreservedAndDuplicateLocatorsAreRejectedWithoutWrites() {
        val locators = Array(MAX_LOCAL_TRACKS) { "content://music/document/$it" }
        seed("tracks", legacy(*locators))
        val saved = checkNotNull(LocalLibraryStore(prefs).read())
        assertEquals(MAX_LOCAL_TRACKS, saved.tracks.size)
        assertEquals(MAX_LOCAL_TRACKS, saved.tracks.map { it.id }.toSet().size)
        disk.remove(LOCAL_LIBRARY_KEY)
        restart()
        seed("tracks", legacy(*locators, orphan))
        assertNull(LocalLibraryStore(prefs).read())
        seed("tracks", legacy(original, original))
        assertNull(LocalLibraryStore(prefs).read())
        assertFalse(LOCAL_LIBRARY_KEY in disk)
        assertEquals(1, commits)
    }

    @Test fun onlyCommittedFolderActivatesStickyV2AndKeepsV1Identity() {
        val direct = LocalTrackReference(LocalTrackId.create(), original, "雪.mp3")
        val initial = LocalLibrarySnapshot(listOf(direct), setOf(direct.id))
        val store = LocalLibraryStore(prefs)
        assertTrue(store.save(initial))
        assertEquals(1, JSONObject(disk[LOCAL_LIBRARY_KEY] as String).getInt("version"))
        restart()
        val reopened = LocalLibraryStore(prefs)
        assertEquals(initial, reopened.read())
        assertEquals(1, commits)
        val root = LocalTreeLease(LocalTreeLeaseId.create(), "content://provider.one/tree/primary%3AMusic", true)
        val child = LocalTrackReference(LocalTrackId.create(), LocalAudioSource.TreeChild(root.id, "primary:Music/雪.mp3"), "雪.mp3")
        val expected = initial.copy(tracks = listOf(child, direct), favorites = setOf(child.id, direct.id), trees = listOf(root))
        assertTrue(reopened.save(expected))
        assertEquals(2, JSONObject(disk[LOCAL_LIBRARY_KEY] as String).getInt("version"))
        restart()
        val v2 = LocalLibraryStore(prefs)
        assertEquals(expected, v2.read())
        val removed = expected.withoutTrack(child.id)
        assertEquals(root.readGrantUri, removed.releaseAfterCommit)
        assertEquals(initial, removed.snapshot)
        assertTrue(v2.save(removed.snapshot))
        assertEquals(2, JSONObject(disk[LOCAL_LIBRARY_KEY] as String).getInt("version"))
        restart()
        assertEquals(initial, LocalLibraryStore(prefs).read())
    }

    @Test fun rootPermissionsAreExactAndAdoptedRootsAreNeverReleased() {
        val tree = LocalTreeLease(LocalTreeLeaseId.create(), "content://provider.one/tree/dir", true)
        val prior = LocalTreeLease(LocalTreeLeaseId.create(), "content://provider.one/tree/other", false)
        fun child(lease: LocalTreeLease, doc: String) = LocalTrackReference(
            LocalTrackId.create(), LocalAudioSource.TreeChild(lease.id, doc), "same.mp3")
        val one = child(tree, "opaque/X")
        val two = child(tree, "opaque/Y")
        val elsewhere = child(prior, "opaque/X")
        val direct = LocalTrackReference(LocalTrackId.create(), original, "same.mp3")
        val state = LocalLibrarySnapshot(listOf(one, two, elsewhere, direct), setOf(one.id), listOf(tree, prior))
        assertTrue(LocalLibraryStore(prefs).save(state))
        assertEquals(setOf(one.id, two.id), state.retainedIdsWithReadGrants(setOf(tree.readGrantUri)))
        assertEquals(setOf(elsewhere.id, direct.id), state.retainedIdsWithReadGrants(setOf(prior.readGrantUri, original)))
        assertTrue(state.retainedIdsWithReadGrants(setOf(tree.readGrantUri + "/document/opaque%2FX")).isEmpty())
        assertEquals(setOf(one.id), state.favorites)
        assertEquals(one.id, state.findSource(LocalAudioSource.TreeChild(checkNotNull(state.findTree(tree.readGrantUri)).id, "opaque/X"))?.id)
        assertEquals(elsewhere.id, state.findSource(LocalAudioSource.TreeChild(prior.id, "opaque/X"))?.id)
        assertNull(state.withoutTrack(one.id).releaseAfterCommit)
        assertEquals(tree.readGrantUri, state.withoutTrack(one.id).snapshot.withoutTrack(two.id).releaseAfterCommit)
        assertNull(state.withoutTrack(elsewhere.id).releaseAfterCommit)
        assertNull(state.findTree("content://provider.two/tree/dir"))
    }

    @Test fun undeclaredOrUnusedRootsAndUnknownDiskFieldsDoNotOverwrite() {
        val store = LocalLibraryStore(prefs)
        val root = LocalTreeLease(LocalTreeLeaseId.create(), "content://provider.one/tree/e%2FF", true)
        val direct = LocalTrackReference(LocalTrackId.create(), original, "direct")
        assertTrue(store.save(LocalLibrarySnapshot(listOf(direct))))
        val before = disk[LOCAL_LIBRARY_KEY]
        val child = LocalTrackReference(LocalTrackId.create(), LocalAudioSource.TreeChild(root.id, "Z"), "folder")
        assertFalse(store.save(LocalLibrarySnapshot(listOf(child))))
        assertFalse(store.save(LocalLibrarySnapshot(listOf(direct), trees = listOf(root))))
        assertFalse(store.save(LocalLibrarySnapshot(listOf(child), trees = listOf(root.copy(readGrantUri = root.readGrantUri + "/document/Z")))))
        assertEquals(before, disk[LOCAL_LIBRARY_KEY])
        val unknown = JSONObject(before as String).put("unknown", true).toString()
        seed(LOCAL_LIBRARY_KEY, unknown)
        val blocked = LocalLibraryStore(prefs)
        assertFalse(blocked.save(LocalLibrarySnapshot()))
        assertNull(blocked.read())
        assertEquals(unknown, disk[LOCAL_LIBRARY_KEY])
    }

    @Test fun failedV2WriteCannotEraseConfirmedV1IdentityOrFavorite() {
        val direct = LocalTrackReference(LocalTrackId.create(), original, "source")
        val v1 = LocalLibrarySnapshot(listOf(direct), setOf(direct.id))
        val store = LocalLibraryStore(prefs)
        assertTrue(store.save(v1))
        val before = disk[LOCAL_LIBRARY_KEY]
        val root = LocalTreeLease(LocalTreeLeaseId.create(), "content://provider.one/tree/root", true)
        val child = LocalTrackReference(LocalTrackId.create(), LocalAudioSource.TreeChild(root.id, "one"), "child")
        failCommit = true
        assertFalse(store.save(v1.copy(tracks = v1.tracks + child, trees = listOf(root))))
        assertNotEquals(before, memory[LOCAL_LIBRARY_KEY])
        assertNull(store.read())
        assertEquals(before, disk[LOCAL_LIBRARY_KEY])
        restart()
        failCommit = false
        assertEquals(v1, LocalLibraryStore(prefs).read())
    }

    private val movieUri = "content://provider.one/document/film%20with%20sound.mp4"
    private fun movie(uri: String = movieUri, grant: VideoReadGrant = VideoReadGrant.Acquired) =
        LocalTrackReference(LocalTrackId.create(), LocalAudioSource.Direct(uri, grant), "same.mp4")

    @Test fun videoV3PreservesV2IdsTreeFavoritesAndExactGrantsThroughRestart() {
        val tree = LocalTreeLease(LocalTreeLeaseId.create(), "content://provider.one/tree/albums", true)
        val child = LocalTrackReference(LocalTrackId.create(), LocalAudioSource.TreeChild(tree.id, "A"), "a.mp3")
        val direct = LocalTrackReference(LocalTrackId.create(), original, "a.mp3")
        val audio = LocalLibrarySnapshot(listOf(child, direct), setOf(direct.id), listOf(tree))
        val store = LocalLibraryStore(prefs)
        assertTrue(store.save(audio))
        val video = movie()
        val another = movie("content://provider.two/document/other", VideoReadGrant.Adopted)
        val mixed = audio.copy(tracks = listOf(video, another) + audio.tracks, favorites = audio.favorites + video.id)
        assertTrue(store.save(mixed))
        assertEquals(3, JSONObject(disk[LOCAL_LIBRARY_KEY] as String).getInt("version"))
        restart()
        val reopened = LocalLibraryStore(prefs)
        assertEquals(mixed, reopened.read())
        assertEquals(setOf(child.id, direct.id), mixed.retainedIdsWithReadGrants(setOf(tree.readGrantUri, original)))
        assertEquals(setOf(video.id), mixed.retainedIdsWithReadGrants(setOf(movieUri)))
        assertNull(mixed.withoutTrack(another.id).releaseAfterCommit)
        assertEquals(movieUri, mixed.withoutTrack(video.id).releaseAfterCommit)
        val removed = mixed.withoutTrack(video.id).snapshot.withoutTrack(another.id).snapshot
        assertEquals(audio, removed)
        assertTrue(reopened.save(removed))
        assertEquals(3, JSONObject(disk[LOCAL_LIBRARY_KEY] as String).getInt("version"))
        restart()
        assertEquals(audio, LocalLibraryStore(prefs).read())
    }

    @Test fun audioAndVideoCannotAliasOneUriEvenUnderDifferentGrantOwnership() {
        val store = LocalLibraryStore(prefs)
        val audio = LocalTrackReference(LocalTrackId.create(), movieUri, "unchanged")
        val video = movie()
        assertFalse(store.save(LocalLibrarySnapshot(listOf(audio, video))))
        assertFalse(store.save(LocalLibrarySnapshot(listOf(video, movie(grant = VideoReadGrant.Adopted)))))
        assertFalse(store.save(LocalLibrarySnapshot(listOf(movie("content://provider/tree/music")))))
        assertEquals(0, commits)
    }

    @Test fun v2CannotSmuggleVideoAndV3RejectsMissingOrUnknownOwnership() {
        assertTrue(LocalLibraryStore(prefs).save(LocalLibrarySnapshot(listOf(movie()))))
        val good = disk[LOCAL_LIBRARY_KEY] as String
        fun source(root: JSONObject) = root.getJSONArray("tracks").getJSONObject(0).getJSONObject("source")
        val invalid = listOf(
            JSONObject(good).put("version", 2),
            JSONObject(good).put("version", 4),
            JSONObject(good).apply { source(this).remove("mayRelease") },
            JSONObject(good).apply { source(this).put("mayRelease", "yes") },
            JSONObject(good).apply { source(this).put("kind", "web") },
            JSONObject(good).apply { source(this).put("url", "https://example.invalid/") },
        )
        for (bad in invalid) {
            seed(LOCAL_LIBRARY_KEY, bad.toString())
            val store = LocalLibraryStore(prefs)
            assertNull(store.read())
            assertFalse(store.save(LocalLibrarySnapshot()))
            assertEquals(bad.toString(), disk[LOCAL_LIBRARY_KEY])
        }
        assertEquals(1, commits)
    }

    @Test fun failedVideoCommitNeverReplacesAudioOrFavoriteOnDisk() {
        val legacy = LocalTrackReference(LocalTrackId.create(), original, "old")
        val audio = LocalLibrarySnapshot(listOf(legacy), setOf(legacy.id))
        val store = LocalLibraryStore(prefs)
        assertTrue(store.save(audio))
        val old = disk[LOCAL_LIBRARY_KEY]
        failCommit = true
        assertFalse(store.save(audio.copy(tracks = listOf(movie(), legacy))))
        assertNotEquals(memory[LOCAL_LIBRARY_KEY], old)
        assertNull(store.read())
        assertFalse(store.save(LocalLibrarySnapshot()))
        assertEquals(old, disk[LOCAL_LIBRARY_KEY])
        restart()
        assertEquals(audio, LocalLibraryStore(prefs).read())
    }
}
