import Foundation

@main enum WebDAVFoundationSanity {
    static func expect(_ expected: WebDAVParseError, _ action: () throws -> Void) {
        do { try action(); preconditionFailure("Invalid DAV input accepted") }
        catch { precondition(error as? WebDAVParseError == expected) }
    }

    static func main() throws {
        let endpoint = try WebDAVEndpoint("https://Nas.example.test:443/share")
        precondition(endpoint.encodedCollectionPath == "/share/")
        let address = try WebDAVEndpoint("https://[2001:db8::1]:8443/%E9%9F%B3%E4%B9%90")
        precondition(address.encodedCollectionPath == "/%E9%9F%B3%E4%B9%90/")
        for invalid in ["http://nas.example.test/share", "https://nas.example.test/share?browse",
                        "https://nas.example.test/share#folder", "https://nas.example.test:65536/share",
                        "https://nas.example.test/share//mixed"] {
            expect(.address) { _ = try WebDAVEndpoint(invalid) }
        }

        let start = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><d:multistatus xmlns:d=\"DAV:\" xmlns:other=\"urn:other\">"
        let end = "</d:multistatus>"
        func row(_ href: String, type: String = "", status: Int = 200, directStatus: Int? = nil) -> String {
            let direct = directStatus.map { "<d:status>HTTP/1.1 \($0) response</d:status>" } ?? ""
            return """
            <d:response><d:href>\(href)</d:href>\(direct)<d:propstat><d:prop><d:resourcetype>\(type)</d:resourcetype>
            </d:prop><d:status>HTTP/1.1 \(status) test</d:status></d:propstat></d:response>
            """
        }
        func listing(_ rows: String, httpStatus: Int = 207, directory: WebDAVEndpoint? = nil) throws -> WebDAVDirectoryListing {
            try WebDAVDirectoryListing.parse(Data((start + rows + end).utf8), httpStatus: httpStatus, endpoint: directory ?? endpoint)
        }

        let own = row("https://nas.example.test/share/", type: "<d:collection/>")
        let safe = own + row("/share/%E9%9F%B3%E4%B9%90/", type: "<d:collection/>") +
            row("/share/Rain%231.flac") + row("/share/A+B.m4a") + row("/share/A%2bB.m4a") + row("/share/%52ain%231.flac")
        let unsupported = row("https://other.example.test/share/foreign.wav") + row("/shared/different.wav") +
            row("/share/folder/grandchild.wav") + row("relative.wav") + row("/share/no-property.wav", status: 204) +
            row("/share/moved.wav", directStatus: 302) + row("/share/unknown", type: "<other:collection/>") +
            row("/share/no-access.wav", status: 403)
        let result = try listing(safe + unsupported)
        precondition(result.selfConfirmed && result.skippedUnsafe == 8)
        precondition(result.children.map(\.name) == ["音乐", "Rain#1.flac", "A+B.m4a", "A+B.m4a"])
        precondition(result.children.map(\.encodedPath) == ["/share/%E9%9F%B3%E4%B9%90/", "/share/Rain%231.flac", "/share/A+B.m4a", "/share/A%2BB.m4a"])
        precondition(result.children.map(\.isCollection) == [true, false, false, false])
        guard let subfolder = endpoint.folder(result.children[0]) else { preconditionFailure("Missing verified subfolder") }
        let sub = try listing(row("/share/%E9%9F%B3%E4%B9%90/Inside.wav") + row("/share/Outside.wav"), directory: subfolder)
        precondition(sub.children.map(\.name) == ["Inside.wav"] && sub.skippedUnsafe == 1)
        precondition(endpoint.folder(result.children[1]) == nil)

        let selfOnly = try listing(own)
        precondition(selfOnly.selfConfirmed && selfOnly.children.isEmpty)
        let absentSelf = try listing("")
        precondition(!absentSelf.selfConfirmed && absentSelf.children.isEmpty)
        let conflict = try listing(row("/share/same") + row("/share/same/", type: "<d:collection/>"))
        precondition(conflict.children.isEmpty && conflict.skippedUnsafe == 2)
        let wrong = "<d:multistatus xmlns:d=\"urn:not-dav\"/>"
        expect(.malformedXML) { _ = try WebDAVDirectoryListing.parse(Data(wrong.utf8), httpStatus: 207, endpoint: endpoint) }
        let unsupportedXML = "<!DOCTYPE multistatus><multistatus xmlns=\"DAV:\"/>"
        expect(.malformedXML) { _ = try WebDAVDirectoryListing.parse(Data(unsupportedXML.utf8), httpStatus: 207, endpoint: endpoint) }
        expect(.redirect) { _ = try listing("", httpStatus: 302) }
        expect(.status) { _ = try listing("", httpStatus: 200) }
        expect(.limit) {
            _ = try WebDAVDirectoryListing.parse(Data(repeating: 0x61, count: 512 * 1024 + 1), httpStatus: 207, endpoint: endpoint)
        }
        let deep = String(repeating: "<other:x>", count: 25) + String(repeating: "</other:x>", count: 25)
        expect(.limit) { _ = try listing(deep) }
        expect(.limit) { _ = try listing(String(repeating: own, count: 513)) }
        expect(.limit) { _ = try listing(String(repeating: "<other:x/>", count: 12_001)) }
        print("Offline WebDAV scope and response policies passed")
    }
}
