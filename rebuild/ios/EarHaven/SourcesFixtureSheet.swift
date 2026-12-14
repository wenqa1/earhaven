#if DEBUG && (targetEnvironment(simulator) || SOURCES_FIXTURE_HOST_TEST)
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// Debug preview only. The entire request chain ends in this in-memory loader.
private struct SampleDirectoryLoader: WebDAVBodyLoader {
    static let root = "https://samples.example.invalid/share/"
    let isRetry: Bool

    func fetch(_ request: URLRequest, limit: Int) async throws -> WebDAVWireReply {
        try Task.checkCancellation()
        guard let target = request.url?.absoluteString, target.hasPrefix(Self.root),
              request.httpMethod == "PROPFIND", request.value(forHTTPHeaderField: "Depth") == "1",
              request.value(forHTTPHeaderField: "Authorization") == nil else { throw WebDAVParseError.address }
        let rain = "%E9%9B%A8%E5%A4%9C/"
        let path = String(target.dropFirst(Self.root.count))
        let rows: [String]
        switch path {
        case "":
            rows = ["", rain, "Soundcheck/", "Sundays/", "Backstage/", "Private/", "Dawn%20Chorus.flac"]
        case rain:
            let track = rain + "01%20%E5%A4%9C%E8%88%AA%20-%20After%20the%20last%20train%20%28piano%20and%20field%20recordings%29.m4a"
            rows = isRetry ? [rain, track] : [track]
        case "Soundcheck/":
            rows = isRetry ? [path, path + "Take%2001.wav"] : []
        case "Sundays/": rows = [path]
        case "Backstage/": return WebDAVWireReply(status: 401, body: Data())
        case "Private/": return WebDAVWireReply(status: 403, body: Data())
        default: throw WebDAVParseError.address
        }

        // All returned paths come from the fixed allowlist above, never from user input.
        let responses = rows.map { item -> String in
            let kind = item.isEmpty || item.hasSuffix("/") ? "<d:collection/>" : ""
            return """
            <d:response><d:href>/share/\(item)</d:href><d:propstat>
            <d:prop><d:resourcetype>\(kind)</d:resourcetype></d:prop>
            <d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
            """
        }.joined()
        let data = Data("<d:multistatus xmlns:d=\"DAV:\">\(responses)</d:multistatus>".utf8)
        guard data.count <= limit else { throw WebDAVPayloadLimit() }
        return WebDAVWireReply(status: 207, body: data)
    }
}

struct SourcesFixtureSession {
    private let sessionID: UUID
    private let sourceID = UUID()
    private let root = try? WebDAVEndpoint(SampleDirectoryLoader.root)
    private(set) var state: SourcesDirectoryState

    init(openSample: Bool = false) {
        let id = UUID()
        sessionID = id
        state = SourcesDirectoryState(session: id)
        state.reduce(.openSources)
        if openSample { openRoot() }
    }

    var available: Bool { root != nil }

    var pending: SourcesDirectoryRequest? {
        guard case .loading(let request, _)? = state.current?.phase else { return nil }
        return request
    }

    var selection: WebDAVChild? {
        guard let directory = state.current?.directory,
              let parent = state.frames.dropLast().last?.phase.previous else { return nil }
        return parent.children.first { $0.isCollection && $0.encodedPath == directory.encodedCollectionPath }
    }

    mutating func openRoot() {
        guard state.route == .overview, let root else { return }
        state.reduce(.openWebDAV(sourceID: sourceID, endpoint: root))
    }

    mutating func send(_ action: SourcesDirectoryState.Action) {
        state.reduce(action)
    }

    func response(to request: SourcesDirectoryRequest) async throws -> SourcesDirectoryState.Outcome {
        guard let root, pending == request else { return .failed(.invalidResponse) }
        let loader = SampleDirectoryLoader(isRetry: state.current?.phase.previous != nil)
        return try await WebDAVDirectoryReader(scope: root, sourceID: sourceID, sessionID: sessionID,
                                               loader: loader).readExplicit(request)
    }
}

#if os(iOS) && targetEnvironment(simulator)
import SwiftUI

@MainActor struct SourcesFixtureSheet: View {
    static let screenshot = ProcessInfo.processInfo.arguments.contains("--earhaven-screenshot-sources-fixture")
    static let enabled = screenshot || ProcessInfo.processInfo.arguments.contains("--earhaven-sources-fixture")

    @Environment(\.dismiss) private var dismiss
    @AccessibilityFocusState private var focus: String?
    @State private var returningTo: String?
    @State private var browser = SourcesFixtureSession(openSample: SourcesFixtureSheet.screenshot)

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                if browser.state.route == .directory {
                    Button(action: goBack) {
                        Label("sourcesFixture.back", systemImage: "chevron.backward").frame(minWidth: 48, minHeight: 48)
                    }
                }
                Spacer()
                Button(action: close) {
                    Label("sourcesFixture.close", systemImage: "xmark").frame(minWidth: 48, minHeight: 48)
                }
            }
            .labelStyle(.iconOnly).padding(.horizontal, 12)
            ScrollViewReader { proxy in
                ScrollView {
                    VStack(alignment: .leading, spacing: 16) {
                        heading.font(.largeTitle.bold()).accessibilityAddTraits(.isHeader)
                            .accessibilityFocused($focus, equals: "heading").id("heading")
                        Label("sourcesFixture.notice", systemImage: "info.circle")
                            .font(.subheadline).fixedSize(horizontal: false, vertical: true)
                        VStack(alignment: .leading, spacing: 12) {
                            if let frame = browser.state.current {
                                directory(frame.phase)
                            } else if browser.state.route == .closed {
                                EmptyView()
                            } else if browser.available {
                                folder(Text("sourcesFixture.share"), key: "sample") { browser.openRoot() }
                            } else {
                                Text("sourcesFixture.invalid")
                            }
                        }
                        .frame(maxWidth: .infinity, alignment: .leading).surface()
                    }
                    .frame(maxWidth: 640, alignment: .leading).padding(20)
                    .frame(maxWidth: .infinity)
                }
                .onAppear { focus = "heading" }
                .onChange(of: browser.state.frames.count) { _ in
                    let key = returningTo ?? "heading"
                    returningTo = nil
                    proxy.scrollTo(key, anchor: key == "heading" ? .top : .center)
                    focus = key
                }
            }
        }
        .background(ThemeBackdrop())
        .accessibilityAction(.escape) {
            if browser.state.route == .directory { goBack() } else { close() }
        }
        .task(id: browser.pending) { [request = browser.pending] in
            guard let request else { return }
            do {
                let outcome = try await browser.response(to: request)
                try Task.checkCancellation()
                browser.send(.completed(request, outcome))
            } catch is CancellationError {
                return
            } catch {
                if !Task.isCancelled { browser.send(.completed(request, .failed(.invalidResponse))) }
            }
        }
        .onDisappear { browser.send(.close) }
    }

    private var heading: Text {
        if let selected = browser.selection { return Text(verbatim: selected.name) }
        return browser.state.route == .directory ? Text("sourcesFixture.share") : Text("sourcesFixture.title")
    }

    private func goBack() {
        returningTo = browser.selection?.pathKey ?? "sample"
        browser.send(.back)
    }

    private func close() {
        browser.send(.close)
        dismiss()
    }

    @ViewBuilder private func directory(_ phase: SourcesDirectoryState.Phase) -> some View {
        switch phase {
        case .idle, .loading:
            ProgressView("sourcesFixture.loading")
        case .failed(let issue, _):
            Label(message(for: issue), systemImage: "exclamationmark.circle")
            retry
        case .loaded(let page):
            if page.evidence == .partial {
                Label("sourcesFixture.partial", systemImage: "exclamationmark.triangle")
                retry
            } else if page.evidence == .verifiedEmpty {
                Label("sourcesFixture.empty", systemImage: "folder")
            }
            if !browser.state.canDescend && page.children.contains(where: { $0.isCollection }) {
                Text("sourcesFixture.depth")
            }
            ForEach(page.children, id: \.pathKey) { child in
                if child.isCollection && browser.state.canDescend {
                    folder(Text(verbatim: child.name), key: child.pathKey) {
                        browser.send(.openChild(pathKey: child.pathKey))
                    }
                } else {
                    Label {
                        Text(verbatim: child.name).fixedSize(horizontal: false, vertical: true)
                    } icon: {
                        Image(systemName: child.isCollection ? "folder" : "doc")
                    }
                    .foregroundStyle(.secondary)
                    .frame(minHeight: 48, alignment: .leading)
                }
            }
        }
    }

    private var retry: some View {
        Button { browser.send(.retry) } label: {
            Label("sourcesFixture.retry", systemImage: "arrow.clockwise").frame(minHeight: 44)
        }
        .buttonStyle(.bordered)
    }

    private func folder(_ title: Text, key: String, open: @escaping () -> Void) -> some View {
        Button(action: open) {
            HStack(spacing: 12) {
                Image(systemName: "folder.fill").foregroundStyle(.tint).accessibilityHidden(true)
                title.font(.headline).multilineTextAlignment(.leading).fixedSize(horizontal: false, vertical: true)
                Spacer(minLength: 0)
                Image(systemName: "chevron.forward").font(.caption).accessibilityHidden(true)
            }
            .frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text("sourcesFixture.folder") + Text(verbatim: " ") + title)
        .accessibilityFocused($focus, equals: key).id(key)
    }

    private func message(for issue: SourcesDirectoryFailure) -> LocalizedStringKey {
        switch issue {
        case .authenticationRequired: return "sourcesFixture.auth"
        case .forbidden: return "sourcesFixture.denied"
        case .offline: return "sourcesFixture.offline"
        case .unreachable: return "sourcesFixture.unreachable"
        case .timeout: return "sourcesFixture.timeout"
        case .certificate: return "sourcesFixture.certificate"
        case .redirect: return "sourcesFixture.redirect"
        case .invalidResponse: return "sourcesFixture.invalid"
        case .limit: return "sourcesFixture.limit"
        }
    }
}
#endif
#endif
