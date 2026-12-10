import CoreData
@testable import EarHavenData
import EarHavenDomain
import Foundation
import XCTest

final class CoreDataRepositoryTests: XCTestCase {
    func testImportedAudioAndLocationCommitTogetherAndRollBackTogether() async throws {
        let database = PersistentRepositories(store: try temporaryStore())
        let audio = AudioItem(id: UUID().uuidString, title: "Import")
        let invalid = AudioLocation(id: UUID().uuidString, audioID: audio.id, address: .local(path: ""))
        do {
            try await database.saveImportedTrack(PlaybackTrack(audio: audio, location: invalid))
            XCTFail("The invalid audio location was committed")
        } catch {
            XCTAssertEqual(error as? LibraryStoreError, .invalidValue("localPath"))
        }
        let afterFailure = try await database.audio.get(id: audio.id)
        let rejected = try await database.audioLocations.get(id: invalid.id)
        XCTAssertNil(afterFailure)
        XCTAssertNil(rejected)

        let location = AudioLocation(id: UUID().uuidString, audioID: audio.id, address: .local(path: "ImportedAudio/tone.wav"))
        try await database.saveImportedTrack(PlaybackTrack(audio: audio, location: location))
        let savedAudio = try await database.audio.get(id: audio.id)
        let savedLocation = try await database.audioLocations.get(id: location.id)
        XCTAssertEqual(savedAudio, audio)
        XCTAssertEqual(savedLocation, location)
    }

    func testCreatorRemovalReassignsAudioAndKeepsItsRelations() async throws {
        let store = try temporaryStore()
        let database = PersistentRepositories(store: store)
        let fixture = LibraryFixture()
        try await fixture.save(in: database)

        try await database.creators.remove(id: fixture.creator.id)
        let removed = try await database.creators.get(id: fixture.creator.id)
        let audio = try await database.audio.get(id: fixture.audio.id)
        let location = try await database.audioLocations.get(id: fixture.local.id)
        let progress = try await database.playbackProgress.get(id: fixture.local.id)
        let cover = try await database.covers.get(id: fixture.cover.id)
        let tags = try await database.tags.tags(forAudioID: fixture.audio.id)
        let playlist = try await database.playlists.get(id: fixture.playlist.id)

        XCTAssertNil(removed)
        XCTAssertEqual(audio?.creatorID, Creator.uncategorizedID)
        XCTAssertEqual(audio?.title, fixture.audio.title)
        XCTAssertEqual(location, fixture.local)
        XCTAssertEqual(progress, fixture.localProgress)
        XCTAssertEqual(cover, fixture.cover)
        XCTAssertEqual(tags, [fixture.tag])
        XCTAssertEqual(playlist, fixture.playlist)

        do {
            try await database.creators.remove(id: Creator.uncategorizedID)
            XCTFail("The uncategorized creator was deleted")
        } catch {
            XCTAssertEqual(error as? LibraryStoreError, .protectedCreator)
        }
    }

    func testTagMergeKeepsUnionAndPreservesExistingAssociationIDs() async throws {
        let store = try temporaryStore()
        let database = PersistentRepositories(store: store)
        let fixture = LibraryFixture()
        try await fixture.save(in: database)
        let target = Tag(id: UUID().uuidString, name: "触发音")
        try await database.tags.save(target)
        try await database.tags.attach(tagID: target.id, toAudioID: fixture.audio.id)

        try await withThrowingTaskGroup(of: Void.self) { tasks in
            for _ in 0..<4 {
                tasks.addTask {
                    try await database.tags.attach(tagID: fixture.tag.id, toAudioID: fixture.otherAudio.id)
                }
            }
            try await tasks.waitForAll()
        }
        let previous = try await joinIDs(in: store)
        XCTAssertEqual(previous.count, 3)

        do {
            try await database.tags.merge(sourceID: fixture.tag.id, into: UUID().uuidString)
            XCTFail("Merging into an unknown tag succeeded")
        } catch let error as LibraryStoreError {
            guard case .missingRecord(.tag, _) = error else { return XCTFail("Unexpected error: \(error)") }
        }
        let afterFailure = try await joinIDs(in: store)
        XCTAssertEqual(afterFailure, previous)

        try await database.tags.merge(sourceID: fixture.tag.id, into: target.id)
        let remaining = try await database.tags.list()
        let firstTags = try await database.tags.tags(forAudioID: fixture.audio.id)
        let secondTags = try await database.tags.tags(forAudioID: fixture.otherAudio.id)
        let merged = try await joinIDs(in: store)

        XCTAssertEqual(remaining, [target])
        XCTAssertEqual(firstTags, [target])
        XCTAssertEqual(secondTags, [target])
        XCTAssertEqual(merged.count, 2)
        XCTAssertEqual(merged[fixture.audio.id + target.id], previous[fixture.audio.id + target.id])
        XCTAssertEqual(merged[fixture.otherAudio.id + target.id], previous[fixture.otherAudio.id + fixture.tag.id])

        try await database.tags.detach(tagID: target.id, fromAudioID: fixture.audio.id)
        let detached = try await database.tags.tags(forAudioID: fixture.audio.id)
        let remainingAttachment = try await database.tags.tags(forAudioID: fixture.otherAudio.id)
        XCTAssertTrue(detached.isEmpty)
        XCTAssertEqual(remainingAttachment, [target])
    }

    func testPlaylistWriteRollsBackOnMissingAudioThenCanReorder() async throws {
        let database = PersistentRepositories(store: try temporaryStore())
        let fixture = LibraryFixture()
        try await fixture.save(in: database)
        let entry = fixture.playlist.entries[0]
        let invalid = Playlist(id: fixture.playlist.id, name: "Invalid", entries: [
            PlaylistEntry(id: entry.id, audioID: entry.audioID, position: 1),
            PlaylistEntry(id: UUID().uuidString, audioID: UUID().uuidString, position: 2),
        ])

        do {
            try await database.playlists.save(invalid)
            XCTFail("A playlist entry with missing audio was written")
        } catch let error as LibraryStoreError {
            guard case .missingRecord(.audio, _) = error else { return XCTFail("Unexpected error: \(error)") }
        }
        let afterFailure = try await database.playlists.get(id: fixture.playlist.id)
        XCTAssertEqual(afterFailure, fixture.playlist)

        let entries = fixture.playlist.entries.reversed().enumerated().map { position, entry in
            PlaylistEntry(id: entry.id, audioID: entry.audioID, position: position)
        }
        let reordered = Playlist(id: fixture.playlist.id, name: fixture.playlist.name, entries: entries)
        try await database.playlists.save(reordered)
        let saved = try await database.playlists.get(id: reordered.id)
        XCTAssertEqual(saved, reordered)
    }

    func testAudioLocationCannotMoveItsCheckpointToAnotherAudio() async throws {
        let database = PersistentRepositories(store: try temporaryStore())
        let fixture = LibraryFixture()
        try await fixture.save(in: database)
        let moved = AudioLocation(id: fixture.local.id, audioID: fixture.otherAudio.id, address: fixture.local.address)

        do {
            try await database.audioLocations.save(moved)
            XCTFail("A location with playback progress changed its audio")
        } catch {
            XCTAssertEqual(error as? LibraryStoreError, .locationOwnerCannotChange)
        }
        let location = try await database.audioLocations.get(id: fixture.local.id)
        let progress = try await database.playbackProgress.get(id: fixture.local.id)
        XCTAssertEqual(location, fixture.local)
        XCTAssertEqual(progress, fixture.localProgress)

        let unavailable = AudioLocation(id: fixture.local.id, audioID: fixture.audio.id, address: fixture.local.address, isAvailable: false)
        try await database.audioLocations.save(unavailable)
        let updated = try await database.audioLocations.get(id: unavailable.id)
        let preservedProgress = try await database.playbackProgress.get(id: unavailable.id)
        XCTAssertEqual(updated, unavailable)
        XCTAssertEqual(preservedProgress, fixture.localProgress)
    }

    func testDuplicateDedupeKeyIsRejectedWithoutChangingSavedAudio() async throws {
        let database = PersistentRepositories(store: try temporaryStore())
        let fixture = LibraryFixture()
        try await fixture.save(in: database)
        let duplicate = AudioItem(id: fixture.otherAudio.id, title: "Unexpected", dedupeKey: fixture.audio.dedupeKey)

        do {
            try await database.audio.save(duplicate)
            XCTFail("Two distinct audio records accepted the same deduplication key")
        } catch {
            XCTAssertEqual(error as? LibraryStoreError, .duplicateDedupeKey)
        }
        let original = try await database.audio.get(id: fixture.audio.id)
        let other = try await database.audio.get(id: fixture.otherAudio.id)
        XCTAssertEqual(original, fixture.audio)
        XCTAssertEqual(other, fixture.otherAudio)

        let empty = AudioItem(id: UUID().uuidString, title: "Empty key", dedupeKey: "")
        try await database.audio.save(empty)
        try await database.audio.save(AudioItem(id: UUID().uuidString, title: "Another empty key", dedupeKey: ""))
        let saved = try await database.audio.get(id: empty.id)
        XCTAssertEqual(saved, empty)
    }

    func testDuplicateLocalPathForSameAudioIsRejected() async throws {
        let database = PersistentRepositories(store: try temporaryStore())
        let fixture = LibraryFixture()
        try await fixture.save(in: database)
        let duplicate = AudioLocation(id: UUID().uuidString, audioID: fixture.audio.id, address: fixture.local.address)

        do {
            try await database.audioLocations.save(duplicate)
            XCTFail("An audio accepted two locations with the same local path")
        } catch {
            XCTAssertEqual(error as? LibraryStoreError, .duplicateLocalPath)
        }
        let rejected = try await database.audioLocations.get(id: duplicate.id)
        let original = try await database.audioLocations.get(id: fixture.local.id)
        XCTAssertNil(rejected)
        XCTAssertEqual(original, fixture.local)

        let otherAudio = AudioLocation(id: duplicate.id, audioID: fixture.otherAudio.id, address: fixture.local.address)
        try await database.audioLocations.save(otherAudio)
        let saved = try await database.audioLocations.get(id: otherAudio.id)
        XCTAssertEqual(saved, otherAudio)
    }

    func testDeletingALocationRemovesOnlyItsCheckpointAndCoverSelectionIsExclusive() async throws {
        let database = PersistentRepositories(store: try temporaryStore())
        let fixture = LibraryFixture()
        try await fixture.save(in: database)
        try await database.audioLocations.remove(id: fixture.local.id)
        let checkpoints = try await database.playbackProgress.list()
        XCTAssertEqual(checkpoints, [fixture.remoteProgress])

        let custom = Cover(id: UUID().uuidString, audioID: fixture.audio.id, kind: .custom, isSelected: true)
        try await database.covers.save(custom)
        let covers = try await database.covers.list()
        let selectedAudio = try await database.audio.get(id: fixture.audio.id)
        XCTAssertEqual(covers.count, 2)
        XCTAssertEqual(covers.filter(\.isSelected), [custom])
        XCTAssertEqual(selectedAudio?.coverMode, .custom)

        let original = fixture.audio
        let edited = AudioItem(
            id: original.id, title: "Renamed", creatorID: original.creatorID, durationMs: original.durationMs,
            origin: original.origin, dedupeKey: original.dedupeKey, coverMode: .auto
        )
        try await database.audio.save(edited)
        let afterMetadataSave = try await database.audio.get(id: edited.id)
        XCTAssertEqual(afterMetadataSave?.title, "Renamed")
        XCTAssertEqual(afterMetadataSave?.coverMode, .custom)

        try await database.covers.remove(id: custom.id)
        let clearedAudio = try await database.audio.get(id: fixture.audio.id)
        XCTAssertEqual(clearedAudio?.coverMode, .auto)
    }

    func testMediaSourceRejectsEmbeddedCredentials() async throws {
        let database = PersistentRepositories(store: try temporaryStore())
        let invalid = MediaSource(id: UUID().uuidString, name: "NAS", baseURL: "https://user:dummy@nas.invalid/dav")
        do {
            try await database.mediaSources.save(invalid)
            XCTFail("The source accepted credentials embedded in its URL")
        } catch {
            XCTAssertEqual(error as? LibraryStoreError, .invalidValue("WebDAV URL"))
        }
        let saved = try await database.mediaSources.list()
        XCTAssertTrue(saved.isEmpty)
    }

    private func temporaryStore() throws -> LibraryStore {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: false)
        addTeardownBlock { try FileManager.default.removeItem(at: folder) }
        return try LibraryStore(url: folder.appendingPathComponent("Library.sqlite"))
    }

    private func joinIDs(in store: LibraryStore) async throws -> [String: String] {
        try await store.read { context in
            let request = NSFetchRequest<NSManagedObject>(entityName: "AudioTag")
            return try Dictionary(uniqueKeysWithValues: context.fetch(request).map { link in
                let audio = try link.required("audio", as: NSManagedObject.self).identifier()
                let tag = try link.required("tag", as: NSManagedObject.self).identifier()
                return (audio + tag, try link.identifier())
            })
        }
    }
}
