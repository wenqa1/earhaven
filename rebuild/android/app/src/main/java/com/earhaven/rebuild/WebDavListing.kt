package com.earhaven.rebuild

import java.io.StringReader
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.EntityResolver
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.SAXParseException
import org.xml.sax.helpers.DefaultHandler

internal const val DAV_XML_MAX_BYTES = 512 * 1024
internal const val DAV_XML_MAX_DEPTH = 24
internal const val DAV_XML_MAX_ELEMENTS = 12_000
internal const val DAV_XML_MAX_ROWS = 512
private const val DAV = "DAV:"
private val statusLine = Regex("^HTTP/[0-9](?:\\.[0-9])? +([0-9]{3})(?: .*)?$")
private val redirectNames = setOf("location", "reftarget", "redirectref", "redirect-lifetime")

internal enum class DavFeedError { InvalidRequest, HttpStatus, Redirect, TooLarge, InvalidXml }
internal sealed interface DavFeed {
    /** A partial snapshot is never authority for removing local records. */
    data class Listing(val entries: List<DavLocation>, val selfConfirmed: Boolean, val rejectedRows: Int) : DavFeed
    data class Rejected(val reason: DavFeedError) : DavFeed
}

internal fun parseDavDepthOne(scope: WebDavScope, directory: URI, httpStatus: Int, body: ByteArray): DavFeed {
    val folder = scope.validateRequest(directory, collection = true) ?: return DavFeed.Rejected(DavFeedError.InvalidRequest)
    if (httpStatus in 300..399) return DavFeed.Rejected(DavFeedError.Redirect)
    if (httpStatus != 207) return DavFeed.Rejected(DavFeedError.HttpStatus)
    if (body.size > DAV_XML_MAX_BYTES) return DavFeed.Rejected(DavFeedError.TooLarge)
    val xml = runCatching {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(body)).toString().removePrefix("\uFEFF")
    }.getOrNull() ?: return DavFeed.Rejected(DavFeedError.InvalidXml)
    // Strict UTF-8 preflight makes markup recognition independent of parser-specific DTD switches.
    if ('\u0000' in xml || xml.contains("<!DOCTYPE", ignoreCase = true) || xml.contains("<!ENTITY", ignoreCase = true)) {
        return DavFeed.Rejected(DavFeedError.InvalidXml)
    }
    return try {
        val handler = DavXml(scope, folder)
        val reader = SAXParserFactory.newInstance().apply {
            isNamespaceAware = true
            isValidating = false
        }.newSAXParser().xmlReader
        reader.entityResolver = EntityResolver { _, _ -> throw SAXException("External markup disabled") }
        reader.contentHandler = handler
        reader.errorHandler = handler
        reader.parse(InputSource(StringReader(xml)))
        handler.result()
    } catch (_: DavBudget) {
        DavFeed.Rejected(DavFeedError.TooLarge)
    } catch (_: Exception) {
        DavFeed.Rejected(DavFeedError.InvalidXml)
    }
}

private class DavBudget : SAXException("DAV feed limit")
private data class DavNode(val namespace: String, val name: String)
private enum class DavField { Href, RowStatus, PropsStatus }
private data class DavCapture(val field: DavField, val depth: Int, val text: StringBuilder = StringBuilder())
private class DavProps {
    var status: String? = null
    var resource = false
    var collection = false
    var unsupported = false
}
private class DavRow {
    var href: String? = null
    var status: String? = null
    var invalid = false
    val props = mutableListOf<DavProps>()
}

private class DavXml(private val scope: WebDavScope, private val folder: URI) : DefaultHandler() {
    private val nodes = mutableListOf<DavNode>()
    private val entries = linkedMapOf<String, DavLocation>()
    private val conflicts = mutableSetOf<String>()
    private var row: DavRow? = null
    private var props: DavProps? = null
    private var capture: DavCapture? = null
    private var elements = 0
    private var responses = 0
    private var skipped = 0
    private var selfConfirmed = false
    private var sawRoot = false

    override fun startElement(uri: String, localName: String, qName: String, attributes: Attributes) {
        if (++elements > DAV_XML_MAX_ELEMENTS || nodes.size >= DAV_XML_MAX_DEPTH || attributes.length > 24) throw DavBudget()
        nodes += DavNode(uri, localName)
        if (nodes.size == 1) {
            if (!at("multistatus")) throw SAXException("Expected DAV multistatus")
            sawRoot = true
        }
        if (at("multistatus", "response")) {
            if (++responses > DAV_XML_MAX_ROWS) throw DavBudget()
            row = DavRow()
        }
        val active = row ?: return
        if (capture != null) throw SAXException("Expected scalar DAV field")
        if (uri == DAV && localName in redirectNames) active.invalid = true
        if (at("multistatus", "response", "propstat")) {
            if (active.props.size >= 32) throw DavBudget()
            props = DavProps().also { active.props += it }
        }
        if (at("multistatus", "response", "href")) capture = DavCapture(DavField.Href, nodes.size)
        if (at("multistatus", "response", "status")) capture = DavCapture(DavField.RowStatus, nodes.size)
        if (at("multistatus", "response", "propstat", "status")) capture = DavCapture(DavField.PropsStatus, nodes.size)
        val p = props ?: return
        if (at("multistatus", "response", "propstat", "prop", "resourcetype")) {
            if (p.resource) p.unsupported = true
            p.resource = true
        }
        if (nodes.size > 5 && inResourceType()) {
            if (nodes.size == 6 && uri == DAV && localName == "collection" && !p.collection) p.collection = true
            else p.unsupported = true
        }
    }

    override fun characters(ch: CharArray, start: Int, length: Int) {
        capture?.let {
            val max = if (it.field == DavField.Href) DAV_URI_LIMIT else 128
            if (it.text.length + length > max) throw DavBudget()
            it.text.append(ch, start, length)
        }
        if (inResourceType() && (start until start + length).any { !ch[it].isWhitespace() }) {
            props?.unsupported = true
        }
    }

    override fun endElement(uri: String, localName: String, qName: String) {
        val active = row
        val p = props
        val value = capture
        if (value != null && value.depth == nodes.size && active != null) {
            val clean = value.text.toString().trim()
            when (value.field) {
                DavField.Href -> if (active.href == null) active.href = clean else active.invalid = true
                DavField.RowStatus -> if (active.status == null) active.status = clean else active.invalid = true
                DavField.PropsStatus -> if (p?.status == null) p?.status = clean else active.invalid = true
            }
            capture = null
        }
        if (at("multistatus", "response", "propstat")) props = null
        if (at("multistatus", "response") && active != null) {
            finish(active)
            row = null
        }
        nodes.removeAt(nodes.lastIndex)
    }

    private fun finish(reply: DavRow) {
        val href = reply.href
        val resource = reply.props.singleOrNull { code(it.status) == 200 && it.resource }
        if (reply.invalid || href == null || (reply.status != null && code(reply.status) != 200) ||
            resource == null || resource.unsupported) {
            skipped++
            return
        }
        when (val member = scope.resolveMember(folder, href, resource.collection)) {
            DavMember.Self -> selfConfirmed = true
            DavMember.Rejected -> skipped++
            is DavMember.Child -> {
                val location = member.location
                val key = location.uri.rawPath.removeSuffix("/")
                if (key in conflicts) { skipped++; return }
                val prior = entries[key]
                if (prior == null) entries[key] = location
                else if (prior.collection != location.collection) {
                    entries.remove(key)
                    conflicts += key
                    skipped += 2
                }
            }
        }
    }

    private fun at(vararg names: String): Boolean = nodes.size == names.size && atPrefix(*names)
    private fun atPrefix(vararg names: String): Boolean = nodes.size >= names.size && names.indices.all { i ->
        nodes[i].namespace == DAV && nodes[i].name == names[i]
    }
    private fun inResourceType(): Boolean = atPrefix("multistatus", "response", "propstat", "prop", "resourcetype")
    private fun code(value: String?): Int? = value?.let { statusLine.matchEntire(it)?.groupValues?.get(1)?.toIntOrNull() }
    override fun error(e: SAXParseException): Unit = throw e
    override fun fatalError(e: SAXParseException): Unit = throw e

    fun result(): DavFeed = if (!sawRoot || nodes.isNotEmpty()) DavFeed.Rejected(DavFeedError.InvalidXml)
        else DavFeed.Listing(entries.values.toList(), selfConfirmed, skipped)
}
