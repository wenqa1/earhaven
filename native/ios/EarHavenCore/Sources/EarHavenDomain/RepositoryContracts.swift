public protocol Repository: Sendable {
    associatedtype Record: Identifiable & Sendable where Record.ID == String

    func get(id: String) async throws -> Record?
    func list() async throws -> [Record]
    func save(_ record: Record) async throws
    func remove(id: String) async throws
}

public protocol AudioRepository: Repository where Record == AudioItem {}
public protocol AudioLocationRepository: Repository where Record == AudioLocation {}
public protocol CreatorRepository: Repository where Record == Creator {}
public protocol TagRepository: Repository where Record == Tag {
    func tags(forAudioID audioID: String) async throws -> [Tag]
    func attach(tagID: String, toAudioID audioID: String) async throws
    func detach(tagID: String, fromAudioID audioID: String) async throws
    func merge(sourceID: String, into targetID: String) async throws
}
public protocol PlaylistRepository: Repository where Record == Playlist {}
public protocol PlaybackProgressRepository: Repository where Record == PlaybackProgress {}
public protocol CoverRepository: Repository where Record == Cover {}
public protocol ImportJobRepository: Repository where Record == ImportJob {}
public protocol MediaSourceRepository: Repository where Record == MediaSource {}
public protocol ThemeRepository: Repository where Record == Theme {}

public protocol SettingsRepository: Sendable {
    func get() async throws -> Settings
    func save(_ settings: Settings) async throws
}

public enum AudioOrigin: String, Sendable {
    case localAudio = "local_audio"
    case video
    case webDAV = "webdav"
}

public struct AudioItem: Equatable, Identifiable, Sendable {
    public let id: String
    public let title: String
    public let creatorID: String
    public let durationMs: Int64?
    public let origin: AudioOrigin
    public let dedupeKey: String?
    public let coverMode: CoverKind

    public init(
        id: String,
        title: String,
        creatorID: String = Creator.uncategorizedID,
        durationMs: Int64? = nil,
        origin: AudioOrigin = .localAudio,
        dedupeKey: String? = nil,
        coverMode: CoverKind = .auto
    ) {
        self.id = id
        self.title = title
        self.creatorID = creatorID
        self.durationMs = durationMs
        self.origin = origin
        self.dedupeKey = dedupeKey
        self.coverMode = coverMode
    }
}

public enum AudioLocationAddress: Equatable, Sendable {
    case local(path: String)
    case webDAV(url: String, sourceID: String)
}

public struct AudioLocation: Equatable, Identifiable, Sendable {
    public let id: String
    public let audioID: String
    public let address: AudioLocationAddress
    public let isAvailable: Bool

    public init(id: String, audioID: String, address: AudioLocationAddress, isAvailable: Bool = true) {
        self.id = id
        self.audioID = audioID
        self.address = address
        self.isAvailable = isAvailable
    }
}

public struct Creator: Equatable, Identifiable, Sendable {
    public static let uncategorizedID = "00000000-0000-0000-0000-000000000001"

    public let id: String
    public let name: String

    public init(id: String, name: String) {
        self.id = id
        self.name = name
    }
}

public struct Tag: Equatable, Identifiable, Sendable {
    public let id: String
    public let name: String

    public init(id: String, name: String) {
        self.id = id
        self.name = name
    }
}

public struct PlaylistEntry: Equatable, Identifiable, Sendable {
    public let id: String
    public let audioID: String
    public let position: Int

    public init(id: String, audioID: String, position: Int) {
        self.id = id
        self.audioID = audioID
        self.position = position
    }
}

public struct Playlist: Equatable, Identifiable, Sendable {
    public let id: String
    public let name: String
    public let entries: [PlaylistEntry]

    public init(id: String, name: String, entries: [PlaylistEntry] = []) {
        self.id = id
        self.name = name
        self.entries = entries.sorted { $0.position < $1.position }
    }
}

public struct PlaybackProgress: Equatable, Identifiable, Sendable {
    public let audioLocationID: String
    public let positionMs: Int64

    public var id: String { audioLocationID }

    public init(audioLocationID: String, positionMs: Int64) {
        self.audioLocationID = audioLocationID
        self.positionMs = positionMs
    }
}

public enum CoverKind: String, Sendable {
    case auto, frame, custom
}

public struct Cover: Equatable, Identifiable, Sendable {
    public let id: String
    public let audioID: String
    public let kind: CoverKind
    public let imagePath: String?
    public let framePositionMs: Int64?
    public let isSelected: Bool

    public init(
        id: String,
        audioID: String,
        kind: CoverKind = .auto,
        imagePath: String? = nil,
        framePositionMs: Int64? = nil,
        isSelected: Bool = false
    ) {
        self.id = id
        self.audioID = audioID
        self.kind = kind
        self.imagePath = imagePath
        self.framePositionMs = framePositionMs
        self.isSelected = isSelected
    }
}

public enum ImportStage: String, Sendable {
    case queued, probing, extracting, covering, confirming, done, failed, canceled
}

public struct ImportFrameCandidate: Codable, Equatable, Sendable {
    public let positionMs: Int64
    public let imagePath: String?
    public let isSuggested: Bool?

    public init(positionMs: Int64, imagePath: String? = nil, isSuggested: Bool? = nil) {
        self.positionMs = positionMs
        self.imagePath = imagePath
        self.isSuggested = isSuggested
    }
}

public struct ImportJob: Equatable, Identifiable, Sendable {
    public let id: String
    public let displayName: String
    public let inputPath: String?
    public let stage: ImportStage
    public let progress: Double
    public let candidateFrames: [ImportFrameCandidate]

    public init(
        id: String,
        displayName: String,
        inputPath: String? = nil,
        stage: ImportStage = .queued,
        progress: Double = 0,
        candidateFrames: [ImportFrameCandidate] = []
    ) {
        self.id = id
        self.displayName = displayName
        self.inputPath = inputPath
        self.stage = stage
        self.progress = progress
        self.candidateFrames = candidateFrames
    }
}

public struct MediaSource: Equatable, Identifiable, Sendable {
    public let id: String
    public let name: String
    public let baseURL: String?
    public let credentialRef: String?

    public init(id: String, name: String, baseURL: String? = nil, credentialRef: String? = nil) {
        self.id = id
        self.name = name
        self.baseURL = baseURL
        self.credentialRef = credentialRef
    }
}

public struct Settings: Equatable, Sendable {
    public let defaultSleepMinutes: Int?

    public init(defaultSleepMinutes: Int? = nil) {
        self.defaultSleepMinutes = defaultSleepMinutes
    }
}

public enum ThemeMaterial: String, Sendable {
    case glass, solid
}

public enum ThemeBase: String, Sendable {
    case light, dark, system
}

public enum ThemeWallpaper: Codable, Equatable, Sendable {
    case cover
    case preset(String)
    case imagePath(String)
}

public enum PlayerSkin: String, Sendable {
    case disc, cover, wave
}

public struct Theme: Equatable, Identifiable, Sendable {
    public let id: String
    public let name: String
    public let material: ThemeMaterial
    public let base: ThemeBase
    /// A nil value follows the cover's accent color.
    public let accentHex: String?
    public let homeWallpaper: ThemeWallpaper
    public let playerWallpaper: ThemeWallpaper
    public let playerSkin: PlayerSkin
    public let grain: Bool

    public init(
        id: String,
        name: String,
        material: ThemeMaterial = .glass,
        base: ThemeBase = .system,
        accentHex: String? = nil,
        homeWallpaper: ThemeWallpaper = .cover,
        playerWallpaper: ThemeWallpaper = .cover,
        playerSkin: PlayerSkin = .disc,
        grain: Bool = false
    ) {
        self.id = id
        self.name = name
        self.material = material
        self.base = base
        self.accentHex = accentHex
        self.homeWallpaper = homeWallpaper
        self.playerWallpaper = playerWallpaper
        self.playerSkin = playerSkin
        self.grain = grain
    }
}
