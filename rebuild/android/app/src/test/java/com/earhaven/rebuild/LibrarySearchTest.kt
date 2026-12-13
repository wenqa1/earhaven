package com.earhaven.rebuild

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibrarySearchTest {
    @Test fun blankSearchMatchesAnyTitle() {
        val search = LibrarySearch("  　 ")
        assertTrue(search.isEmpty)
        assertTrue(search.matches("音轨.flac"))
    }

    @Test fun everyWordMustMatchRegardlessOfOrderAndCase() {
        val search = LibrarySearch("take\tPiano")
        assertTrue(search.matches("01 – PIANO Take 3.flac"))
        assertFalse(search.matches("01 – PIANO Live.flac"))
    }

    @Test fun chineseAndFullWidthAsciiAreSearchable() {
        val search = LibrarySearch("海 ０２")
        assertTrue(search.matches("深海 02.m4a"))
        assertFalse(search.matches("深海 03.m4a"))
    }

    @Test fun canonicalAccentsMatchButDifferentNamesDoNot() {
        val search = LibrarySearch("Cafe\u0301")
        assertTrue(search.matches("Café recorded"))
        assertFalse(search.matches("Cafe recorded"))
    }
}
