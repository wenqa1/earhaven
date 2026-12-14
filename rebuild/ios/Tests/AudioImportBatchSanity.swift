import Foundation

@main struct AudioImportBatchSanity {
    struct Failure: Error { let message: String }

    static func check(_ result: @autoclosure () -> Bool, _ message: String) throws {
        if !result() { throw Failure(message: message) }
    }

    @MainActor static func main() async throws {
        let urls = ["窗边.wav", "broken.wav", "雨后.wav", "duplicate.wav"].map {
            URL(fileURLWithPath: "/synthetic/import/" + $0)
        }
        var order: [URL] = []
        var states: [AudioImportBatch] = []
        await AudioImportBatch.run(urls, publish: { states.append($0) }) { url in
            order.append(url)
            if url == urls[1] { throw AudioProblem.format }
            if url == urls[3] { throw AudioProblem.duplicate }
        }
        try check(order == urls, "selection wasn't processed sequentially")
        try check(states.map(\.processed) == [1, 2, 3, 4, 4], "file-count progress drifted")
        try check(states.last?.imported == 2 && states.last?.failed == 1 && states.last?.conflicts == 1 &&
                  states.last?.ending == .completed, "the batch lost the two successful items")
        try check(states.last?.issues.map(\.fileName) == ["broken.wav", "duplicate.wav"], "wrong actionable errors")

        states = []
        await AudioImportBatch.run(urls, publish: { states.append($0) }) { url in
            if url == urls[1] { throw AudioProblem.library }
        }
        try check(states.last?.imported == 1 && states.last?.failed == 1 && states.last?.unprocessed == 2 &&
                  states.last?.ending == .libraryUnavailable, "catalog failure did not preserve/stop")

        states = []
        var storageOrder: [URL] = []
        let leaf = NSError(domain: NSPOSIXErrorDomain, code: Int(POSIXErrorCode.ENOSPC.rawValue))
        let nested = NSError(domain: NSCocoaErrorDomain, code: CocoaError.fileWriteUnknown.rawValue,
                             userInfo: [NSUnderlyingErrorKey: leaf])
        await AudioImportBatch.run(urls, publish: { states.append($0) }) { url in
            storageOrder.append(url)
            if url == urls[1] { throw nested }
        }
        try check(storageOrder == Array(urls.prefix(2)) && states.last?.imported == 1 && states.last?.failed == 1 &&
                  states.last?.unprocessed == 2 && states.last?.ending == .storageExhausted &&
                  states.last?.issues.first?.problem == .storageFull, "disk-full incorrectly processed the suffix")
        let exact = NSError(domain: NSCocoaErrorDomain, code: CocoaError.fileWriteOutOfSpace.rawValue)
        try check(ImportWriteFailure.isStorageExhaustion(exact), "confirmed write shortage ignored")
        let mistaken = NSError(domain: "fixture.invalid.domain", code: CocoaError.fileWriteOutOfSpace.rawValue)
        try check(!ImportWriteFailure.isStorageExhaustion(mistaken), "foreign error code mistaken for disk exhaustion")

        let cancellation = await Task { @MainActor in
            var report: AudioImportBatch?
            await AudioImportBatch.run(urls, publish: { report = $0 }) { url in
                if url == urls[0] { withUnsafeCurrentTask { $0?.cancel() } }
                else { throw Failure(message: "a cancelled run shouldn't visit the next file") }
            }
            return report
        }.value
        try check(cancellation?.ending == .cancelled && cancellation?.imported == 1 && cancellation?.unprocessed == 3,
                  "cancellation erased a completed item or visited further items")

        states = []
        await AudioImportBatch.run(urls, publish: { states.append($0) }) { url in
            if url == urls[1] { throw CancellationError() }
        }
        try check(states.last?.ending == .cancelled && states.last?.imported == 1 &&
                  states.last?.failed == 0 && states.last?.unprocessed == 3,
                  "cancelled current item was counted as an ordinary failure")
        try checkDiskRecovery()
        print("Audio import batch and pending-copy recovery passed")
    }

    static func checkDiskRecovery() throws {
        let files = FileManager.default
        let root = files.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try files.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? files.removeItem(at: root) }
        let audio = root.appendingPathComponent("Audio", isDirectory: true)
        let store = MediaIdentityStore(url: root.appendingPathComponent("catalog.json"))
        try files.createDirectory(at: audio, withIntermediateDirectories: false)
        try files.createDirectory(at: store.pendingCopies, withIntermediateDirectories: false)
        let source = root.appendingPathComponent("source.wav")
        let prepared = root.appendingPathComponent("prepared.wav")
        let sample = Data([4, 5, 6])
        try sample.write(to: source)
        let before = try store.open(fileNames: [], legacyFavorites: [])
        var after = before
        let entry = try after.append("窗边.wav")
        let pending = store.pendingCopies.appendingPathComponent(entry.id.uuidString)
        let target = audio.appendingPathComponent(entry.fileName)
        try sample.write(to: pending)
        try store.settlePendingCopy(pending, in: audio, catalog: before)
        try check(!files.fileExists(atPath: pending.path) && !files.fileExists(atPath: target.path),
                  "a stage without a committed catalog entry became visible")
        try sample.write(to: pending)
        try store.save(after)
        let recovered = try store.open(fileNames: [], legacyFavorites: [])
        try store.settlePendingCopy(pending, in: audio, catalog: recovered)
        let recoveredData = try Data(contentsOf: target)
        try check(recoveredData == sample && !files.fileExists(atPath: pending.path),
                  "committed interrupted import didn't complete at its exact destination")
        try Data([9]).write(to: pending)
        var refused = false
        do { try store.settlePendingCopy(pending, in: audio, catalog: recovered) }
        catch { refused = true }
        let occupied = try Data(contentsOf: target)
        let staged = try Data(contentsOf: pending)
        try check(refused && occupied == sample && staged == Data([9]),
                  "recovery overwrote an occupied destination")
        try files.removeItem(at: pending)
        try files.copyItem(at: source, to: prepared)
        var second = after
        let next = try second.append("雨后.wav")
        try store.commitOwnedImport(prepared, entry: next, in: audio, before: after, after: second)
        let original = try Data(contentsOf: source)
        let copied = try Data(contentsOf: audio.appendingPathComponent(next.fileName))
        try check(original == sample && copied == sample,
                  "successful import did not preserve source and copied bytes")

        let exhausted = NSError(domain: NSCocoaErrorDomain, code: CocoaError.fileWriteOutOfSpace.rawValue)
        var afterThird = second
        let third = try afterThird.append("低空间.wav")
        let thirdPending = store.pendingCopies.appendingPathComponent(third.id.uuidString)
        let thirdTarget = audio.appendingPathComponent(third.fileName)
        let committedBytes = try Data(contentsOf: store.url)
        try files.copyItem(at: source, to: prepared)
        var fullRejected = false
        do {
            try store.commitOwnedImport(prepared, entry: third, in: audio, before: second, after: afterThird,
                                       persistCatalog: { _ in throw exhausted })
        } catch { fullRejected = ImportWriteFailure.isStorageExhaustion(error) }
        let unchangedCatalog = try Data(contentsOf: store.url)
        let unchangedSource = try Data(contentsOf: source)
        try check(fullRejected && unchangedCatalog == committedBytes && unchangedSource == sample &&
                  !files.fileExists(atPath: thirdPending.path) && !files.fileExists(atPath: thirdTarget.path),
                  "failed publication destroyed the prefix/source or leaked a half-committed item")
        try files.copyItem(at: source, to: prepared)
        fullRejected = false
        do {
            try store.commitOwnedImport(prepared, entry: third, in: audio, before: second, after: afterThird,
                                       persistCatalog: { catalog in try store.save(catalog); throw exhausted })
        } catch { fullRejected = ImportWriteFailure.isStorageExhaustion(error) }
        let committedAfterInterruption = try store.open(fileNames: [entry.fileName, next.fileName], legacyFavorites: [])
        try check(fullRejected && committedAfterInterruption == afterThird && files.fileExists(atPath: thirdPending.path) &&
                  !files.fileExists(atPath: thirdTarget.path), "ambiguous commit purged the recoverable copy")
        try store.settlePendingCopy(thirdPending, in: audio, catalog: committedAfterInterruption)
        let recoveredThird = try Data(contentsOf: thirdTarget)
        let sourceAfterRecovery = try Data(contentsOf: source)
        try check(recoveredThird == sample && sourceAfterRecovery == sample && !files.fileExists(atPath: thirdPending.path),
                  "exact journal recovery changed bytes or left scratch")
    }
}
