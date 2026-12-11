import EarHavenData
import EarHavenDomain
import XCTest

final class InMemoryRepositoriesTests: XCTestCase {
    func testAudioUpdatesByIDAndCanBeRemovedThroughTheContract() async throws {
        let repository: any AudioRepository = InMemoryRepository<AudioItem>()
        let other = AudioItem(id: "b", title: "Other")
        let replacement = AudioItem(id: "a", title: "Renamed")

        try await repository.save(other)
        try await repository.save(AudioItem(id: "a", title: "Original"))
        try await repository.save(replacement)

        let saved = try await repository.get(id: "a")
        let records = try await repository.list()
        XCTAssertEqual(saved, replacement)
        XCTAssertEqual(records, [replacement, other])

        try await repository.remove(id: "a")

        let removed = try await repository.get(id: "a")
        let remaining = try await repository.list()
        XCTAssertNil(removed)
        XCTAssertEqual(remaining, [other])
    }

    func testPlaybackProgressIsSeparateForEachLocationAndStore() async throws {
        let repository: any PlaybackProgressRepository = InMemoryRepository<PlaybackProgress>()
        let otherRepository: any PlaybackProgressRepository = InMemoryRepository<PlaybackProgress>()
        let local = PlaybackProgress(audioLocationID: "local", positionMs: 1_200)
        let remote = PlaybackProgress(audioLocationID: "remote", positionMs: 3_400)

        try await repository.save(local)
        try await repository.save(remote)

        let savedLocal = try await repository.get(id: "local")
        let savedRemote = try await repository.get(id: "remote")
        let otherRecords = try await otherRepository.list()
        XCTAssertEqual(savedLocal, local)
        XCTAssertEqual(savedRemote, remote)
        XCTAssertTrue(otherRecords.isEmpty)
    }

    func testSettingsStartWithDefaultsAndReplaceThePreviousValue() async throws {
        let repository: any SettingsRepository = InMemorySettingsRepository()
        let initial = try await repository.get()
        XCTAssertEqual(initial, Settings())

        try await repository.save(Settings(defaultSleepMinutes: 15))
        try await repository.save(Settings(defaultSleepMinutes: 30))

        let current = try await repository.get()
        XCTAssertEqual(current, Settings(defaultSleepMinutes: 30))
    }
}
