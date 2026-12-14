import Foundation

enum AudioProblem: Error, Equatable {
    case access, duplicate, format, library, playback, busy
}

struct AudioImportBatch {
    enum Ending: Equatable { case completed, cancelled, libraryUnavailable }
    struct Issue: Identifiable {
        let id: Int
        let fileName: String
        let problem: AudioProblem
    }

    let total: Int
    private(set) var imported = 0
    private(set) var conflicts = 0
    private(set) var failed = 0
    private(set) var issues: [Issue] = []
    private(set) var ending: Ending?
    var processed: Int { imported + conflicts + failed }
    var unprocessed: Int { total - processed }

    init(total: Int) { self.total = total }

    private mutating func record(_ problem: AudioProblem, file: URL) {
        if problem == .duplicate { conflicts += 1 }
        else { failed += 1 }
        if issues.count < 3 {
            issues.append(Issue(id: processed, fileName: file.lastPathComponent, problem: problem))
        }
    }

    /// Add acknowledges only a committed file. Cancellation does not roll back prior items.
    @MainActor static func run(_ urls: [URL], publish: (Self) -> Void,
                               add: (URL) async throws -> Void) async {
        var status = Self(total: urls.count)
        for url in urls {
            if Task.isCancelled { status.ending = .cancelled; break }
            do {
                try await add(url)
                status.imported += 1
            } catch is CancellationError {
                status.ending = .cancelled
                break
            } catch let problem as AudioProblem {
                if Task.isCancelled { status.ending = .cancelled; break }
                status.record(problem, file: url)
                if problem == .library { status.ending = .libraryUnavailable; break }
            } catch {
                if Task.isCancelled { status.ending = .cancelled; break }
                status.record(.access, file: url)
            }
            publish(status)
        }
        if status.ending == nil { status.ending = .completed }
        publish(status)
    }
}
