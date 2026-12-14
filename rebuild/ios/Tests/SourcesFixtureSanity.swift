import Foundation

@main enum SourcesFixtureSanity {
    static func step(_ session: inout SourcesFixtureSession) async throws {
        guard let request = session.pending else { preconditionFailure("Expected a read") }
        let outcome = try await session.response(to: request)
        session.send(.completed(request, outcome))
    }

    static func loaded(_ session: SourcesFixtureSession) -> SourcesDirectoryPage {
        guard case .loaded(let page)? = session.state.current?.phase else { preconditionFailure("Missing listing") }
        return page
    }

    static func main() async throws {
        var sample = SourcesFixtureSession()
        precondition(sample.available && sample.state.route == .overview && sample.pending == nil)
        sample.openRoot()
        guard let old = sample.pending else { preconditionFailure("Root was not requested") }
        let late = try await sample.response(to: old)
        sample.send(.back)
        sample.openRoot()
        sample.send(.completed(old, late))
        precondition(sample.pending != nil && sample.pending != old)
        try await step(&sample)
        let root = loaded(sample)
        precondition(root.evidence == .verified && root.children.count == 6)
        for child in root.children {
            sample.send(.openChild(pathKey: child.pathKey))
            if !child.isCollection {
                precondition(sample.pending == nil && loaded(sample) == root)
                continue
            }
            precondition(sample.selection == child)
            try await step(&sample)
            switch child.name {
            case "雨夜", "Soundcheck":
                let partial = loaded(sample)
                precondition(partial.evidence == .partial)
                precondition(partial.children.isEmpty == (child.name == "Soundcheck"))
                sample.send(.retry)
                precondition(sample.state.current?.phase.previous == partial)
                try await step(&sample)
                let recovered = loaded(sample)
                precondition(recovered.evidence == .verified && recovered.children.count == 1)
                precondition(!recovered.children[0].isCollection)
            case "Sundays":
                precondition(loaded(sample).evidence == .verifiedEmpty)
            case "Backstage", "Private":
                let issue: SourcesDirectoryFailure = child.name == "Private" ? .forbidden : .authenticationRequired
                precondition(sample.state.current?.phase == .failed(issue, previous: nil))
            default:
                preconditionFailure("Unknown fixture")
            }
            sample.send(.back)
            precondition(loaded(sample) == root && sample.pending == nil)
        }
        var second = SourcesFixtureSession(openSample: true)
        guard let other = second.pending else { preconditionFailure("Missing screenshot request") }
        let wrongSession = try await second.response(to: old)
        precondition(wrongSession == .failed(.invalidResponse))
        second.send(.completed(old, late))
        precondition(second.pending == other)
        let afterClose = try await second.response(to: other)
        second.send(.close)
        second.send(.completed(other, afterClose))
        precondition(second.state.route == .closed && second.state.frames.isEmpty && second.pending == nil)
    }
}
