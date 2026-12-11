import Foundation

public struct SleepTimerDeadlineFile {
    private let url: URL

    public init(url: URL) { self.url = url }

    public func load(legacyDeadlineMs: Int64? = nil) throws -> Int64? {
        let data: Data
        do {
            data = try Data(contentsOf: url)
        } catch let error as CocoaError where error.code == .fileReadNoSuchFile || error.code == .fileNoSuchFile {
            return legacyDeadlineMs.flatMap { $0 > 0 ? $0 : nil }
        }
        if data.isEmpty { return nil }
        guard let deadlineMs = Int64(String(decoding: data, as: UTF8.self)), deadlineMs > 0 else {
            throw CocoaError(.fileReadCorruptFile)
        }
        return deadlineMs
    }

    public func save(_ deadlineMs: Int64?) throws {
        try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        let value = deadlineMs.map { String($0) } ?? ""
        // An empty marker clears the deadline and takes precedence over the legacy setting.
        try Data(value.utf8).write(to: url, options: .atomic)
    }
}
