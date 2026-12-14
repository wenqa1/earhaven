import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

private final class FixtureLoader: WebDAVBodyLoader {
    var calls = 0
    var result: Result<WebDAVWireReply, Error>
    init(_ result: Result<WebDAVWireReply, Error>) { self.result = result }

    func fetch(_ request: URLRequest, limit: Int) async throws -> WebDAVWireReply {
        calls += 1
        precondition(limit == 512 * 1024)
        precondition(request.url?.absoluteString == "https://archive.example.invalid/share/")
        precondition(request.httpMethod == "PROPFIND" && request.value(forHTTPHeaderField: "Depth") == "1")
        precondition(request.value(forHTTPHeaderField: "Authorization") == nil)
        precondition(request.value(forHTTPHeaderField: "Accept-Encoding") == "identity")
        precondition((request.httpBody?.count ?? 0) > 0)
        return try result.get()
    }
}

@main enum WebDAVDirectoryReadSanity {
    private static func syntheticBytes(_ values: [UInt8]) -> AsyncStream<UInt8> {
        AsyncStream { output in
            for value in values { output.yield(value) }
            output.finish()
        }
    }

    static func main() async throws {
        let root = try WebDAVEndpoint("https://archive.example.invalid/share")
        let elsewhere = try WebDAVEndpoint("https://archive.example.invalid/other")
        let profile = UUID(), session = UUID()
        let fixture = FixtureLoader(.success(WebDAVWireReply(status: 207, body: Data("""
        <d:multistatus xmlns:d="DAV:"><d:response><d:href>/share/</d:href><d:propstat>
        <d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop>
        <d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response></d:multistatus>
        """.utf8))))
        let reader = WebDAVDirectoryReader(scope: root, sourceID: profile, sessionID: session, loader: fixture)
        let valid = SourcesDirectoryRequest(session: session, generation: 2, sourceID: profile, directory: root)
        let bad = SourcesDirectoryRequest(session: session, generation: 2, sourceID: profile, directory: elsewhere)
        let swapped = SourcesDirectoryRequest(session: UUID(), generation: 2, sourceID: profile, directory: root)
        let outOfScope = try await reader.readExplicit(bad)
        let wrongSession = try await reader.readExplicit(swapped)
        precondition(outOfScope == .failed(.invalidResponse) && wrongSession == .failed(.invalidResponse) && fixture.calls == 0)

        guard case let .listing(listing) = try await reader.readExplicit(valid) else {
            preconditionFailure("Expected ordinary fixture result")
        }
        precondition(listing.children.isEmpty && listing.selfConfirmed && fixture.calls == 1)
        let outcomes: [(Int, SourcesDirectoryFailure)] = [(401, .authenticationRequired), (403, .forbidden), (302, .redirect), (206, .invalidResponse)]
        for (code, expected) in outcomes {
            fixture.result = .success(WebDAVWireReply(status: code, body: Data()))
            let outcome = try await reader.readExplicit(valid)
            precondition(outcome == .failed(expected))
        }
        fixture.result = .success(WebDAVWireReply(status: 207, body: Data(repeating: 1, count: WebDAVDirectoryReader.byteLimit + 1)))
        let oversized = try await reader.readExplicit(valid)
        precondition(oversized == .failed(.limit))
        let faults: [(URLError.Code, SourcesDirectoryFailure)] = [
            (.notConnectedToInternet, .offline), (.cannotFindHost, .unreachable),
            (.timedOut, .timeout), (.serverCertificateUntrusted, .certificate),
        ]
        for (error, expected) in faults {
            fixture.result = .failure(URLError(error))
            let outcome = try await reader.readExplicit(valid)
            precondition(outcome == .failed(expected))
        }
        fixture.result = .failure(URLError(.cancelled))
        do {
            _ = try await reader.readExplicit(valid)
            preconditionFailure("Cancellation must stay cancellation")
        } catch is CancellationError {}
        let exact = try await WebDAVReadLimit.collect(syntheticBytes([1, 2, 3]), limit: 3)
        precondition(exact == Data([1, 2, 3]))
        do {
            _ = try await WebDAVReadLimit.collect(syntheticBytes([1, 2, 3, 4]), limit: 3)
            preconditionFailure("Over-limit stream was accepted")
        } catch is WebDAVPayloadLimit {}
        print("Synthetic DAV route binding, bounded reading and status mapping passed")
    }
}
