import CoreData
@testable import EarHavenData
import EarHavenDomain
import Foundation
import XCTest

final class CoreDataPersistenceTests: XCTestCase {
    func testVersionOneReopensEveryTableWithUUIDsAndTimestamps() async throws {
        let url = try temporaryStoreURL()
        let fixture = LibraryFixture()
        do {
            let repositories = PersistentRepositories(store: try LibraryStore(url: url))
            try await fixture.save(in: repositories)
        }

        let store = try LibraryStore(url: url)
        try await fixture.assertRoundTrip(in: PersistentRepositories(store: store))
        let metadata = try NSPersistentStoreCoordinator.metadataForPersistentStore(ofType: NSSQLiteStoreType, at: url)
        let model = LibrarySchema.version1()
        XCTAssertEqual(model.versionIdentifiers, ["1"])
        XCTAssertTrue(model.isConfiguration(withName: nil, compatibleWithStoreMetadata: metadata))
        XCTAssertEqual(Set(model.entitiesByName.keys), Set(LibraryEntity.allCases.map(\.rawValue)))

        let counts = try await store.read { context in
            try LibraryEntity.allCases.map { entity in
                let rows = try context.fetch(NSFetchRequest<NSManagedObject>(entityName: entity.rawValue))
                for row in rows {
                    let _: UUID = try row.required("id")
                    let created: Date = try row.required("createdAt")
                    let updated: Date = try row.required("updatedAt")
                    XCTAssertLessThanOrEqual(created, updated)
                }
                return rows.count
            }
        }
        XCTAssertTrue(counts.allSatisfy { $0 > 0 })
        let source = try XCTUnwrap(model.entitiesByName["MediaSource"])
        XCTAssertEqual(Set(source.attributesByName.keys), ["id", "createdAt", "updatedAt", "name", "baseURL", "credentialRef"])
    }

    func testKnownAdditiveMigrationPreservesAllRecordsAndAssociations() async throws {
        let url = try temporaryStoreURL()
        let fixture = LibraryFixture()
        do {
            let repositories = PersistentRepositories(store: try LibraryStore(url: url))
            try await fixture.save(in: repositories)
        }
        let successor = try additiveSuccessorModel()
        do {
            let migrated = try LibraryStore(url: url, model: successor, previousModels: [LibrarySchema.version1()])
            try await fixture.assertRoundTrip(in: PersistentRepositories(store: migrated))
        }

        let metadata = try NSPersistentStoreCoordinator.metadataForPersistentStore(ofType: NSSQLiteStoreType, at: url)
        XCTAssertTrue(successor.isConfiguration(withName: nil, compatibleWithStoreMetadata: metadata))
        XCTAssertFalse(LibrarySchema.version1().isConfiguration(withName: nil, compatibleWithStoreMetadata: metadata))
        let reopened = try LibraryStore(url: url, model: successor)
        try await fixture.assertRoundTrip(in: PersistentRepositories(store: reopened))
    }

    func testUnrecognizedSchemaIsRejectedWithTheOriginalStoreIntact() async throws {
        let url = try temporaryStoreURL()
        let successor = try additiveSuccessorModel()
        let fixture = LibraryFixture()
        do {
            let repositories = PersistentRepositories(store: try LibraryStore(url: url, model: successor))
            try await fixture.save(in: repositories)
        }
        XCTAssertThrowsError(try LibraryStore(url: url)) { error in
            XCTAssertEqual(error as? LibraryStoreError, .unsupportedSchema)
        }

        let original = try LibraryStore(url: url, model: successor)
        try await fixture.assertRoundTrip(in: PersistentRepositories(store: original))
    }

    private func temporaryStoreURL() throws -> URL {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: false)
        addTeardownBlock { try FileManager.default.removeItem(at: folder) }
        return folder.appendingPathComponent("Library.sqlite")
    }

    private func additiveSuccessorModel() throws -> NSManagedObjectModel {
        // This is a test-only successor. The production app still creates schema version one.
        let model = LibrarySchema.version1()
        let creator = try XCTUnwrap(model.entitiesByName["Creator"])
        let optional = NSAttributeDescription()
        optional.name = "displayHint"
        optional.attributeType = .stringAttributeType
        optional.isOptional = true
        creator.properties.append(optional)
        model.versionIdentifiers = ["2-test"]
        return model
    }
}

struct LibraryFixture {
    let creator = Creator(id: UUID().uuidString, name: "耳语博主")
    let tag = Tag(id: UUID().uuidString, name: "低语")
    let source = MediaSource(
        id: UUID().uuidString, name: "NAS", baseURL: "https://nas.invalid/dav", credentialRef: "keychain-reference"
    )
    let settings = Settings(defaultSleepMinutes: 30)
    let theme = Theme(
        id: UUID().uuidString, name: "夜灯", material: .solid, base: .dark, accentHex: "#E6BE8A",
        homeWallpaper: .preset("glow"), playerWallpaper: .imagePath("theme/player.jpg"), playerSkin: .wave, grain: true
    )
    let job = ImportJob(
        id: UUID().uuidString, displayName: "Whisper.mp4", inputPath: "staging/whisper.mp4", stage: .confirming, progress: 0.75,
        candidateFrames: [ImportFrameCandidate(positionMs: 400), ImportFrameCandidate(positionMs: 900, imagePath: "frames/900.jpg")]
    )
    let audio: AudioItem
    let otherAudio = AudioItem(id: UUID().uuidString, title: "Rain")
    let local: AudioLocation
    let remote: AudioLocation
    let localProgress: PlaybackProgress
    let remoteProgress: PlaybackProgress
    let cover: Cover
    let playlist: Playlist

    init() {
        let audio = AudioItem(
            id: UUID().uuidString, title: "Whisper", creatorID: creator.id, durationMs: 60_000,
            origin: .video, dedupeKey: "synthetic-dedupe-key", coverMode: .frame
        )
        self.audio = audio
        let local = AudioLocation(id: UUID().uuidString, audioID: audio.id, address: .local(path: "audio/whisper.m4a"))
        let remote = AudioLocation(
            id: UUID().uuidString, audioID: audio.id,
            address: .webDAV(url: "https://nas.invalid/dav/Whisper.m4a", sourceID: source.id), isAvailable: false
        )
        self.local = local
        self.remote = remote
        localProgress = PlaybackProgress(audioLocationID: local.id, positionMs: 1_500)
        remoteProgress = PlaybackProgress(audioLocationID: remote.id, positionMs: 42_000)
        cover = Cover(
            id: UUID().uuidString, audioID: audio.id, kind: .frame,
            imagePath: "covers/whisper.jpg", framePositionMs: 900, isSelected: true
        )
        playlist = Playlist(id: UUID().uuidString, name: "睡前", entries: [
            PlaylistEntry(id: UUID().uuidString, audioID: audio.id, position: 1),
            PlaylistEntry(id: UUID().uuidString, audioID: otherAudio.id, position: 0),
        ])
    }

    func save(in database: PersistentRepositories) async throws {
        try await database.creators.save(creator)
        try await database.audio.save(audio)
        try await database.audio.save(otherAudio)
        try await database.mediaSources.save(source)
        try await database.audioLocations.save(local)
        try await database.audioLocations.save(remote)
        try await database.tags.save(tag)
        try await database.tags.attach(tagID: tag.id, toAudioID: audio.id)
        try await database.playlists.save(playlist)
        try await database.playbackProgress.save(localProgress)
        try await database.playbackProgress.save(remoteProgress)
        try await database.covers.save(cover)
        try await database.importJobs.save(job)
        try await database.settings.save(settings)
        try await database.themes.save(theme)
    }

    func assertRoundTrip(in database: PersistentRepositories) async throws {
        let savedCreator = try await database.creators.get(id: creator.id)
        let unclassified = try await database.creators.get(id: Creator.uncategorizedID)
        let savedAudio = try await database.audio.get(id: audio.id)
        let savedOtherAudio = try await database.audio.get(id: otherAudio.id)
        let locations = try await database.audioLocations.list()
        let tags = try await database.tags.tags(forAudioID: audio.id)
        let savedPlaylist = try await database.playlists.get(id: playlist.id)
        let checkpoints = try await database.playbackProgress.list()
        let savedCover = try await database.covers.get(id: cover.id)
        let savedJob = try await database.importJobs.get(id: job.id)
        let savedSettings = try await database.settings.get()
        let savedTheme = try await database.themes.get(id: theme.id)
        let savedSource = try await database.mediaSources.get(id: source.id)

        XCTAssertEqual(savedCreator, creator)
        XCTAssertEqual(unclassified, Creator(id: Creator.uncategorizedID, name: "未归类"))
        XCTAssertEqual(savedAudio, audio)
        XCTAssertEqual(savedOtherAudio, otherAudio)
        XCTAssertEqual(locations, [local, remote].sorted { $0.id < $1.id })
        XCTAssertEqual(tags, [tag])
        XCTAssertEqual(savedPlaylist, playlist)
        XCTAssertEqual(savedPlaylist?.entries.map(\.audioID), [otherAudio.id, audio.id])
        XCTAssertEqual(checkpoints, [localProgress, remoteProgress].sorted { $0.id < $1.id })
        XCTAssertEqual(savedCover, cover)
        XCTAssertEqual(savedJob, job)
        XCTAssertEqual(savedSettings, settings)
        XCTAssertEqual(savedTheme, theme)
        XCTAssertEqual(savedSource, source)
    }
}
