package com.earhaven.rebuild

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebDavAddressCheckTest {
    private fun canonical(raw: String): String {
        val address = checkWebDavAddress(raw) as WebDavAddressCheck.Valid
        return address.scope.rootUri.toASCIIString()
    }

    @Test fun acceptsOnlyAnExplicitHttpsHostAndFolder() {
        assertEquals("https://music.example.invalid/library/", canonical("HtTpS://Music.example.invalid:443/library"))
        assertEquals("https://music.example.invalid/", canonical("https://music.example.invalid"))
        assertEquals("https://[fd00::50]:8443/share/", canonical("https://[FD00::50]:8443/share"))
        assertEquals("https://192.0.2.30/share/", canonical("https://192.0.2.30/share"))
    }

    @Test fun rawUnicodeAndSpacesInFolderAreEncodedWithoutDoubleEncoding() {
        val expected = "https://music.example.invalid/%E9%9B%A8%E5%A4%9C/Morning%20Mix/"
        assertEquals(expected, canonical("https://music.example.invalid/雨夜/Morning Mix"))
        assertEquals(expected, canonical("https://music.example.invalid/%e9%9b%a8%e5%a4%9c/Morning%20Mix"))
        assertEquals("https://music.example.invalid/%F0%9F%8C%A7a/", canonical("https://music.example.invalid/🌧a"))
    }

    @Test fun inputIsNotTurnedIntoAnAddressByGuessingTheScheme() {
        assertEquals(WebDavAddressCheck.Invalid.Missing, checkWebDavAddress(" "))
        for (value in listOf("music.example.invalid/share", "http://music.example.invalid/share", "//music.example.invalid/share",
                " https://music.example.invalid/share")) {
            assertEquals(WebDavAddressCheck.Invalid.RequiresHttps, checkWebDavAddress(value))
        }
    }

    @Test fun doesNotAcceptLoginParametersOrFragment() {
        for (value in listOf("https://listener@example.invalid/share", "https://example.invalid/share?x=1",
                "https://example.invalid/share#folder", "https://listener:password@example.invalid/")) {
            assertEquals(WebDavAddressCheck.Invalid.AddressExtras, checkWebDavAddress(value))
        }
        assertEquals("https://music.example.invalid/at@dawn/", canonical("https://music.example.invalid/at@dawn"))
    }

    @Test fun strictScopeParserRemainsAuthorityOnHostAndFolder() {
        for (value in listOf(
            "https:///share", "https://müsic.example.invalid/share", "https://music.example.invalid:00080/share",
            "https://music.example.invalid/a//b", "https://music.example.invalid/a/../b",
            "https://music.example.invalid/a%zz", "https://music.example.invalid/a\nb",
            "https://music.example.invalid/end  ", "https://music.example.invalid/invisible\u202Epath",
            "https://music.example.invalid/\uD800", "https://music.example.invalid/share\\folder",
        )) {
            assertEquals(WebDavAddressCheck.Invalid.HostOrFolder, checkWebDavAddress(value))
        }
    }

    @Test fun boundsPastedAndEncodedInput() {
        val authority = "https://music.example.invalid/"
        assertEquals(WebDavAddressCheck.Invalid.TooLong, checkWebDavAddress(authority + "x".repeat(DAV_URI_LIMIT)))
        val part = "雨".repeat(80)
        assertEquals(240, part.toByteArray(Charsets.UTF_8).size)
        val input = authority + List(12) { part }.joinToString("/")
        assertTrue(input.length < DAV_URI_LIMIT)
        assertEquals(WebDavAddressCheck.Invalid.TooLong, checkWebDavAddress(input))
    }

    @Test fun successfulStatusDoesNotRenderTheTypedAddressInDiagnostics() {
        val value = "https://music.example.invalid/private-folder"
        val result = checkWebDavAddress(value)
        assertTrue(result is WebDavAddressCheck.Valid)
        assertFalse(result.toString().contains("private-folder"))
        assertFalse(result.toString().contains("music.example.invalid"))
    }
}
