import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

struct WebDAVWireReply {
    let status: Int
    let body: Data
}

protocol WebDAVBodyLoader {
    func fetch(_ request: URLRequest, limit: Int) async throws -> WebDAVWireReply
}

struct WebDAVPayloadLimit: Error {}

/// One explicit directory read. The owner must use the current session's request description
/// and cancel it when the navigation/source changes. There is no app wiring or login in this slice.
struct WebDAVDirectoryReader {
    static let byteLimit = 512 * 1024
    fileprivate static let directoryBody = Data("<d:propfind xmlns:d=\"DAV:\"><d:prop><d:resourcetype/></d:prop></d:propfind>".utf8)
    private let scope: WebDAVEndpoint
    private let sourceID: UUID
    private let sessionID: UUID
    private let loader: any WebDAVBodyLoader

    init(scope: WebDAVEndpoint, sourceID: UUID, sessionID: UUID, loader: any WebDAVBodyLoader) {
        self.scope = scope
        self.sourceID = sourceID
        self.sessionID = sessionID
        self.loader = loader
    }

    func readExplicit(_ target: SourcesDirectoryRequest) async throws -> SourcesDirectoryState.Outcome {
        do {
            try Task.checkCancellation()
            guard target.sourceID == sourceID, target.session == sessionID else { return .failed(.invalidResponse) }
            var request = URLRequest(url: try target.directory.readURL(within: scope),
                                     cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 10)
            request.httpMethod = "PROPFIND"
            request.setValue("1", forHTTPHeaderField: "Depth")
            request.setValue("application/xml; charset=utf-8", forHTTPHeaderField: "Content-Type")
            request.setValue("identity", forHTTPHeaderField: "Accept-Encoding")
            request.httpShouldHandleCookies = false
            request.httpBody = Self.directoryBody
            let reply = try await loader.fetch(request, limit: Self.byteLimit)
            try Task.checkCancellation()
            switch reply.status {
            case 401: return .failed(.authenticationRequired)
            case 403: return .failed(.forbidden)
            case 300...399: return .failed(.redirect)
            case 207:
                guard reply.body.count <= Self.byteLimit else { return .failed(.limit) }
                let listing = try WebDAVDirectoryListing.parse(reply.body, httpStatus: reply.status, endpoint: target.directory)
                return .listing(listing)
            default: return .failed(.invalidResponse)
            }
        } catch is CancellationError { throw CancellationError() }
        catch is WebDAVPayloadLimit { return .failed(.limit) }
        catch let error as WebDAVParseError { return .failed(error == .limit ? .limit : .invalidResponse) }
        catch let error as URLError {
            if Task.isCancelled || error.code == .cancelled { throw CancellationError() }
            switch error.code {
            case .notConnectedToInternet: return .failed(.offline)
            case .networkConnectionLost, .cannotFindHost, .cannotConnectToHost, .dnsLookupFailed:
                return .failed(.unreachable)
            case .timedOut: return .failed(.timeout)
            case .userAuthenticationRequired, .userCancelledAuthentication: return .failed(.authenticationRequired)
            case .secureConnectionFailed, .serverCertificateHasBadDate, .serverCertificateUntrusted,
                 .serverCertificateHasUnknownRoot, .serverCertificateNotYetValid: return .failed(.certificate)
            default: return .failed(.invalidResponse)
            }
        } catch {
            try Task.checkCancellation()
            return .failed(.invalidResponse)
        }
    }
}

enum WebDAVReadLimit {
    static func collect<S: AsyncSequence>(_ stream: S, limit: Int) async throws -> Data where S.Element == UInt8 {
        guard (1...WebDAVDirectoryReader.byteLimit).contains(limit) else { throw WebDAVPayloadLimit() }
        var body = Data()
        for try await byte in stream {
            guard body.count < limit else { throw WebDAVPayloadLimit() }
            body.append(byte)
        }
        try Task.checkCancellation()
        return body
    }
}

#if canImport(Darwin)
struct WebDAVURLSessionLoader: WebDAVBodyLoader {
    func fetch(_ request: URLRequest, limit: Int) async throws -> WebDAVWireReply {
        try Task.checkCancellation()
        let allowedHeaders: Set<String> = ["depth", "content-type", "accept-encoding"]
        guard request.httpMethod == "PROPFIND", let target = request.url, target.scheme == "https",
              target.user == nil, target.password == nil, target.query == nil, target.fragment == nil,
              !request.httpShouldHandleCookies,
              (request.allHTTPHeaderFields ?? [:]).keys.allSatisfy({ allowedHeaders.contains($0.lowercased()) }),
              request.value(forHTTPHeaderField: "Depth") == "1",
              request.value(forHTTPHeaderField: "Content-Type") == "application/xml; charset=utf-8",
              request.value(forHTTPHeaderField: "Accept-Encoding") == "identity",
              request.httpBody == WebDAVDirectoryReader.directoryBody,
              (1...WebDAVDirectoryReader.byteLimit).contains(limit) else { throw WebDAVParseError.address }
        let config = URLSessionConfiguration.ephemeral
        config.urlCache = nil
        config.httpCookieStorage = nil
        config.httpShouldSetCookies = false
        config.urlCredentialStorage = nil
        config.waitsForConnectivity = false
        config.timeoutIntervalForRequest = 10
        config.timeoutIntervalForResource = 20
        let session = URLSession(configuration: config, delegate: WebDAVSessionPolicy(), delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        let (sequence, response) = try await session.bytes(for: request)
        guard let http = response as? HTTPURLResponse, http.url?.absoluteString == target.absoluteString else {
            throw WebDAVParseError.status
        }
        guard http.statusCode == 207 else { return WebDAVWireReply(status: http.statusCode, body: Data()) }
        guard http.expectedContentLength <= Int64(limit) else { throw WebDAVPayloadLimit() }
        let body = try await WebDAVReadLimit.collect(sequence, limit: limit)
        return WebDAVWireReply(status: http.statusCode, body: body)
    }
}

private final class WebDAVSessionPolicy: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection _: HTTPURLResponse,
                    newRequest _: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }

    func urlSession(_ session: URLSession, didReceive challenge: URLAuthenticationChallenge,
                    completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        disposition(challenge, completionHandler)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didReceive challenge: URLAuthenticationChallenge,
                    completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        disposition(challenge, completionHandler)
    }

    private func disposition(_ challenge: URLAuthenticationChallenge,
                             _ complete: (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        if challenge.protectionSpace.authenticationMethod == NSURLAuthenticationMethodServerTrust {
            complete(.performDefaultHandling, nil)
        } else {
            complete(.rejectProtectionSpace, nil)
        }
    }
}
#endif
