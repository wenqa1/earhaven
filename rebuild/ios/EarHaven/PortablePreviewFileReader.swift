import Foundation
import Dispatch

#if canImport(Darwin)
import Darwin
#elseif os(Linux)
import Glibc
#endif

enum PortableBackupReviewFormat: Equatable, Sendable {
    case fullV10, fullV11, playlistMirrorV4
}

// Do not store names, asset references, metadata, settings, raw bytes, or filesystem errors here.
struct PortableBackupSummary: Equatable, Sendable {
    let format: PortableBackupReviewFormat
    let customPlaylists: Int
    let skippedPlaylists: Int
    let offlineSectionSupplied: Bool
    let offlineTracks: Int?
    let offlinePlaylists: Int?
    let offlineFavorites: Int?
    let creators: Int?
    let tags: Int?
}

enum PortableBackupReview: Equatable, Sendable {
    case summary(PortableBackupSummary)
    case unreadable, unsupported, invalid, limit
}

/// A single URL supplied by the system picker. Cancellation is the only thrown error.
func readPortableBackupReview(_ url: URL) async throws -> PortableBackupReview {
    try Task.checkCancellation()
    #if canImport(Darwin)
    let cancellation = PortableBackupReadCancellation()
    let result: PortableBackupReview = try await withTaskCancellationHandler {
        try await withCheckedThrowingContinuation { continuation in
            DispatchQueue.global(qos: .utility).async {
                continuation.resume(with: Result {
                    try PortablePreviewFileReader.coordinatedReview(url, cancellation: cancellation)
                })
            }
        }
    } onCancel: {
        cancellation.cancel()
    }
    try Task.checkCancellation()
    return result
    #else
    // Do not substitute unscoped access for the production file-picker contract.
    return .unreadable
    #endif
}

enum PortablePreviewFileReader {
    private enum ReadFailure: Error {
        case unreadable, limit
    }

    private static let chunkSize = 16 * 1024

    // Pure bounded reader: a short, nonempty chunk is not EOF. At the exact cap,
    // read one more byte to distinguish EOF from an oversized document.
    static func review(
        readChunk: (Int) throws -> Data,
        verifyEOF: (Int) throws -> Void = { _ in },
        checkCancellation: () throws -> Void
    ) throws -> PortableBackupReview {
        do {
            var bytes = Data()
            while true {
                try checkCancellation()
                let requested = min(chunkSize, PortablePreviewDecoder.maxBytes + 1 - bytes.count)
                let chunk = try readChunk(requested)
                try checkCancellation()
                guard chunk.count <= requested else { throw ReadFailure.unreadable }
                if chunk.isEmpty { break }
                guard chunk.count <= PortablePreviewDecoder.maxBytes - bytes.count else {
                    throw ReadFailure.limit
                }
                bytes.append(chunk)
            }
            try verifyEOF(bytes.count)
            try checkCancellation()
            let review = project(PortablePreviewDecoder.decode(bytes))
            try checkCancellation()
            return review
        } catch is CancellationError {
            throw CancellationError()
        } catch {
            try checkCancellation()
            return error as? ReadFailure == .limit ? .limit : .unreadable
        }
    }

    private static func project(_ decoded: PortablePreviewResult) -> PortableBackupReview {
        switch decoded {
        case .rejected(.unsupported): return .unsupported
        case .rejected(.malformed): return .invalid
        case .rejected(.limit): return .limit
        case .ready(let preview):
            let format: PortableBackupReviewFormat
            switch preview.format {
            case .fullV10: format = .fullV10
            case .fullV11: format = .fullV11
            case .playlistMirrorV4: format = .playlistMirrorV4
            }
            let offline = preview.offline
            return .summary(PortableBackupSummary(
                format: format,
                customPlaylists: preview.customPlaylists.count,
                skippedPlaylists: preview.skippedPlaylists,
                offlineSectionSupplied: offline != nil,
                offlineTracks: offline?.catalog?.count,
                offlinePlaylists: offline?.playlists?.count,
                offlineFavorites: offline?.favorites?.count,
                creators: offline?.categories?.groups?.filter { $0 == .creator }.count,
                tags: offline?.categories?.groups?.filter { $0 == .tag }.count
            ))
        }
    }

    #if canImport(Darwin) || os(Linux)
    private static func isLocalFileURL(_ url: URL) -> Bool {
        url.isFileURL && (url.host == nil || url.host == "") && url.path.hasPrefix("/") &&
            url.user == nil && url.password == nil && url.port == nil && url.query == nil && url.fragment == nil
    }

    private static func isRegular(_ value: stat) -> Bool {
        (value.st_mode & mode_t(S_IFMT)) == mode_t(S_IFREG) && value.st_size >= 0
    }

    private static func fileMetadata(_ url: URL) throws -> stat {
        guard isLocalFileURL(url) else { throw ReadFailure.unreadable }
        var value = stat()
        let status: Int32 = url.withUnsafeFileSystemRepresentation {
            guard let path = $0 else { return -1 }
            return lstat(path, &value)
        }
        guard status == 0, isRegular(value) else { throw ReadFailure.unreadable }
        return value
    }

    private static func sameFile(_ a: stat, _ b: stat) -> Bool {
        a.st_dev == b.st_dev && a.st_ino == b.st_ino
    }

    private static func sameVersion(_ a: stat, _ b: stat) -> Bool {
        guard sameFile(a, b), a.st_size == b.st_size else { return false }
        #if canImport(Darwin)
        let (am, bm, ac, bc) = (a.st_mtimespec, b.st_mtimespec, a.st_ctimespec, b.st_ctimespec)
        #else
        let (am, bm, ac, bc) = (a.st_mtim, b.st_mtim, a.st_ctim, b.st_ctim)
        #endif
        return am.tv_sec == bm.tv_sec && am.tv_nsec == bm.tv_nsec && ac.tv_sec == bc.tv_sec && ac.tv_nsec == bc.tv_nsec
    }

    private static func reviewRegularFile(
        _ url: URL, selected: stat, checkCancellation: () throws -> Void
    ) throws -> PortableBackupReview {
        try checkCancellation()
        let pathEntry = try fileMetadata(url)
        guard sameFile(pathEntry, selected) else { throw ReadFailure.unreadable }
        if Int64(pathEntry.st_size) > Int64(PortablePreviewDecoder.maxBytes) { throw ReadFailure.limit }

        let fd: Int32 = url.withUnsafeFileSystemRepresentation {
            guard let path = $0 else { return -1 }
            // NOFOLLOW refuses a last-component symlink even if swapped after
            // lstat. NONBLOCK prevents waiting on a FIFO swapped into that slot.
            return open(path, O_RDONLY | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK)
        }
        guard fd >= 0 else { throw ReadFailure.unreadable }
        defer { _ = close(fd) }
        var start = stat()
        guard fstat(fd, &start) == 0, isRegular(start), sameFile(start, pathEntry) else { throw ReadFailure.unreadable }
        if Int64(start.st_size) > Int64(PortablePreviewDecoder.maxBytes) { throw ReadFailure.limit }

        return try review(readChunk: { requested in
            var buffer = Data(count: requested)
            let length = buffer.withUnsafeMutableBytes { read(fd, $0.baseAddress, requested) }
            guard length >= 0 && length <= requested else { throw ReadFailure.unreadable }
            buffer.count = length
            return buffer
        }, verifyEOF: { length in
            var end = stat()
            guard fstat(fd, &end) == 0, isRegular(end), sameVersion(start, end),
                  Int64(end.st_size) == Int64(length),
                  sameVersion(end, try fileMetadata(url)) else { throw ReadFailure.unreadable }
        }, checkCancellation: checkCancellation)
    }

    private static func sanitized(
        checkCancellation: () throws -> Void, _ action: () throws -> PortableBackupReview
    ) throws -> PortableBackupReview {
        do { return try action() }
        catch is CancellationError { throw CancellationError() }
        catch {
            try checkCancellation()
            return error as? ReadFailure == .limit ? .limit : .unreadable
        }
    }
    #endif

    #if canImport(Darwin)
    fileprivate static func coordinatedReview(
        _ url: URL, cancellation: PortableBackupReadCancellation
    ) throws -> PortableBackupReview {
        try cancellation.check()
        guard isLocalFileURL(url), url.startAccessingSecurityScopedResource() else { return .unreadable }
        defer { url.stopAccessingSecurityScopedResource() }
        let coordinator = NSFileCoordinator(filePresenter: nil)
        try cancellation.bind(coordinator)
        var problem: NSError?
        var value: PortableBackupReview = .unreadable
        // The OS-mediated file provider may materialize the user's file. The
        // app does not connect to a network service, copy or retain the source.
        coordinator.coordinate(readingItemAt: url, options: .withoutChanges, error: &problem) { coordinated in
            value = (try? sanitized(checkCancellation: cancellation.check) {
                let selected = try fileMetadata(url)
                return try reviewRegularFile(coordinated, selected: selected, checkCancellation: cancellation.check)
            }) ?? .unreadable
        }
        try cancellation.check()
        return problem == nil ? value : .unreadable
    }
    #elseif os(Linux)
    /// Host-only file-descriptor checks. Never compiled into the iOS app.
    static func reviewHostFixture(
        _ url: URL, checkCancellation: () throws -> Void = {}
    ) throws -> PortableBackupReview {
        try sanitized(checkCancellation: checkCancellation) {
            try checkCancellation()
            return try reviewRegularFile(url, selected: fileMetadata(url), checkCancellation: checkCancellation)
        }
    }
    #endif
}

#if canImport(Darwin)
/// Only the lock-protected flag and handle cross threads. Apple's coordinator
/// cancel() is cross-thread safe; the actual read checks cancellation separately.
private final class PortableBackupReadCancellation: @unchecked Sendable {
    private let lock = NSLock()
    private var cancelled = false
    private weak var coordinator: NSFileCoordinator?

    func bind(_ coordinator: NSFileCoordinator) throws {
        lock.lock()
        defer { lock.unlock() }
        guard !cancelled else { throw CancellationError() }
        self.coordinator = coordinator
    }

    func check() throws {
        lock.lock()
        defer { lock.unlock() }
        guard !cancelled else { throw CancellationError() }
    }

    func cancel() {
        lock.lock()
        cancelled = true
        let active = coordinator
        lock.unlock()
        active?.cancel()
    }
}
#endif
