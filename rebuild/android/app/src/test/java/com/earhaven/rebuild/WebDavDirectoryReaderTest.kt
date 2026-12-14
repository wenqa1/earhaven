package com.earhaven.rebuild

import java.net.URI
import java.util.UUID
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class WebDavDirectoryReaderTest {
    private class Bytes(private val data: ByteArray) : DavReadBody {
        var seen = 0
            private set
        var closed = false
            private set
        override suspend fun read(into: ByteArray, length: Int): Int {
            check(!closed && length in 1..into.size)
            if (seen == data.size) return -1
            val n = minOf(length, data.size - seen)
            System.arraycopy(data, seen, into, 0, n)
            seen += n
            return n
        }
        override fun close() { closed = true }
    }

    private val scope = checkNotNull(WebDavScope.fromRoot("https://music.example.test/music/"))
    private val root = SourceNode(checkNotNull(SourceKey.parse("fixture")), checkNotNull(SourceKey.parse("root")))
    private val session = UUID.randomUUID()
    private val request = SourceRequest(session, 1, root)
    private fun reader(loader: DavBodyLoader) = WebDavDirectoryReader(scope, root, session, loader)
    private fun xml(vararg entries: Pair<String, Boolean>): ByteArray {
        val rows = entries.joinToString("") { (href, folder) ->
            val kind = if (folder) "<d:collection/>" else ""
            "<d:response><d:href>$href</d:href><d:propstat><d:prop><d:resourcetype>$kind</d:resourcetype></d:prop>" +
                "<d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>"
        }
        return "<d:multistatus xmlns:d=\"DAV:\">$rows</d:multistatus>".toByteArray()
    }

    @Test fun explicitReadKeepsOpaqueChildAndClosesBody() = runBlocking {
        val bodies = mutableListOf<Bytes>()
        val r = reader { wire ->
            assertEquals("PROPFIND", wire.method)
            assertEquals(mapOf("Depth" to "1", "Content-Type" to "application/xml; charset=utf-8", "Accept-Encoding" to "identity"), wire.headers)
            assertTrue(wire.body().decodeToString().contains("<d:resourcetype/>"))
            val path = wire.target.rawPath
            assertEquals("https://music.example.test$path", wire.target.toASCIIString())
            val data = when (path) {
                "/music/" -> xml("/music/" to true, "/music/album/" to true, "/music/track.wav" to false)
                "/music/album/" -> xml("/music/album/" to true)
                else -> error("Unexpected fixture URL")
            }
            DavReadReply(207, wire.target, null, Bytes(data).also { bodies.add(it) })
        }
        assertTrue(bodies.isEmpty())
        val page = r.readExplicit(request, r.root)
        assertEquals(request, page.request)
        val listing = (page.response as SourceResponse.Listed).listing
        assertTrue(listing.complete)
        assertEquals(listOf(SourceEntryKind.Folder, SourceEntryKind.File), listing.entries.map { it.kind })
        val folder = page.folders.getValue(listing.entries.first().node)
        val child = r.readExplicit(SourceRequest(session, 2, folder.node), folder).response as SourceResponse.Listed
        assertTrue(child.listing.confirmedEmpty)
        assertTrue(bodies.size == 2 && bodies.all { it.closed })
    }

    @Test fun rejectsWrongSessionOwnerOrScopeBeforeDispatch() = runBlocking {
        val r = reader { error("Should not dispatch") }
        val failed = SourceResponse.Failed(SourceFailure.InvalidListing)
        assertEquals(failed, r.readExplicit(request.copy(session = UUID.randomUUID()), r.root).response)
        assertEquals(failed, r.readExplicit(request.copy(generation = 0), r.root).response)
        val foreign = reader { error("Should not dispatch") }
        assertEquals(failed, r.readExplicit(request, foreign.root).response)
        listOf("https://other.example.test/music/", "https://music.example.test/elsewhere/").forEach { url ->
            val folder = WebDavDirectoryReader.Folder(r.root.owner, root, URI(url))
            assertEquals(failed, r.readExplicit(request, folder).response)
        }
    }

    @Test fun typedStatusesAndMismatchedResponseNeverReadBody() = runBlocking {
        mapOf(401 to SourceFailure.AuthenticationRequired, 403 to SourceFailure.Forbidden, 302 to SourceFailure.Redirect,
            206 to SourceFailure.InvalidListing).forEach { (status, reason) ->
            val body = Bytes(byteArrayOf(0))
            val r = reader { DavReadReply(status, it.target, null, body) }
            assertEquals(SourceResponse.Failed(reason), r.readExplicit(request, r.root).response)
            assertTrue(body.closed)
            assertEquals(0, body.seen)
        }
        val body = Bytes(byteArrayOf(0))
        val r = reader { DavReadReply(207, URI("https://other.example.test/music/"), null, body) }
        assertEquals(SourceResponse.Failed(SourceFailure.InvalidListing), r.readExplicit(request, r.root).response)
        assertTrue(body.closed)
        assertEquals(0, body.seen)
    }

    @Test fun declaredAndObservedLengthAreIndependentlyBounded() = runBlocking {
        assertEquals(20, collectDavBody(Bytes(ByteArray(20)), 20).size)
        suspend fun checkLimit(declared: Long?, readCount: Int) {
            val body = Bytes(ByteArray(DAV_XML_MAX_BYTES + 32))
            val r = reader { DavReadReply(207, it.target, declared, body) }
            assertEquals(SourceResponse.Failed(SourceFailure.Limit), r.readExplicit(request, r.root).response)
            assertEquals(readCount, body.seen)
            assertTrue(body.closed)
        }
        checkLimit(1L, DAV_XML_MAX_BYTES + 1)
        checkLimit(DAV_XML_MAX_BYTES.toLong() + 1, 0)
    }

    @Test fun unconfirmedEmptyAndTypedLoaderErrorsStayDistinct() = runBlocking {
        val r = reader { DavReadReply(207, it.target, null, Bytes(xml())) }
        val listing = (r.readExplicit(request, r.root).response as SourceResponse.Listed).listing
        assertFalse(listing.confirmedEmpty)
        assertFalse(listing.complete)
        listOf(SourceFailure.Offline, SourceFailure.TimedOut, SourceFailure.Unreachable, SourceFailure.Certificate).forEach { reason ->
            val reader = reader { throw DavLoadFailure(reason) }
            assertEquals(SourceResponse.Failed(reason), reader.readExplicit(request, reader.root).response)
        }
    }

    @Test fun cancellationClosesTheBodyAndDoesNotReturnAnOutcome() = runBlocking {
        var closed = false
        val body = object : DavReadBody {
            override suspend fun read(into: ByteArray, length: Int): Int = awaitCancellation()
            override fun close() { closed = true }
        }
        val r = reader { DavReadReply(207, it.target, null, body) }
        var returned = false
        val work = launch(start = CoroutineStart.UNDISPATCHED) { r.readExplicit(request, r.root); returned = true }
        work.cancelAndJoin()
        assertTrue(closed)
        assertFalse(returned)
    }
}
