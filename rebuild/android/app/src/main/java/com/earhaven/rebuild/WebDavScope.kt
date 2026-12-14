package com.earhaven.rebuild

import java.io.ByteArrayOutputStream
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.text.Normalizer
import java.util.Locale

internal const val DAV_URI_LIMIT = 8192
private const val HEX = "0123456789ABCDEF"
private val dnsLabel = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
private val numericHostLabel = Regex("(?:0x[0-9a-f]+|[0-9]+)")

internal data class DavLocation(val uri: URI, val name: String, val collection: Boolean)
internal sealed interface DavMember {
    data object Self : DavMember
    data object Rejected : DavMember
    data class Child(val location: DavLocation) : DavMember
}

private data class DavAuthority(val host: String, val port: Int) {
    val base: String get() = "https://" + host + if (port == 443) "" else ":$port"
}
private data class DavPart(val encoded: String, val label: String)
private data class DavPath(val parts: List<DavPart>, val slash: Boolean) {
    val keys: List<String> = parts.map { it.encoded }
    fun render(collection: Boolean): String = if (parts.isEmpty()) "/"
        else "/" + keys.joinToString("/") + if (collection) "/" else ""
}

/** URI validation only; creating a scope does not perform DNS or connect anywhere. */
internal class WebDavScope private constructor(private val origin: DavAuthority, private val root: DavPath) {
    val rootUri: URI = URI(origin.base + root.render(true))

    fun validateRequest(uri: URI, collection: Boolean): URI? {
        val path = checkedAbsolute(uri) ?: return null
        if (!collection && (path.slash || path.parts.size == root.parts.size)) return null
        return asciiUri(origin.base + path.render(collection))
    }

    fun resolveMember(request: URI, href: String, collection: Boolean): DavMember {
        val parent = checkedAbsolute(request) ?: return DavMember.Rejected
        if (!parent.slash && parent.parts.isNotEmpty()) return DavMember.Rejected
        val raw = href.trim()
        val candidate = asciiUri(raw) ?: return DavMember.Rejected
        val path = if (candidate.isAbsolute) checkedAbsolute(candidate) else {
            if (candidate.rawAuthority != null || candidate.rawQuery != null || candidate.rawFragment != null ||
                !raw.startsWith('/') || raw.startsWith("//")) return DavMember.Rejected
            safePath(candidate.rawPath.orEmpty())?.takeIf(::insideRoot)
        } ?: return DavMember.Rejected
        if (path.keys == parent.keys) return if (collection) DavMember.Self else DavMember.Rejected
        if (path.parts.size != parent.parts.size + 1 || path.keys.take(parent.parts.size) != parent.keys) {
            return DavMember.Rejected
        }
        if (!collection && path.slash) return DavMember.Rejected
        val child = asciiUri(origin.base + path.render(collection)) ?: return DavMember.Rejected
        return DavMember.Child(DavLocation(child, path.parts.last().label, collection))
    }

    private fun insideRoot(path: DavPath): Boolean = path.keys.take(root.parts.size) == root.keys
    private fun checkedAbsolute(uri: URI): DavPath? {
        if (asciiUri(uri.toString()) == null || checkedAuthority(uri) != origin) return null
        return safePath(uri.rawPath.orEmpty())?.takeIf(::insideRoot)
    }

    companion object {
        fun fromRoot(raw: String): WebDavScope? {
            val uri = asciiUri(raw) ?: return null
            val authority = checkedAuthority(uri) ?: return null
            val path = safePath(uri.rawPath.orEmpty()) ?: return null
            if (asciiUri(authority.base + path.render(true)) == null) return null
            return WebDavScope(authority, path)
        }
    }
}

private fun asciiUri(raw: String): URI? {
    if (raw.length !in 1..DAV_URI_LIMIT || raw.any { it.code !in 33..126 }) return null
    return runCatching { URI(raw) }.getOrNull()
}

private fun checkedAuthority(uri: URI): DavAuthority? {
    if (!uri.scheme.equals("https", ignoreCase = true) || uri.isOpaque || uri.rawUserInfo != null ||
        uri.rawQuery != null || uri.rawFragment != null) return null
    val original = uri.host ?: return null
    val host = original.lowercase(Locale.ROOT)
    val rawPort = uri.port
    if (rawPort != -1 && rawPort !in 1..65535) return null
    val exact = original + if (rawPort == -1) "" else ":$rawPort"
    if (uri.rawAuthority != exact) return null
    if (host.startsWith('[')) {
        if (!host.endsWith(']') || '%' in host) return null
    } else {
        val parts = host.split('.')
        if (host.length > 253 || !parts.all(dnsLabel::matches)) return null
        if (parts.all(numericHostLabel::matches) && (parts.size != 4 || parts.any { p ->
                val n = p.toIntOrNull()
                n == null || n !in 0..255 || n.toString() != p
            })) return null
    }
    return DavAuthority(host, if (rawPort == -1) 443 else rawPort)
}

private fun safePath(raw: String): DavPath? {
    if (raw.isEmpty() || raw == "/") return DavPath(emptyList(), true)
    if (!raw.startsWith('/') || "//" in raw) return null
    val parts = raw.removePrefix("/").removeSuffix("/").split('/')
    if (parts.size > 64) return null
    return DavPath(parts.map { safePart(it) ?: return null }, raw.endsWith('/'))
}

private fun unreserved(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "-._~"

private fun safePart(raw: String): DavPart? {
    if (raw.length !in 1..765) return null
    val bytes = ByteArrayOutputStream(raw.length)
    val encoded = StringBuilder(raw.length)
    var i = 0
    while (i < raw.length) {
        val c = raw[i]
        if (c == '%') {
            if (i + 2 >= raw.length) return null
            val hi = raw[i + 1].digitToIntOrNull(16) ?: return null
            val lo = raw[i + 2].digitToIntOrNull(16) ?: return null
            val value = hi * 16 + lo
            bytes.write(value)
            val ascii = value.toChar()
            if (unreserved(ascii)) encoded.append(ascii)
            else encoded.append('%').append(HEX[hi]).append(HEX[lo])
            i += 3
        } else {
            if (!unreserved(c) && c !in "!\$&'()*+,=:@") return null
            bytes.write(c.code)
            encoded.append(c)
            i++
        }
    }
    if (bytes.size() > 255) return null
    val label = runCatching {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
    }.getOrNull() ?: return null
    fun safeText(s: String): Boolean = s.isNotEmpty() && s == s.trim() && !s.endsWith('.') &&
        s.codePoints().noneMatch { c ->
            c in listOf(0x2f, 0x5c, 0x25, 0x3b) || c !in 0x200c..0x200d && when (Character.getType(c)) {
                Character.CONTROL.toInt(), Character.FORMAT.toInt(), Character.LINE_SEPARATOR.toInt(),
                Character.PARAGRAPH_SEPARATOR.toInt() -> true
                else -> false
            }
        }
    if (!safeText(label) || !safeText(Normalizer.normalize(label, Normalizer.Form.NFKC))) return null
    return DavPart(encoded.toString(), label)
}
