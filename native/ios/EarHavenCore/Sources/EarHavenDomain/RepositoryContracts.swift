public protocol Repository: Sendable {
    associatedtype Record: Identifiable & Sendable where Record.ID == String

    func get(id: String) async throws -> Record?
    func list() async throws -> [Record]
    func save(_ record: Record) async throws
    func remove(id: String) async throws
}

public protocol AudioRepository: Repository where Record == AudioItem {}
public protocol CreatorRepository: Repository where Record == Creator {}
public protocol TagRepository: Repository where Record == Tag {}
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

public struct AudioItem: Equatable, Identifiable, Sendable {
    public let id: String
    public let title: String

    public init(id: String, title: String) {
        self.id = id
        self.title = title
    }
}

public struct Creator: Identifiable, Sendable {
    public let id: String
    public let name: String

    public init(id: String, name: String) {
        self.id = id
        self.name = name
    }
}

public struct Tag: Identifiable, Sendable {
    public let id: String
    public let name: String

    public init(id: String, name: String) {
        self.id = id
        self.name = name
    }
}

public struct Playlist: Identifiable, Sendable {
    public let id: String
    public let name: String

    public init(id: String, name: String) {
        self.id = id
        self.name = name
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

public struct Cover: Identifiable, Sendable {
    public let id: String
    public let audioID: String

    public init(id: String, audioID: String) {
        self.id = id
        self.audioID = audioID
    }
}

public struct ImportJob: Identifiable, Sendable {
    public let id: String
    public let displayName: String

    public init(id: String, displayName: String) {
        self.id = id
        self.displayName = displayName
    }
}

public struct MediaSource: Identifiable, Sendable {
    public let id: String
    public let name: String

    public init(id: String, name: String) {
        self.id = id
        self.name = name
    }
}

public struct Settings: Equatable, Sendable {
    public let defaultSleepMinutes: Int?

    public init(defaultSleepMinutes: Int? = nil) {
        self.defaultSleepMinutes = defaultSleepMinutes
    }
}

public struct Theme: Identifiable, Sendable {
    public let id: String
    public let name: String

    public init(id: String, name: String) {
        self.id = id
        self.name = name
    }
}
