package com.earhaven.rebuild

internal sealed interface WebDavAddressCheck {
    // Do not use a data class that formats the user's endpoint into diagnostics.
    class Valid(val scope: WebDavScope) : WebDavAddressCheck
    enum class Invalid : WebDavAddressCheck { Missing, TooLong, RequiresHttps, AddressExtras, HostOrFolder }
}

private val webDavHex = "0123456789ABCDEF"

/// Editor adapter only. No DNS, I/O, permission, credentials or stored state.
internal fun checkWebDavAddress(raw: String): WebDavAddressCheck {
    if (raw.length > DAV_URI_LIMIT) return WebDavAddressCheck.Invalid.TooLong
    if (raw.isBlank()) return WebDavAddressCheck.Invalid.Missing
    val input = raw
    if (!input.startsWith("https://", ignoreCase = true)) return WebDavAddressCheck.Invalid.RequiresHttps
    // Copying from a text editor must not strip control characters out of a typed address.
    if (input.any { Character.isISOControl(it) }) return WebDavAddressCheck.Invalid.HostOrFolder
    val address = input.substring(8)
    val authority = address.substringBefore('/')
    if (authority.contains('@') || input.contains('?') || input.contains('#')) {
        return WebDavAddressCheck.Invalid.AddressExtras
    }
    if (authority.isEmpty() || authority.any { it.code !in 33..126 }) return WebDavAddressCheck.Invalid.HostOrFolder
    val path = address.substring(authority.length)
    val wire = StringBuilder("https://").append(authority)
    for (code in path.codePoints().toArray()) {
        if (code == ' '.code || code > 126) {
            // Escape a literal space or non-ASCII path character once; never rewrite delimiters
            // or escape an existing '%' again. The strict scope parser validates the result.
            if (code in 0xD800..0xDFFF) return WebDavAddressCheck.Invalid.HostOrFolder
            for (byte in String(Character.toChars(code)).toByteArray(Charsets.UTF_8)) {
                val value = byte.toInt() and 255
                wire.append('%').append(webDavHex[value shr 4]).append(webDavHex[value and 15])
            }
        } else {
            wire.append(code.toChar())
        }
        if (wire.length > DAV_URI_LIMIT) return WebDavAddressCheck.Invalid.TooLong
    }
    val scope = WebDavScope.fromRoot(wire.toString()) ?: return WebDavAddressCheck.Invalid.HostOrFolder
    return WebDavAddressCheck.Valid(scope)
}
