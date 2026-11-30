import EarHavenData
import Foundation
import XCTest

final class SleepTimerDeadlineFileTests: XCTestCase {
    func testWrittenDeadlineAndClearAreVisibleToTheNextSession() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let url = directory.appendingPathComponent("SleepTimerDeadline")
        let store = SleepTimerDeadlineFile(url: url)
        let legacy: Int64 = 1_796_000_000_000
        XCTAssertNil(try store.load())
        XCTAssertEqual(try store.load(legacyDeadlineMs: legacy), legacy)

        let deadline = legacy + 60_000
        try store.save(deadline)
        XCTAssertEqual(try SleepTimerDeadlineFile(url: url).load(legacyDeadlineMs: legacy), deadline)
        try store.save(deadline + 1)
        XCTAssertEqual(try SleepTimerDeadlineFile(url: url).load(), deadline + 1)

        try store.save(nil)
        XCTAssertNil(try SleepTimerDeadlineFile(url: url).load(legacyDeadlineMs: legacy))
    }

    func testCorruptRecordDoesNotReviveALegacyDeadline() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let url = directory.appendingPathComponent("SleepTimerDeadline")
        try Data("invalid".utf8).write(to: url)
        XCTAssertThrowsError(try SleepTimerDeadlineFile(url: url).load(legacyDeadlineMs: 1_796_000_000_000))
    }
}
