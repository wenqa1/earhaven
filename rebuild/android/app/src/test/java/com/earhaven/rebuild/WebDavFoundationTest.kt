package com.earhaven.rebuild

import java.net.URI
import org.junit.Assert.*
import org.junit.Test

class WebDavFoundationTest {
    private val scope = checkNotNull(WebDavScope.fromRoot("https://music.example.invalid/dav/library"))
    private fun response(href: String, type: String = "", status: Int = 200) =
        "<d:response><d:href>$href</d:href><d:propstat><d:prop>" +
            "<d:resourcetype>$type</d:resourcetype></d:prop>" +
            "<d:status>HTTP/1.1 $status</d:status></d:propstat></d:response>"
    private fun xml(rows: String) = "<d:multistatus xmlns:d=\"DAV:\">$rows</d:multistatus>".encodeToByteArray()
    private fun feed(rows: String, status: Int = 207) = parseDavDepthOne(scope, scope.rootUri, status, xml(rows))

    @Test fun checksCanonicalOriginAndRoot() {
        assertEquals("https://music.example.invalid/dav/library/", scope.rootUri.toString())
        assertEquals(scope.rootUri, scope.validateRequest(URI("https://MUSIC.example.invalid:443/dav/%6cibrary/"), true))
        for (uri in listOf("http://music.example.invalid/dav/library/", "https://music.example.invalid:444/dav/library/",
            "https://music.example.invalid/dav/library-elsewhere/", "https://other.example.invalid/dav/library/",
            "https://music.example.invalid/dav/library/?mode=test", "https://music.example.invalid/dav/library/#test")) {
            assertNull(scope.validateRequest(URI(uri), true))
        }
        assertNull(WebDavScope.fromRoot("https://music.example.invalid:/dav"))
        assertNotNull(WebDavScope.fromRoot("https://[2001:db8::1]:8443/dav/"))
    }

    @Test fun resolvesOnlyImmediateMembersAndKeepsWireIdentity() {
        val valid = scope.resolveMember(scope.rootUri, "/dav/library/%E9%9B%AA%20%231.mp3", false) as DavMember.Child
        assertEquals("雪 #1.mp3", valid.location.name)
        assertTrue(valid.location.uri.rawPath.endsWith("/%E9%9B%AA%20%231.mp3"))
        assertEquals(DavMember.Self, scope.resolveMember(scope.rootUri, "/dav/library", true))
        for (href in listOf("track.mp3", "/dav/library/sub/track.mp3", "/dav/library-elsewhere/track.mp3",
            "/dav/library//track.mp3", "/dav/library/file.mp3/")) {
            assertEquals(DavMember.Rejected, scope.resolveMember(scope.rootUri, href, false))
        }
        val listed = feed(response("/dav/library/A+B.m4a") + response("/dav/library/A%2bB.m4a") +
            response("/dav/library/%41+B.m4a")) as DavFeed.Listing
        assertEquals(listOf("A+B.m4a", "A+B.m4a"), listed.entries.map { it.name })
        assertEquals(listOf("/dav/library/A+B.m4a", "/dav/library/A%2BB.m4a"), listed.entries.map { it.uri.rawPath })
    }

    @Test fun responseStatusesAndDirectoryConfirmationAreNotGuessed() {
        val own = response("/dav/library/", "<d:collection/>")
        val rows = own + response("/dav/library/Sub/", "<d:collection/>") +
            response("/dav/library/%E9%9B%AA%20%231.mp3") + response("/dav/library/not-listed.mp3", status = 403) +
            response("https://other.example.invalid/dav/library/foreign.mp3") +
            "<d:response><d:href>/dav/library/moved</d:href><d:status>HTTP/1.1 302 Found</d:status></d:response>"
        val listed = feed(rows) as DavFeed.Listing
        assertTrue(listed.selfConfirmed)
        assertEquals(listOf("Sub", "雪 #1.mp3"), listed.entries.map { it.name })
        assertEquals(3, listed.rejectedRows)
        assertTrue((feed(own) as DavFeed.Listing).selfConfirmed)
        assertFalse((feed("") as DavFeed.Listing).selfConfirmed)
        assertEquals(DavFeed.Rejected(DavFeedError.Redirect), feed(rows, 302))
        assertEquals(DavFeed.Rejected(DavFeedError.HttpStatus), feed(rows, 200))
    }

    @Test fun rejectsConflictingTypesAndUnrecognizedNamespace() {
        val listed = feed(response("/dav/library/same") + response("/dav/library/same/", "<d:collection/>") +
            response("/dav/library/unknown", "<x:collection xmlns:x=\"urn:other\"/>")) as DavFeed.Listing
        assertTrue(listed.entries.isEmpty())
        assertFalse(listed.selfConfirmed)
        assertEquals(3, listed.rejectedRows)
        val wrong = "<d:multistatus xmlns:d=\"urn:not-dav\"/>".encodeToByteArray()
        assertEquals(DavFeed.Rejected(DavFeedError.InvalidXml), parseDavDepthOne(scope, scope.rootUri, 207, wrong))
    }

    @Test fun invalidXmlAndBudgetsDoNotYieldPartialData() {
        val unsupported = "<!DOCTYPE multistatus><multistatus xmlns=\"DAV:\"/>".encodeToByteArray()
        assertEquals(DavFeed.Rejected(DavFeedError.InvalidXml), parseDavDepthOne(scope, scope.rootUri, 207, unsupported))
        assertEquals(DavFeed.Rejected(DavFeedError.InvalidXml), parseDavDepthOne(scope, scope.rootUri, 207, byteArrayOf(0xC0.toByte())))
        assertEquals(DavFeed.Rejected(DavFeedError.TooLarge), parseDavDepthOne(scope, scope.rootUri, 207, ByteArray(DAV_XML_MAX_BYTES + 1)))
        assertEquals(DavFeed.Rejected(DavFeedError.TooLarge), feed("<d:response/>".repeat(DAV_XML_MAX_ROWS + 1)))
        assertEquals(DavFeed.Rejected(DavFeedError.TooLarge), feed("<d:extra>".repeat(DAV_XML_MAX_DEPTH) + "</d:extra>".repeat(DAV_XML_MAX_DEPTH)))
        assertEquals(DavFeed.Rejected(DavFeedError.TooLarge), feed("<d:extra/>".repeat(DAV_XML_MAX_ELEMENTS)))
    }
}
