import Foundation

@main enum SourcesDirectorySanity {
    private static func described(_ effect: SourcesDirectoryState.Effect) -> SourcesDirectoryRequest {
        guard case .describeRead(let request) = effect else { preconditionFailure("missing read description") }
        return request
    }

    private static func listing(_ endpoint: WebDAVEndpoint, verified: Bool,
                                rows: [(String, Bool)] = []) throws -> WebDAVDirectoryListing {
        func response(_ path: String, collection: Bool) -> String {
            let type = collection ? "<d:collection/>" : ""
            return "<d:response><d:href>\(path)</d:href><d:propstat><d:prop><d:resourcetype>\(type)</d:resourcetype></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>"
        }
        let selfProof = verified ? response(endpoint.encodedCollectionPath, collection: true) : ""
        let items = rows.map { response($0.0, collection: $0.1) }.joined()
        let xml = "<d:multistatus xmlns:d=\"DAV:\">\(selfProof)\(items)</d:multistatus>"
        return try WebDAVDirectoryListing.parse(Data(xml.utf8), httpStatus: 207, endpoint: endpoint)
    }

    static func main() throws {
        let root = try WebDAVEndpoint("https://music.example.test/library/")
        let other = try WebDAVEndpoint("https://music.example.test/other/")
        let source = UUID()
        let parent = try listing(root, verified: true, rows: [("/library/album/", true), ("/library/track.wav", false)])
        guard let folder = parent.children.first(where: { $0.isCollection }),
              let file = parent.children.first(where: { !$0.isCollection }) else { preconditionFailure("Invalid fixture") }

        var state = SourcesDirectoryState(session: UUID())
        precondition(state.route == .closed && state.reduce(.openWebDAV(sourceID: source, endpoint: root)) == .none)
        precondition(state.reduce(.openSources) == .none && state.route == .overview && state.reduce(.retry) == .none)
        let first = described(state.reduce(.openWebDAV(sourceID: source, endpoint: root)))
        _ = state.reduce(.completed(first, .failed(.timeout)))
        precondition(state.current?.phase == .failed(.timeout, previous: nil))
        let retry = described(state.reduce(.retry))
        precondition(retry.generation > first.generation)
        precondition(state.reduce(.completed(first, .listing(parent))) == .none)
        precondition(state.current?.phase == .loading(retry, previous: nil))
        _ = state.reduce(.completed(retry, .listing(parent)))
        guard let parentFrame = state.current, case .loaded(let parentPage) = parentFrame.phase else {
            preconditionFailure("Parent not loaded")
        }
        precondition(parentPage.evidence == .verified)
        precondition(state.reduce(.openChild(pathKey: file.pathKey)) == .none)
        let oldChild = described(state.reduce(.openChild(pathKey: folder.pathKey)))
        precondition(oldChild.directory.encodedCollectionPath == "/library/album/")
        let partial = try listing(oldChild.directory, verified: false)
        precondition(state.reduce(.back) == .none && state.current == parentFrame)
        precondition(state.reduce(.completed(oldChild, .listing(partial))) == .none && state.current == parentFrame)
        let newChild = described(state.reduce(.openChild(pathKey: folder.pathKey)))
        _ = state.reduce(.completed(newChild, .listing(partial)))
        guard case .loaded(let partialPage)? = state.current?.phase else { preconditionFailure("Partial not shown") }
        precondition(partialPage.evidence == .partial && partialPage.children.isEmpty)
        let confirm = described(state.reduce(.retry))
        let actual = try listing(newChild.directory, verified: true)
        _ = state.reduce(.completed(confirm, .listing(actual)))
        guard case .loaded(let verified)? = state.current?.phase else { preconditionFailure("No verified empty") }
        precondition(verified.evidence == .verifiedEmpty)
        let verifyAgain = described(state.reduce(.retry))
        let wrongScope = try listing(other, verified: true)
        _ = state.reduce(.completed(verifyAgain, .listing(wrongScope)))
        precondition(state.current?.phase == .failed(.invalidResponse, previous: verified))
        precondition(state.reduce(.back) == .none && state.current == parentFrame)

        let replacement = described(state.reduce(.openWebDAV(sourceID: UUID(), endpoint: root)))
        precondition(replacement.sourceID != source && state.frames.count == 1)
        _ = state.reduce(.completed(retry, .listing(parent)))
        precondition(state.current?.phase == .loading(replacement, previous: nil))
        precondition(state.reduce(.close) == .none)
        _ = state.reduce(.completed(replacement, .listing(parent)))
        precondition(state.route == .closed && state.current == nil)

        var newHost = SourcesDirectoryState(session: UUID())
        _ = newHost.reduce(.openSources)
        let reopened = described(newHost.reduce(.openWebDAV(sourceID: source, endpoint: root)))
        precondition(reopened.generation == first.generation && reopened.session != first.session)
        _ = newHost.reduce(.completed(first, .listing(parent)))
        precondition(newHost.current?.phase == .loading(reopened, previous: nil))
        precondition(newHost.reduce(.back) == .none && newHost.route == .overview)
        precondition(newHost.reduce(.back) == .none && newHost.route == .closed)
        print("Sources generations, partial results, Back and Close passed")
    }
}
