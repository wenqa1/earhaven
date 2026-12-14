import Foundation
#if canImport(FoundationXML)
import FoundationXML
#endif

struct WebDAVDirectoryListing: Equatable {
    let directory: WebDAVEndpoint
    let children: [WebDAVChild]
    let skippedUnsafe: Int
    let selfConfirmed: Bool

    static func parse(_ body: Data, httpStatus: Int, endpoint: WebDAVEndpoint) throws -> Self {
        if (300...399).contains(httpStatus) { throw WebDAVParseError.redirect }
        guard httpStatus == 207 else { throw WebDAVParseError.status }
        guard body.count <= 512 * 1024 else { throw WebDAVParseError.limit }
        guard let checked = String(data: body, encoding: .utf8), !body.contains(0),
              checked.range(of: "<!DOCTYPE", options: .caseInsensitive) == nil,
              checked.range(of: "<!ENTITY", options: .caseInsensitive) == nil else { throw WebDAVParseError.malformedXML }
        let parser = XMLParser(data: body)
        let delegate = ListingDelegate(endpoint: endpoint)
        parser.shouldProcessNamespaces = true
        parser.shouldResolveExternalEntities = false
        parser.externalEntityResolvingPolicy = .never
        parser.delegate = delegate
        let parsed = parser.parse()
        return try delegate.result(parsed: parsed)
    }
}

private final class ListingDelegate: NSObject, XMLParserDelegate {
    private enum Tag: String, Equatable {
        case multistatus, response, href, propstat, prop, status, resourcetype, collection, other
        case redirectref, reftarget, location, redirectLifetime = "redirect-lifetime"
    }
    private enum TextField: Equatable { case href, responseStatus, propertyStatus }
    private enum Kind: Equatable { case leaf, collection }
    private struct Response {
        var href: String?
        var kind: Kind?
        var statusSeen = false
        var invalid = false
        var propstatCount = 0
    }
    private struct Property {
        var status: Int?
        var kind: Kind?
        var invalid = false
    }
    private let endpoint: WebDAVEndpoint
    private var stack: [Tag] = []
    private var response: Response?
    private var property: Property?
    private var field: TextField?
    private var text = ""
    private var textBytes = 0
    private var responses = 0
    private var elements = 0
    private var rootSeen = false
    private var failure: WebDAVParseError?
    private var entries: [WebDAVChild?] = []
    private var indexByPath: [String: Int] = [:]
    private var conflicts = Set<String>()
    private var skipped = 0
    private var selfConfirmed = false
    private let typePath: [Tag] = [.multistatus, .response, .propstat, .prop, .resourcetype]

    init(endpoint: WebDAVEndpoint) { self.endpoint = endpoint }

    func result(parsed: Bool) throws -> WebDAVDirectoryListing {
        if let failure { throw failure }
        guard parsed, rootSeen, stack.isEmpty else { throw WebDAVParseError.malformedXML }
        return WebDAVDirectoryListing(directory: endpoint, children: entries.compactMap { $0 }, skippedUnsafe: skipped, selfConfirmed: selfConfirmed)
    }

    private func abort(_ parser: XMLParser, _ error: WebDAVParseError) {
        if failure == nil { failure = error }
        parser.abortParsing()
    }

    func parser(_ parser: XMLParser, didStartElement elementName: String, namespaceURI: String?,
                qualifiedName: String?, attributes: [String: String]) {
        guard field == nil else { abort(parser, .malformedXML); return }
        elements += 1
        guard elements <= 12_000, stack.count < 24, attributes.count <= 24 else { abort(parser, .limit); return }
        let node = namespaceURI == "DAV:" ? (Tag(rawValue: elementName) ?? .other) : .other
        if [.redirectref, .reftarget, .location, .redirectLifetime].contains(node) { response?.invalid = true }
        stack.append(node)
        if stack.count == 1 {
            guard stack == [.multistatus], !rootSeen else { abort(parser, .malformedXML); return }
            rootSeen = true
        }
        switch stack {
        case [.multistatus, .response]:
            responses += 1
            guard responses <= 512 else { abort(parser, .limit); return }
            response = Response()
        case [.multistatus, .response, .propstat]:
            guard let count = response?.propstatCount, count < 32 else { abort(parser, .limit); return }
            response?.propstatCount = count + 1
            property = Property()
        case [.multistatus, .response, .href]: begin(.href)
        case [.multistatus, .response, .status]: begin(.responseStatus)
        case [.multistatus, .response, .propstat, .status]: begin(.propertyStatus)
        default:
            if stack == typePath {
                if property?.kind != nil { property?.invalid = true }
                property?.kind = .leaf
            } else if stack.starts(with: typePath) {
                if stack == typePath + [.collection], property?.kind == .leaf { property?.kind = .collection }
                else { property?.invalid = true }
            }
        }
    }

    func parser(_ parser: XMLParser, foundCharacters string: String) {
        if let field {
            textBytes += string.utf8.count
            guard textBytes <= (field == .href ? WebDAVEndpoint.wireLimit : 128) else { abort(parser, .limit); return }
            text += string
        } else if stack.starts(with: typePath), !string.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            property?.invalid = true
        }
    }

    func parser(_ parser: XMLParser, foundCDATA CDATABlock: Data) {
        guard let value = String(data: CDATABlock, encoding: .utf8) else { abort(parser, .malformedXML); return }
        self.parser(parser, foundCharacters: value)
    }

    func parser(_ parser: XMLParser, resolveExternalEntityName name: String, systemID: String?) -> Data? {
        abort(parser, .malformedXML)
        return nil
    }

    func parser(_ parser: XMLParser, didEndElement elementName: String, namespaceURI: String?, qualifiedName: String?) {
        if let field {
            switch field {
            case .href:
                if response?.href != nil { response?.invalid = true }
                response?.href = text
            case .responseStatus:
                if response?.statusSeen == true || !Self.okStatus(text) { response?.invalid = true }
                response?.statusSeen = true
            case .propertyStatus:
                if property?.status != nil { response?.invalid = true }
                property?.status = Self.okStatus(text) ? 200 : 0
            }
            self.field = nil
        }
        switch stack {
        case [.multistatus, .response, .propstat]:
            if let property, let kind = property.kind, property.status == 200 {
                if property.invalid || response?.kind != nil { response?.invalid = true }
                else { response?.kind = kind }
            }
            property = nil
        case [.multistatus, .response]:
            if let response { finish(response) }
            self.response = nil
        default: break
        }
        if !stack.isEmpty { stack.removeLast() }
    }

    private func begin(_ field: TextField) { self.field = field; text = ""; textBytes = 0 }

    private static func okStatus(_ text: String) -> Bool {
        text.trimmingCharacters(in: .whitespacesAndNewlines)
            .range(of: #"^HTTP/[0-9](\.[0-9])? +200( .*)?$"#, options: .regularExpression) != nil
    }

    private func finish(_ response: Response) {
        guard !response.invalid, let href = response.href, let kind = response.kind else { skipped += 1; return }
        switch endpoint.reference(href, collection: kind == .collection) {
        case .requestedCollection: selfConfirmed = true
        case .rejected: skipped += 1
        case .child(let child):
            let key = child.pathKey
            if conflicts.contains(key) { skipped += 1; return }
            if let old = indexByPath[key] {
                if entries[old]?.isCollection != child.isCollection {
                    entries[old] = nil
                    indexByPath.removeValue(forKey: key)
                    conflicts.insert(key)
                    skipped += 2
                }
                return
            }
            indexByPath[key] = entries.count
            entries.append(child)
        }
    }
}
