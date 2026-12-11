import AVFoundation
import CryptoKit
import EarHavenDomain
import Foundation
import ImageIO
import UIKit

struct ImportMedia {
    enum Failure: Error {
        case unreadable, noAudio, unsupported, invalidCover, missingInput
    }

    static func copyDocument(from source: URL, to target: URL) throws {
        let access = source.startAccessingSecurityScopedResource()
        defer { if access { source.stopAccessingSecurityScopedResource() } }
        var coordinateError: NSError?
        var copyError: Error?
        NSFileCoordinator().coordinate(readingItemAt: source, options: .withoutChanges, error: &coordinateError) { file in
            do {
                let values = try file.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey])
                guard values.isRegularFile == true, values.isSymbolicLink != true else { throw Failure.unreadable }
                let reader = try FileHandle(forReadingFrom: file)
                defer { try? reader.close() }
                guard FileManager.default.createFile(atPath: target.path, contents: nil) else { throw Failure.unreadable }
                let writer = try FileHandle(forWritingTo: target)
                defer { try? writer.close() }
                while let chunk = try reader.read(upToCount: 256 * 1024), !chunk.isEmpty {
                    try Task.checkCancellation()
                    try writer.write(contentsOf: chunk)
                }
                try writer.synchronize()
            } catch { copyError = error }
        }
        if let coordinateError { throw coordinateError }
        if let copyError { throw copyError }
    }

    static func digest(_ url: URL) throws -> String {
        let file = try FileHandle(forReadingFrom: url)
        defer { try? file.close() }
        var hash = SHA256()
        while let data = try file.read(upToCount: 256 * 1024), !data.isEmpty {
            try Task.checkCancellation()
            hash.update(data: data)
        }
        return hash.finalize().map { String(format: "%02x", Int($0)) }.joined()
    }

    static func embeddedCover(from asset: AVURLAsset) async -> Data? {
        guard let metadata = try? await asset.load(.commonMetadata),
              let item = AVMetadataItem.metadataItems(from: metadata, filteredByIdentifier: .commonIdentifierArtwork).first,
              let artwork = try? await item.load(.dataValue) else { return nil }
        return try? normalizedCover(from: artwork)
    }

    static func normalizedCover(from data: Data) throws -> Data {
        let settings = [kCGImageSourceCreateThumbnailFromImageAlways: true,
                        kCGImageSourceCreateThumbnailWithTransform: true,
                        kCGImageSourceThumbnailMaxPixelSize: 768] as [CFString: Any]
        guard let source = CGImageSourceCreateWithData(data as CFData, nil),
              let image = CGImageSourceCreateThumbnailAtIndex(source, 0, settings as CFDictionary),
              let jpeg = UIImage(cgImage: image).jpegData(compressionQuality: 0.85) else { throw Failure.invalidCover }
        return jpeg
    }

    static func exportAudio(track: AVAssetTrack, to target: URL) async throws {
        let composition = AVMutableComposition()
        guard let audio = composition.addMutableTrack(withMediaType: .audio, preferredTrackID: kCMPersistentTrackID_Invalid) else {
            throw Failure.unsupported
        }
        let range = try await track.load(.timeRange)
        try audio.insertTimeRange(range, of: track, at: .zero)
        let descriptions = try await track.load(.formatDescriptions)
        let isAAC = descriptions.first.map { CMFormatDescriptionGetMediaSubType($0) == kAudioFormatMPEG4AAC } ?? false
        if isAAC {
            do {
                try await export(composition, as: AVAssetExportPresetPassthrough, to: target)
                return
            } catch is CancellationError {
                throw CancellationError()
            } catch {
                try? FileManager.default.removeItem(at: target)
            }
        }
        try await export(composition, as: AVAssetExportPresetAppleM4A, to: target)
    }

    private static func export(_ composition: AVMutableComposition, as preset: String, to target: URL) async throws {
        guard let session = AVAssetExportSession(asset: composition, presetName: preset),
              session.supportedFileTypes.contains(.m4a) else { throw Failure.unsupported }
        session.outputURL = target
        session.outputFileType = .m4a
        try await withTaskCancellationHandler {
            try Task.checkCancellation()
            try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, any Error>) in
                session.exportAsynchronously {
                    switch session.status {
                    case .completed: continuation.resume()
                    case .cancelled: continuation.resume(throwing: CancellationError())
                    default: continuation.resume(throwing: Failure.unsupported)
                    }
                }
                if Task.isCancelled { session.cancelExport() }
            }
        } onCancel: {
            session.cancelExport()
        }
        try Task.checkCancellation()
    }

    static func frameCandidates(from asset: AVURLAsset, durationMs: Int64, directory: String) async throws -> [ImportFrameCandidate] {
        guard durationMs > 0 else { return [] }
        let generator = AVAssetImageGenerator(asset: asset)
        generator.appliesPreferredTrackTransform = true
        generator.maximumSize = CGSize(width: 768, height: 768)
        let tolerance = CMTime(value: 1, timescale: 4)
        generator.requestedTimeToleranceBefore = tolerance
        generator.requestedTimeToleranceAfter = tolerance
        let ratios: [Double] = [0.05, 0.15, 0.25, 0.40, 0.55, 0.70, 0.85]
        let times = ratios.map { Int64(Double(durationMs) * $0) } + [min(10_000, durationMs - 1)]
        var candidates: [ImportFrameCandidate] = []
        var recommended = false
        for (index, time) in times.enumerated() {
            try Task.checkCancellation()
            let result = try? await withTaskCancellationHandler {
                try await generator.image(at: CMTime(value: time, timescale: 1_000))
            } onCancel: {
                generator.cancelAllCGImageGeneration()
            }
            guard let frame = result, let image = UIImage(cgImage: frame.image).jpegData(compressionQuality: 0.84) else { continue }
            let path = "\(directory)/frame-\(index).jpg"
            try image.write(to: LocalPlaybackLibrary.fileURL(for: path), options: .atomic)
            let quality = !recommended && isDetailed(frame.image)
            recommended = recommended || quality
            candidates.append(ImportFrameCandidate(positionMs: milliseconds(from: frame.actualTime) ?? time, imagePath: path, isSuggested: quality))
        }
        try Task.checkCancellation()
        return candidates
    }

    private static func isDetailed(_ image: CGImage) -> Bool {
        let side = 24
        let count = side * side
        var gray = [UInt8](repeating: 0, count: count)
        let drawn = gray.withUnsafeMutableBytes { bytes -> Bool in
            guard let context = CGContext(data: bytes.baseAddress, width: side, height: side, bitsPerComponent: 8,
                                          bytesPerRow: side, space: CGColorSpaceCreateDeviceGray(), bitmapInfo: CGImageAlphaInfo.none.rawValue) else { return false }
            context.draw(image, in: CGRect(x: 0, y: 0, width: side, height: side))
            return true
        }
        if !drawn { return false }
        let mean = Double(gray.reduce(0) { $0 + Int($1) }) / Double(count)
        let variance = gray.reduce(0.0) { sum, pixel in
            let delta = Double(pixel) - mean
            return sum + delta * delta
        } / Double(count)
        return mean >= 18 && variance >= 70
    }

    static func trashOriginal(_ bookmark: Data, matching expectedDigest: String) throws {
        var stale = false
        let source = try URL(resolvingBookmarkData: bookmark, options: [], relativeTo: nil, bookmarkDataIsStale: &stale)
        guard !stale, source.startAccessingSecurityScopedResource() else { throw Failure.missingInput }
        defer { source.stopAccessingSecurityScopedResource() }
        // Leave the file untouched if its provider does not support a recoverable move.
        var coordinateError: NSError?
        var trashError: Error?
        NSFileCoordinator().coordinate(writingItemAt: source, options: .forDeleting, error: &coordinateError) { url in
            do {
                guard try digest(url) == expectedDigest else { throw Failure.missingInput }
                try FileManager.default.trashItem(at: url, resultingItemURL: nil)
            } catch { trashError = error }
        }
        if let coordinateError { throw coordinateError }
        if let trashError { throw trashError }
    }

    static func bookmark(_ source: URL) -> Data? {
        guard source.startAccessingSecurityScopedResource() else { return nil }
        defer { source.stopAccessingSecurityScopedResource() }
        return try? source.bookmarkData(options: .minimalBookmark, includingResourceValuesForKeys: nil, relativeTo: nil)
    }
}

@MainActor
func beginImportCleanup(onExpiration: @MainActor @escaping () -> Void) -> () -> Void {
    var id = UIBackgroundTaskIdentifier.invalid
    let finish = {
        guard id != .invalid else { return }
        let current = id
        id = .invalid
        UIApplication.shared.endBackgroundTask(current)
    }
    id = UIApplication.shared.beginBackgroundTask(withName: "EarHaven import", expirationHandler: {
        Task { @MainActor in onExpiration(); finish() }
    })
    return finish
}

#if DEBUG && targetEnvironment(simulator)
extension ImportMedia {
    static func makeSimulatorFixtures(id: UUID) throws -> [URL] {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("SyntheticVideo-\(id)", isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        return try ["AAC", "MP3", "silent", "cancel", "duplicate"].map { type in
            let assetName = type == "duplicate" ? "AAC" : type
            guard var data = fixtureByName[assetName] else { throw Failure.missingInput }
            // A valid QuickTime free atom gives each test run its own digest.
            let marker = Data(id.uuidString.utf8)
            var length = UInt32(8 + marker.count).bigEndian
            withUnsafeBytes(of: &length) { data.append(contentsOf: $0) }
            data.append(contentsOf: "free".utf8)
            data.append(marker)
            let target = directory.appendingPathComponent("A5-\(type)-\(id).mov")
            try data.write(to: target, options: .atomic)
            return target
        }
    }
}
#endif
