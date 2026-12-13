package com.earhaven.rebuild

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FavoriteStoreTest {
    private val first = "content://provider.one/document/folder%2F雪.mp3"
    private val second = "content://provider.two/document/folder%2F雪.mp3"

    // Emulate the preference boundary, including aliasing. Exercise the real store, not a
    // second implementation of its filtering/toggle logic. No Android runtime is needed.
    private var stored: Any? = null
    private var pending: Set<*>? = null
    private val prefs = Proxy.newProxyInstance(
        javaClass.classLoader,
        arrayOf(SharedPreferences::class.java, SharedPreferences.Editor::class.java),
    ) { proxy, method, args ->
        when (method.name) {
            "getStringSet" -> {
                assertEquals("favoriteTrackIds", args[0])
                stored as Set<*>?
            }
            "edit" -> proxy
            "putStringSet" -> {
                assertEquals("favoriteTrackIds", args[0])
                pending = args[1] as Set<*>
                proxy
            }
            "apply" -> { stored = pending; null }
            else -> error("Unexpected preference operation: ${method.name}")
        }
    } as SharedPreferences

    @Test fun additionsAndRemovalsSurviveReopeningWithoutMergingSameNamedTracks() {
        val store = FavoriteStore(prefs)
        val original = store.read()
        val pair = store.toggle(store.toggle(original, first), second)
        assertTrue(original.isEmpty())
        assertTrue(store.read().isEmpty()) // Toggling alone does not persist temporary grants.
        store.write(pair)
        val reopened = FavoriteStore(prefs)
        assertEquals(setOf(first, second), reopened.read())
        reopened.write(reopened.toggle(reopened.read(), first))
        assertEquals(setOf(second), FavoriteStore(prefs).read())
        assertEquals(setOf(first, second), pair)
        reopened.write(emptySet())
        assertTrue(FavoriteStore(prefs).read().isEmpty())
    }

    @Test fun submittedAndReturnedSetsDoNotAliasStoredMembership() {
        val store = FavoriteStore(prefs)
        val input = mutableSetOf(first, second)
        store.write(input)
        input.clear()
        val returned = store.read()
        assertEquals(setOf(first, second), returned)
        (returned as? MutableSet<String>)?.clear()
        assertEquals(setOf(first, second), store.read())
    }

    @Test fun wrongTypeAndMalformedKeysAreIgnoredOnReadAndWrite() {
        val store = FavoriteStore(prefs)
        stored = "obsolete"
        assertTrue(store.read().isEmpty())
        val invalid = setOf("", "file:///song", "https://site/song", "content:///a",
            "content://provider/bad%xx", "content://provider/" + "a".repeat(16_384))
        stored = invalid + setOf(null, 10, first)
        assertEquals(setOf(first), store.read())
        store.write(invalid + second)
        assertEquals(setOf(second), stored)
    }

    @Test fun membershipCannotExceedLibraryCapacity() {
        val store = FavoriteStore(prefs)
        val ids = (1..110).mapTo(linkedSetOf()) { "content://music/$it" }
        stored = ids
        assertEquals(96, store.read().size)
        store.write(ids)
        assertEquals(ids.take(96).toSet(), stored)
        assertEquals(store.read(), store.toggle(store.read(), first))
    }
}
