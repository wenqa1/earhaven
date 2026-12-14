import Foundation

/// Correlation only; no authentication context, network transport or audio objects.
struct SourcesDirectoryRequest: Equatable {
    let session: UUID
    let generation: UInt64
    let sourceID: UUID
    let directory: WebDAVEndpoint
}

enum SourcesDirectoryFailure: Equatable {
    case offline, unreachable, timeout, authenticationRequired, forbidden, certificate, redirect, invalidResponse, limit
}

struct SourcesDirectoryPage: Equatable {
    enum Evidence: Equatable { case verified, verifiedEmpty, partial }
    let children: [WebDAVChild]
    let evidence: Evidence
    let skippedUnsafe: Int

    fileprivate init(_ listing: WebDAVDirectoryListing) {
        children = listing.children
        skippedUnsafe = listing.skippedUnsafe
        evidence = !listing.selfConfirmed || listing.skippedUnsafe > 0
            ? .partial : (listing.children.isEmpty ? .verifiedEmpty : .verified)
    }
}

struct SourcesDirectoryState {
    enum Route: Equatable { case closed, overview, directory }
    enum Phase: Equatable {
        case idle
        case loading(SourcesDirectoryRequest, previous: SourcesDirectoryPage?)
        case loaded(SourcesDirectoryPage)
        case failed(SourcesDirectoryFailure, previous: SourcesDirectoryPage?)

        var previous: SourcesDirectoryPage? {
            switch self {
            case .idle: return nil
            case .loaded(let page): return page
            case .loading(_, let previous), .failed(_, let previous): return previous
            }
        }
    }
    struct Frame: Equatable {
        let directory: WebDAVEndpoint
        fileprivate(set) var phase: Phase = .idle
    }
    enum Outcome: Equatable {
        case listing(WebDAVDirectoryListing)
        case failed(SourcesDirectoryFailure)
    }
    enum Action {
        case openSources, close, back
        case openWebDAV(sourceID: UUID, endpoint: WebDAVEndpoint)
        case openChild(pathKey: String)
        case retry
        case completed(SourcesDirectoryRequest, Outcome)
    }
    enum Effect: Equatable {
        case none
        case describeRead(SourcesDirectoryRequest)
    }

    static let maxDepth = 16
    private let session: UUID
    private var generation: UInt64 = 0
    private var sourceID: UUID?
    private var browsing = false
    private(set) var frames: [Frame] = []

    init(session: UUID) { self.session = session }

    var route: Route { !browsing ? .closed : (frames.isEmpty ? .overview : .directory) }
    var current: Frame? { frames.last }
    var canDescend: Bool { route == .directory && frames.count < Self.maxDepth }

    @discardableResult mutating func reduce(_ action: Action) -> Effect {
        switch action {
        case .openSources:
            browsing = true
        case .close:
            browsing = false
            sourceID = nil
            frames.removeAll()
        case .back:
            if frames.isEmpty { browsing = false }
            else { frames.removeLast() }
            if frames.isEmpty { sourceID = nil }
        case .openWebDAV(let sourceID, let endpoint):
            guard browsing else { return .none }
            self.sourceID = sourceID
            frames = [Frame(directory: endpoint)]
            return issueRead()
        case .openChild(let pathKey):
            guard canDescend, let frame = current, case .loaded(let page) = frame.phase,
                  let child = page.children.first(where: { $0.pathKey == pathKey }),
                  let next = frame.directory.folder(child) else { return .none }
            frames.append(Frame(directory: next))
            return issueRead()
        case .retry:
            return issueRead()
        case .completed(let request, let outcome):
            guard let frame = current, case .loading(let pending, let previous) = frame.phase,
                  pending == request else { return .none }
            let phase: Phase
            switch outcome {
            case .listing(let listing):
                phase = listing.directory == pending.directory
                    ? .loaded(SourcesDirectoryPage(listing)) : .failed(.invalidResponse, previous: previous)
            case .failed(let issue):
                phase = .failed(issue, previous: previous)
            }
            frames[frames.count - 1].phase = phase
        }
        return .none
    }

    private mutating func issueRead() -> Effect {
        guard browsing, let frame = current, let sourceID else { return .none }
        let previous = frame.phase.previous
        guard generation < UInt64.max else {
            frames[frames.count - 1].phase = .failed(.limit, previous: previous)
            return .none
        }
        generation += 1
        let request = SourcesDirectoryRequest(session: session, generation: generation, sourceID: sourceID, directory: frame.directory)
        frames[frames.count - 1].phase = .loading(request, previous: previous)
        return .describeRead(request)
    }
}
