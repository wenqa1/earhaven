import Combine
import Foundation
#if os(iOS)
import UIKit
#endif

/// One foreground browser per Sources presentation. The caller binds the scene lifecycle and
/// explicit controls; no method loads anything on init, page appearance, activation or typing.
@MainActor
final class AnonymousWebDAVSession: ObservableObject {
    struct Confirmation: Equatable {
        fileprivate let nonce: UUID
    }

    enum Preparation: Equatable {
        case unavailable, invalidAddress, review(Confirmation)
    }

    @Published private(set) var state: SourcesDirectoryState
    private let sessionID: UUID
    private let loader: any WebDAVBodyLoader
    private let canUseNetworkHere: @MainActor () -> Bool
    private var foreground = false
    private var proposal: (token: Confirmation, endpoint: WebDAVEndpoint)?
    private var reader: WebDAVDirectoryReader?
    private var active: SourcesDirectoryRequest?
    private var work: Task<Void, Never>?

    private init(loader: any WebDAVBodyLoader, canUseNetworkHere: @escaping @MainActor () -> Bool) {
        let id = UUID()
        sessionID = id
        state = SourcesDirectoryState(session: id)
        self.loader = loader
        self.canUseNetworkHere = canUseNetworkHere
    }

    #if WEBDAV_ANONYMOUS_SESSION_TEST
    static func testing(loader: any WebDAVBodyLoader, canUseNetworkHere: @escaping @MainActor () -> Bool) -> AnonymousWebDAVSession {
        AnonymousWebDAVSession(loader: loader, canUseNetworkHere: canUseNetworkHere)
    }
    #endif

    #if os(iOS)
    /// No product call site until the permission explanation and device QA are ready. With
    /// the existing Info.plist this factory cannot authorize a socket-opening operation.
    convenience init() {
        self.init(loader: WebDAVURLSessionLoader()) {
            guard UIApplication.shared.applicationState == .active,
                  let reason = Bundle.main.object(forInfoDictionaryKey: "NSLocalNetworkUsageDescription") as? String else {
                return false
            }
            return !reason.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        }
    }
    #endif

    deinit { work?.cancel() }

    /// Call with the presenting scene's `scenePhase == .active`. Losing focus is
    /// fail-closed: it does not queue network work for later.
    func setForeground(_ value: Bool) {
        foreground = value
        if !value { close() }
    }

    func openOverview() {
        if state.route == .closed { apply(.openSources) }
    }

    /// The review sheet must explain that the chosen server gets a read-only HTTPS listing
    /// request, that an OS permission may appear, and that no tracks or login are sent.
    /// Preparing the review never contacts the network.
    func prepareUserConnection(address: String) -> Preparation {
        draftEdited()
        guard foreground && canUseNetworkHere() else { return .unavailable }
        guard let endpoint = try? WebDAVEndpoint(address) else { return .invalidAddress }
        let token = Confirmation(nonce: UUID())
        proposal = (token, endpoint)
        return .review(token)
    }

    /// Bind only to the visible review's affirmative button, not to its appearance, dismissal,
    /// a retry timer, a permission callback or saved configuration read. Each ticket is one-use.
    @discardableResult
    func userConfirm(_ ticket: Confirmation, currentAddress: String) -> Bool {
        guard let proposed = proposal, proposed.token == ticket else { return false }
        // Consume before comparing the draft or starting work. A stale callback cannot reuse it.
        proposal = nil
        guard let current = try? WebDAVEndpoint(currentAddress), current == proposed.endpoint,
              state.route == .overview, eligible() else { return false }
        let sourceID = UUID()
        reader = WebDAVDirectoryReader(scope: current, sourceID: sourceID, sessionID: sessionID, loader: loader)
        return start(apply(.openWebDAV(sourceID: sourceID, endpoint: current)))
    }

    func draftEdited() {
        close()
        openOverview()
    }

    @discardableResult
    func userOpenFolder(_ pathKey: String) -> Bool {
        guard active == nil, eligible() else { return false }
        return start(apply(.openChild(pathKey: pathKey)))
    }

    @discardableResult
    func userRetry() -> Bool {
        guard active == nil, eligible(), let frame = state.current else { return false }
        switch frame.phase {
        case .idle, .loading: return false
        case .loaded, .failed: return start(apply(.retry))
        }
    }

    func back() {
        proposal = nil
        cancelRead()
        apply(.back)
        if state.route != .directory { reader = nil }
    }

    func close() {
        proposal = nil
        cancelRead()
        reader = nil
        if state.route != .closed { apply(.close) }
    }

    private func eligible() -> Bool {
        guard foreground && canUseNetworkHere() else { close(); return false }
        return true
    }

    @discardableResult
    private func apply(_ action: SourcesDirectoryState.Action) -> SourcesDirectoryState.Effect {
        var next = state
        let effect = next.reduce(action)
        state = next
        return effect
    }

    private func start(_ effect: SourcesDirectoryState.Effect) -> Bool {
        guard case .describeRead(let request) = effect, let reader else { return false }
        active = request
        work = Task { [weak self, reader] in
            // Recheck after the task receives a timeslice, without retaining the browser
            // across I/O. The reader itself checks cancellation before and after transport.
            guard !Task.isCancelled, self?.canDispatch(request) == true else { return }
            let outcome: SourcesDirectoryState.Outcome
            do {
                outcome = try await reader.readExplicit(request)
            } catch is CancellationError {
                // Foundation can cancel a still-current request without the caller cancelling.
                guard !Task.isCancelled else { return }
                outcome = .failed(.unreachable)
            } catch {
                outcome = .failed(.invalidResponse)
            }
            guard !Task.isCancelled else { return }
            self?.complete(request, with: outcome)
        }
        return true
    }

    private func canDispatch(_ request: SourcesDirectoryRequest) -> Bool {
        active == request && eligible()
    }

    private func complete(_ request: SourcesDirectoryRequest, with outcome: SourcesDirectoryState.Outcome) {
        guard canDispatch(request) else { return }
        active = nil
        work = nil
        apply(.completed(request, outcome))
    }

    private func cancelRead() {
        active = nil
        work?.cancel()
        work = nil
    }
}
