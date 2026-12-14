import Foundation

enum AudioProblem: Error, Equatable {
    case access, duplicate, format, library, playback, busy, storageFull
}

enum ImportWriteFailure {
    static func isStorageExhaustion(_ error: Error) -> Bool {
        var cause: NSError? = error as NSError
        for _ in 0..<8 {
            guard let item = cause else { return false }
            if item.domain == NSCocoaErrorDomain && item.code == CocoaError.fileWriteOutOfSpace.rawValue { return true }
            if item.domain == NSPOSIXErrorDomain && item.code == Int(POSIXErrorCode.ENOSPC.rawValue) { return true }
            cause = item.userInfo[NSUnderlyingErrorKey] as? NSError
        }
        return false
    }
}

struct AudioImportBatch {
    enum Ending: Equatable { case completed, cancelled, libraryUnavailable, storageExhausted }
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
        if problem == .storageFull { ending = .storageExhausted }
        else if problem == .library { ending = .libraryUnavailable }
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
                if Task.isCancelled && problem != .storageFull && problem != .library {
                    status.ending = .cancelled
                    break
                }
                status.record(problem, file: url)
                if status.ending != nil { break }
            } catch {
                if ImportWriteFailure.isStorageExhaustion(error) {
                    status.record(.storageFull, file: url)
                    break
                }
                if Task.isCancelled { status.ending = .cancelled; break }
                status.record(.access, file: url)
            }
            publish(status)
        }
        if status.ending == nil { status.ending = .completed }
        publish(status)
    }
}
