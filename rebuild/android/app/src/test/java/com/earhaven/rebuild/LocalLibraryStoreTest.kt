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
        assertEquals(listOf(original, sameName), saved.tracks.map { it.uri })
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
        assertEquals(original, LocalLibraryStore(prefs).read()?.tracks?.single()?.uri)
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
}
