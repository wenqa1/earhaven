import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

private actor AnonymousFixtureLoader: WebDAVBodyLoader {
    private var requests: [String] = []
    private var handlers: [Int: CheckedContinuation<WebDAVWireReply, Error>] = [:]

    func count() -> Int { requests.count }
    func address(_ slot: Int) -> String { requests[slot] }

    func fetch(_ request: URLRequest, limit: Int) async throws -> WebDAVWireReply {
        guard let url = request.url, url.host == "music.example.invalid" else {
            preconditionFailure("A non-fixture endpoint reached the fake loader")
        }
        precondition(url.scheme == "https" && request.httpMethod == "PROPFIND" && limit == 512 * 1024)
        precondition(request.value(forHTTPHeaderField: "Depth") == "1")
        precondition(request.value(forHTTPHeaderField: "Authorization") == nil)
        precondition(request.value(forHTTPHeaderField: "Proxy-Authorization") == nil)
        precondition(request.value(forHTTPHeaderField: "Cookie") == nil && !request.httpShouldHandleCookies)
        let slot = requests.count
        requests.append(url.absoluteString)
        // Intentionally allow a late completion after the caller cancels. This is in-memory.
        return try await withCheckedThrowingContinuation { handlers[slot] = $0 }
    }

    func finish(_ slot: Int, status: Int = 207, xml: String = "") {
        guard let handler = handlers.removeValue(forKey: slot) else { preconditionFailure("No request to finish") }
        handler.resume(returning: WebDAVWireReply(status: status, body: Data(xml.utf8)))
    }

    func transportCancelled(_ slot: Int) {
        guard let handler = handlers.removeValue(forKey: slot) else { preconditionFailure("No request to cancel") }
        handler.resume(throwing: URLError(.cancelled))
    }
}

@main @MainActor enum AnonymousWebDAVSessionSanity {
    private static let root = "https://music.example.invalid/share/"
    private static let album = "/share/Album/"

    private static func listed(_ path: String, children: [(String, Bool)] = []) -> String {
        let body = ([(path, true)] + children).map { row -> String in
            let type = row.1 ? "<d:collection/>" : ""
            return "<d:response><d:href>\(row.0)</d:href><d:propstat><d:prop><d:resourcetype>\(type)</d:resourcetype></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>"
        }.joined()
        return "<d:multistatus xmlns:d=\"DAV:\">\(body)</d:multistatus>"
    }

    private static func confirmation(_ result: AnonymousWebDAVSession.Preparation) -> AnonymousWebDAVSession.Confirmation {
        guard case .review(let token) = result else { preconditionFailure("Missing valid address review") }
        return token
    }

    private static func waitFor(_ condition: () async -> Bool) async throws {
        for _ in 0..<300 {
            if await condition() { return }
            try await Task.sleep(nanoseconds: 10_000_000)
        }
        preconditionFailure("Timed out waiting for synthetic state")
    }

    private static func loaded(_ browser: AnonymousWebDAVSession) -> SourcesDirectoryPage? {
        guard case .loaded(let page)? = browser.state.current?.phase else { return nil }
        return page
    }

    static func main() async throws {
        let fake = AnonymousFixtureLoader()
        var ready = false
        let browser = AnonymousWebDAVSession.testing(loader: fake, canUseNetworkHere: { ready })
        browser.openOverview()
        precondition(browser.prepareUserConnection(address: root) == .unavailable)
        browser.setForeground(true)
        precondition(browser.prepareUserConnection(address: root) == .unavailable)
        ready = true
        precondition(browser.prepareUserConnection(address: "http://music.example.invalid/") == .invalidAddress)

        let abandoned = confirmation(browser.prepareUserConnection(address: root))
        let current = confirmation(browser.prepareUserConnection(address: root))
        precondition(!browser.userConfirm(abandoned, currentAddress: root))
        precondition(!browser.userConfirm(current, currentAddress: root + "Other/"))
        precondition(!browser.userConfirm(current, currentAddress: root))
        let cancelledDraft = confirmation(browser.prepareUserConnection(address: root))
        browser.back()
        precondition(!browser.userConfirm(cancelledDraft, currentAddress: root))
        precondition(!browser.userRetry() && !browser.userOpenFolder(album))
        let countBefore = await fake.count()
        precondition(countBefore == 0)

        let accept = confirmation(browser.prepareUserConnection(address: root))
        precondition(browser.userConfirm(accept, currentAddress: root))
        precondition(!browser.userConfirm(accept, currentAddress: root) && !browser.userRetry())
        try await waitFor { await fake.count() == 1 }
        let firstAddress = await fake.address(0)
        precondition(firstAddress == root)
        await fake.finish(0, xml: listed("/share/", children: [(album, true), ("/share/quiet.m4a", false)]))
        try await waitFor { loaded(browser)?.children.count == 2 }
        let rootPage = loaded(browser)
        precondition(!browser.userOpenFolder("/share/quiet.m4a"))
        precondition(browser.userOpenFolder(String(album.dropLast())))
        try await waitFor { await fake.count() == 2 }
        let childAddress = await fake.address(1)
        precondition(childAddress == root + "Album/")
        browser.back()
        precondition(loaded(browser) == rootPage)
        await fake.finish(1, xml: listed(album))
        precondition(browser.userRetry())
        try await waitFor { await fake.count() == 3 }

        browser.setForeground(false)
        await fake.finish(2, xml: listed("/share/"))
        precondition(browser.state.route == .closed && browser.state.frames.isEmpty)
        browser.setForeground(true)
        browser.openOverview()
        precondition(browser.state.route == .overview && !browser.userRetry())
        let countAfterForeground = await fake.count()
        precondition(countAfterForeground == 3)

        let denied = confirmation(browser.prepareUserConnection(address: root))
        precondition(browser.userConfirm(denied, currentAddress: root))
        try await waitFor { await fake.count() == 4 }
        await fake.finish(3, status: 401)
        try await waitFor { browser.state.current?.phase == .failed(.authenticationRequired, previous: nil) }
        precondition(browser.userRetry())
        try await waitFor { await fake.count() == 5 }
        await fake.transportCancelled(4)
        try await waitFor { browser.state.current?.phase == .failed(.unreachable, previous: nil) }
        browser.close()
        precondition(browser.state.route == .closed)

        var fallingAway: AnonymousWebDAVSession? = AnonymousWebDAVSession.testing(loader: fake, canUseNetworkHere: { true })
        weak var weakBrowser = fallingAway
        fallingAway?.setForeground(true)
        guard let reviewed = fallingAway?.prepareUserConnection(address: root) else { preconditionFailure() }
        precondition(fallingAway?.userConfirm(confirmation(reviewed), currentAddress: root) == true)
        try await waitFor { await fake.count() == 6 }
        fallingAway = nil
        precondition(weakBrowser == nil)
        await fake.finish(5, xml: listed("/share/"))
        print("Anonymous WebDAV explicit confirmation, lifecycle, and synthetic read checks passed")
    }
}
