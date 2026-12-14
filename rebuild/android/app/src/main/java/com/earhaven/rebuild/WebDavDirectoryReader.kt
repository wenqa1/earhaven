package com.earhaven.rebuild

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.net.URI
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Wire intent for a future audited transport. Constructing the intent does not open a connection. */
internal class DavReadRequest internal constructor(val target: URI) {
    val method = "PROPFIND"
    val headers: Map<String, String> get() = mapOf(
        "Depth" to "1", "Content-Type" to "application/xml; charset=utf-8", "Accept-Encoding" to "identity",
    )
    fun body(): ByteArray =
        "<d:propfind xmlns:d=\"DAV:\"><d:prop><d:resourcetype/></d:prop></d:propfind>".toByteArray(Charsets.UTF_8)
}

internal interface DavReadBody : Closeable {
    /** Return -1 at EOF, fill at most length, and make cancellation interrupt the read. */
    suspend fun read(into: ByteArray, length: Int): Int
}

internal class DavReadReply(
    val status: Int, val responseUri: URI, val declaredLength: Long?, val body: DavReadBody?,
) : Closeable {
    override fun close() { try { body?.close() } catch (_: IOException) { } }
}

/** No production loader yet. It must use system HTTPS trust and hostname verification,
 * refuse all redirects, disable cookies/cache/ambient auth, and close on cancellation. */
internal fun interface DavBodyLoader {
    suspend fun fetch(request: DavReadRequest): DavReadReply
}

internal class DavLoadFailure(val kind: SourceFailure) : IOException()
private class DavBodyLimit : IOException()

internal suspend fun collectDavBody(body: DavReadBody, limit: Int = DAV_XML_MAX_BYTES): ByteArray {
    require(limit in 1..DAV_XML_MAX_BYTES)
    val bytes = ByteArrayOutputStream(minOf(8192, limit))
    val chunk = ByteArray(minOf(8192, limit + 1))
    var seen = 0
    while (true) {
        currentCoroutineContext().ensureActive()
        val requested = minOf(chunk.size, limit + 1 - seen)
        val got = body.read(chunk, requested)
        currentCoroutineContext().ensureActive()
        if (got == -1) return bytes.toByteArray()
        if (got !in 1..requested) throw IOException()
        if (got > limit - seen) throw DavBodyLimit()
        bytes.write(chunk, 0, got)
        seen += got
    }
}

internal class WebDavDirectoryReader(
    private val scope: WebDavScope,
    rootNode: SourceNode,
    private val session: UUID,
    private val loader: DavBodyLoader,
) {
    // Folder locators have no UI/string/serialization API and are scoped to this reader.
    internal class Folder internal constructor(internal val owner: Any, val node: SourceNode, internal val uri: URI)
    internal class Page(val request: SourceRequest, val response: SourceResponse, val folders: Map<SourceNode, Folder> = emptyMap())
    private val owner = Any()
    val root = Folder(owner, rootNode, scope.rootUri)

    /** Caller gives it the reducer's exact pending request. Never retain folders from a late Page. */
    suspend fun readExplicit(request: SourceRequest, folder: Folder): Page {
        fun reject(kind: SourceFailure) = Page(request, SourceResponse.Failed(kind))
        currentCoroutineContext().ensureActive()
        if (request.session != session || request.generation <= 0L || request.node != folder.node ||
            folder.owner !== owner || folder.node.endpoint != root.node.endpoint
        ) return reject(SourceFailure.InvalidListing)
        val uri = scope.validateRequest(folder.uri, collection = true) ?: return reject(SourceFailure.InvalidListing)
        return try {
            loader.fetch(DavReadRequest(uri)).use { reply ->
                currentCoroutineContext().ensureActive()
                if (reply.responseUri.toASCIIString() != uri.toASCIIString()) return reject(SourceFailure.InvalidListing)
                when (reply.status) {
                    401 -> return reject(SourceFailure.AuthenticationRequired)
                    403 -> return reject(SourceFailure.Forbidden)
                    in 300..399 -> return reject(SourceFailure.Redirect)
                    207 -> Unit
                    else -> return reject(SourceFailure.InvalidListing)
                }
                if (reply.declaredLength?.let { it > DAV_XML_MAX_BYTES.toLong() } == true) return reject(SourceFailure.Limit)
                val body = reply.body ?: return reject(SourceFailure.InvalidListing)
                val listing = parseDavDepthOne(scope, uri, reply.status, collectDavBody(body))
                currentCoroutineContext().ensureActive()
                when (listing) {
                    is DavFeed.Rejected -> reject(if (listing.reason == DavFeedError.TooLarge)
                        SourceFailure.Limit else SourceFailure.InvalidListing)
                    is DavFeed.Listing -> {
                        val folders = linkedMapOf<SourceNode, Folder>()
                        val rows = listing.entries.map { entry ->
                            val node = SourceNode(root.node.endpoint, checkNotNull(SourceKey.parse(UUID.randomUUID().toString())))
                            if (entry.collection) folders[node] = Folder(owner, node, entry.uri)
                            SourceEntry(node, entry.name, if (entry.collection) SourceEntryKind.Folder else SourceEntryKind.File)
                        }
                        Page(request, SourceResponse.Listed(
                            SourceListing(folder.node, rows, listing.selfConfirmed, listing.rejectedRows),
                        ), folders.toMap())
                    }
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: DavBodyLimit) {
            currentCoroutineContext().ensureActive()
            reject(SourceFailure.Limit)
        } catch (problem: DavLoadFailure) {
            currentCoroutineContext().ensureActive()
            reject(problem.kind)
        } catch (_: IOException) {
            currentCoroutineContext().ensureActive()
            reject(SourceFailure.InvalidListing)
        }
    }
}
