import Foundation
#if canImport(Darwin)
import Darwin
#elseif canImport(Glibc)
import Glibc
#endif

enum WebDAVParseError: Error, Equatable { case address, status, redirect, malformedXML, limit }

struct WebDAVChild: Equatable {
    let name: String
    let encodedPath: String
    let isCollection: Bool
    var pathKey: String { isCollection ? String(encodedPath.dropLast()) : encodedPath }
}

enum WebDAVReference {
    case requestedCollection, child(WebDAVChild), rejected
}

/// Syntax and request scope only. This type does not resolve or contact any server.
struct WebDAVEndpoint: Equatable {
    private struct Origin: Equatable {
        let host: String
        let port: Int
        var base: String { "https://" + host + (port == 443 ? "" : ":\(port)") }
    }
    private let origin: Origin
    private let root: [String]
    private let directory: [String]
    static let wireLimit = 8_192

    init(_ address: String) throws {
        guard let (origin, path) = Self.absolute(address), let parts = Self.path(path),
              Self.wire(origin.base + Self.render(parts.map(\.encoded), collection: true)) else {
            throw WebDAVParseError.address
        }
        self.origin = origin
        let keys = parts.map(\.encoded)
        root = keys
        directory = keys
    }

    private init(origin: Origin, root: [String], directory: [String]) {
        self.origin = origin
        self.root = root
        self.directory = directory
    }

    var encodedCollectionPath: String { Self.render(directory, collection: true) }

    func folder(_ child: WebDAVChild) -> Self? {
        guard child.isCollection, case let .child(verified) = reference(child.encodedPath, collection: true),
              verified == child, let parts = Self.path(verified.encodedPath) else { return nil }
        return Self(origin: origin, root: root, directory: parts.map(\.encoded))
    }

    func reference(_ href: String, collection: Bool) -> WebDAVReference {
        let raw = href.trimmingCharacters(in: .whitespacesAndNewlines)
        let path: String
        if raw.hasPrefix("/") { path = raw }
        else {
            guard let (foundOrigin, foundPath) = Self.absolute(raw), foundOrigin == origin else { return .rejected }
            path = foundPath
        }
        guard let parts = Self.path(path) else { return .rejected }
        let keys = parts.map(\.encoded)
        if keys == directory { return collection ? .requestedCollection : .rejected }
        guard keys.count == directory.count + 1, keys.dropLast().elementsEqual(directory),
              keys.prefix(root.count).elementsEqual(root), let last = parts.last,
              collection || !path.hasSuffix("/") else { return .rejected }
        let canonical = Self.render(keys, collection: collection)
        guard Self.wire(origin.base + canonical) else { return .rejected }
        return .child(WebDAVChild(name: last.text, encodedPath: canonical, isCollection: collection))
    }

    private static func wire(_ text: String) -> Bool {
        let bytes = text.utf8
        return (1...wireLimit).contains(bytes.count) && bytes.allSatisfy { byte in
            (0x21...0x7e).contains(byte) && byte != 0x3f && byte != 0x23 && byte != 0x5c
        }
    }

    private static func absolute(_ value: String) -> (Origin, String)? {
        guard wire(value), value.prefix(8).lowercased() == "https://" else { return nil }
        let rest = value.dropFirst(8)
        let authority = rest.prefix { $0 != "/" }
        let trail = rest.dropFirst(authority.count)
        guard !authority.isEmpty, !authority.contains("@"), !authority.contains("%") else { return nil }
        let host: String
        let port: Int
        if authority.first == "[" {
            guard let close = authority.firstIndex(of: "]") else { return nil }
            let body = String(authority[authority.index(after: authority.startIndex)..<close])
            let tail = authority[authority.index(after: close)...]
            var parsed = in6_addr()
            guard !body.isEmpty, body.withCString({ inet_pton(AF_INET6, $0, &parsed) }) == 1 else { return nil }
            host = "[" + body.lowercased() + "]"
            if tail.isEmpty { port = 443 }
            else {
                guard tail.first == ":", let numeric = parsePort(tail.dropFirst()) else { return nil }
                port = numeric
            }
        } else {
            let parts = authority.split(separator: ":", omittingEmptySubsequences: false)
            guard (1...2).contains(parts.count), let name = parts.first, validDNSOrIPv4(name) else { return nil }
            host = name.lowercased()
            if parts.count == 1 { port = 443 }
            else {
                guard let numeric = parsePort(parts[1]) else { return nil }
                port = numeric
            }
        }
        return (Origin(host: host, port: port), trail.isEmpty ? "/" : String(trail))
    }

    private static func parsePort(_ token: Substring) -> Int? {
        guard (1...5).contains(token.utf8.count), token.utf8.allSatisfy({ (48...57).contains($0) }),
              let number = Int(token), (1...65_535).contains(number), String(number) == String(token) else { return nil }
        return number
    }

    private static func validDNSOrIPv4(_ host: Substring) -> Bool {
        guard (1...253).contains(host.utf8.count) else { return false }
        let labels = host.lowercased().split(separator: ".", omittingEmptySubsequences: false)
        guard labels.allSatisfy({ label in
            (1...63).contains(label.utf8.count) && label.first != "-" && label.last != "-" &&
            label.utf8.allSatisfy { b in (48...57).contains(b) || (97...122).contains(b) || b == 45 }
        }) else { return false }
        func decimal(_ value: Substring) -> Bool { value.utf8.allSatisfy { (48...57).contains($0) } }
        if labels.allSatisfy(decimal) {
            return labels.count == 4 && labels.allSatisfy {
                $0.utf8.count <= 3 && ($0.count == 1 || $0.first != "0") && (Int($0).map { $0 <= 255 } ?? false)
            }
        }
        if labels.allSatisfy({ label in
            decimal(label) || (label.hasPrefix("0x") && label.count > 2 && label.dropFirst(2).utf8.allSatisfy { hex($0) != nil })
        }) { return false }
        return true
    }

    private struct Segment { let text: String; let encoded: String }

    private static func path(_ raw: String) -> [Segment]? {
        guard wire(raw), raw.hasPrefix("/"), !raw.hasPrefix("//") else { return nil }
        if raw == "/" { return [] }
        let body = raw.hasSuffix("/") ? raw.dropFirst().dropLast() : raw.dropFirst()
        let components = body.split(separator: "/", omittingEmptySubsequences: false)
        guard (1...64).contains(components.count) else { return nil }
        var segments: [Segment] = []
        for component in components {
            guard let segment = decode(component) else { return nil }
            segments.append(segment)
        }
        return segments
    }

    private static func decode(_ component: Substring) -> Segment? {
        let input = Array(component.utf8)
        let digits = Array("0123456789ABCDEF".utf8)
        guard !input.isEmpty, input.count <= 765 else { return nil }
        var bytes: [UInt8] = []
        var canonical: [UInt8] = []
        var index = 0
        while index < input.count {
            let b = input[index]
            if b == 0x25 {
                guard index + 2 < input.count, let high = hex(input[index + 1]), let low = hex(input[index + 2]) else { return nil }
                let decoded = high << 4 | low
                bytes.append(decoded)
                if unreserved(decoded) { canonical.append(decoded) }
                else { canonical.append(contentsOf: [0x25, digits[Int(high)], digits[Int(low)]]) }
                index += 3
            } else {
                guard unreserved(b) || "!$&'()*+,=:@".utf8.contains(b) else { return nil }
                bytes.append(b)
                canonical.append(b)
                index += 1
            }
        }
        guard bytes.count <= 255, let text = String(bytes: bytes, encoding: .utf8),
              safeText(text), safeText(text.precomposedStringWithCompatibilityMapping) else { return nil }
        return Segment(text: text, encoded: String(decoding: canonical, as: UTF8.self))
    }

    private static func safeText(_ text: String) -> Bool {
        guard !text.isEmpty, text == text.trimmingCharacters(in: .whitespacesAndNewlines),
              text.unicodeScalars.last?.value != 0x2e else { return false }
        return text.unicodeScalars.allSatisfy { scalar in
            if [0x2f, 0x5c, 0x25, 0x3b].contains(scalar.value) { return false }
            if scalar.value == 0x200c || scalar.value == 0x200d { return true }
            switch scalar.properties.generalCategory {
            case .control, .format, .lineSeparator, .paragraphSeparator: return false
            default: return true
            }
        }
    }

    private static func render(_ parts: [String], collection: Bool) -> String {
        if parts.isEmpty { return "/" }
        return "/" + parts.joined(separator: "/") + (collection ? "/" : "")
    }

    private static func unreserved(_ byte: UInt8) -> Bool {
        (48...57).contains(byte) || (65...90).contains(byte) || (97...122).contains(byte) || [45, 46, 95, 126].contains(byte)
    }

    private static func hex(_ byte: UInt8) -> UInt8? {
        switch byte {
        case 48...57: return byte - 48
        case 65...70: return byte - 55
        case 97...102: return byte - 87
        default: return nil
        }
    }
}

extension WebDAVEndpoint {
    func readURL(within configured: Self) throws -> URL {
        guard origin == configured.origin, root == configured.root,
              directory.prefix(root.count).elementsEqual(root) else { throw WebDAVParseError.address }
        let exact = origin.base + encodedCollectionPath
        guard let url = URL(string: exact), url.absoluteString == exact else { throw WebDAVParseError.address }
        return url
    }
}
