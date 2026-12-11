import CoreData
import Foundation

enum LibraryEntity: String, CaseIterable {
    case creator = "Creator"
    case audio = "Audio"
    case audioLocation = "AudioLocation"
    case tag = "Tag"
    case audioTag = "AudioTag"
    case playlist = "Playlist"
    case playlistEntry = "PlaylistEntry"
    case playbackProgress = "PlaybackProgress"
    case cover = "Cover"
    case importJob = "ImportJob"
    case sleepSettings = "SleepSettings"
    case themeDefinition = "ThemeDefinition"
    case mediaSource = "MediaSource"
}

enum LibrarySchema {
    // Keep this model unchanged when a new schema version is introduced.
    static func version1() -> NSManagedObjectModel {
        let creator = entity(.creator, [attribute("name", .stringAttributeType)])
        let audio = entity(.audio, [
            attribute("title", .stringAttributeType),
            attribute("durationMs", .integer64AttributeType, optional: true),
            attribute("origin", .stringAttributeType),
            attribute("dedupeKey", .stringAttributeType, optional: true),
            attribute("coverMode", .stringAttributeType),
        ])
        let audioLocation = entity(.audioLocation, [
            attribute("localPath", .stringAttributeType, optional: true),
            attribute("webDAVURL", .stringAttributeType, optional: true),
            attribute("isAvailable", .booleanAttributeType),
        ])
        let tag = entity(.tag, [attribute("name", .stringAttributeType)])
        let audioTag = entity(.audioTag)
        let playlist = entity(.playlist, [attribute("name", .stringAttributeType)])
        let playlistEntry = entity(.playlistEntry, [attribute("position", .integer64AttributeType)])
        let playbackProgress = entity(.playbackProgress, [attribute("positionMs", .integer64AttributeType)])
        let cover = entity(.cover, [
            attribute("kind", .stringAttributeType),
            attribute("imagePath", .stringAttributeType, optional: true),
            attribute("framePositionMs", .integer64AttributeType, optional: true),
            attribute("isSelected", .booleanAttributeType),
        ])
        let importJob = entity(.importJob, [
            attribute("displayName", .stringAttributeType),
            attribute("inputPath", .stringAttributeType, optional: true),
            attribute("stage", .stringAttributeType),
            attribute("progress", .doubleAttributeType),
            attribute("candidateFrames", .binaryDataAttributeType),
        ])
        let sleepSettings = entity(.sleepSettings, [
            attribute("defaultSleepMinutes", .integer64AttributeType, optional: true),
        ])
        let theme = entity(.themeDefinition, [
            attribute("name", .stringAttributeType),
            attribute("material", .stringAttributeType),
            attribute("base", .stringAttributeType),
            attribute("accentHex", .stringAttributeType, optional: true),
            attribute("homeWallpaper", .binaryDataAttributeType),
            attribute("playerWallpaper", .binaryDataAttributeType),
            attribute("playerSkin", .stringAttributeType),
            attribute("grain", .booleanAttributeType),
        ])
        let mediaSource = entity(.mediaSource, [
            attribute("name", .stringAttributeType),
            attribute("baseURL", .stringAttributeType, optional: true),
            attribute("credentialRef", .stringAttributeType, optional: true),
        ])

        link(creator, "audioItems", to: audio, "creator", deleteRule: .denyDeleteRule)
        link(audio, "locations", to: audioLocation, "audio")
        link(mediaSource, "locations", to: audioLocation, "source", deleteRule: .denyDeleteRule, childOptional: true)
        link(audioLocation, "playbackProgress", to: playbackProgress, "location", many: false)
        link(audio, "audioTags", to: audioTag, "audio")
        link(tag, "audioTags", to: audioTag, "tag")
        link(audio, "playlistEntries", to: playlistEntry, "audio")
        link(playlist, "entries", to: playlistEntry, "playlist")
        link(audio, "covers", to: cover, "audio")

        let model = NSManagedObjectModel()
        model.versionIdentifiers = ["1"]
        model.entities = [
            creator, audio, audioLocation, tag, audioTag, playlist, playlistEntry,
            playbackProgress, cover, importJob, sleepSettings, theme, mediaSource,
        ]
        return model
    }

    private static func entity(_ kind: LibraryEntity, _ attributes: [NSAttributeDescription] = []) -> NSEntityDescription {
        let entity = NSEntityDescription()
        entity.name = kind.rawValue
        entity.managedObjectClassName = NSStringFromClass(NSManagedObject.self)
        entity.properties = [
            attribute("id", .UUIDAttributeType),
            attribute("createdAt", .dateAttributeType),
            attribute("updatedAt", .dateAttributeType),
        ] + attributes
        entity.uniquenessConstraints = [["id"]]
        return entity
    }

    private static func attribute(_ name: String, _ type: NSAttributeType, optional: Bool = false) -> NSAttributeDescription {
        let attribute = NSAttributeDescription()
        attribute.name = name
        attribute.attributeType = type
        attribute.isOptional = optional
        return attribute
    }

    private static func link(
        _ parent: NSEntityDescription, _ childrenKey: String,
        to child: NSEntityDescription, _ parentKey: String,
        deleteRule: NSDeleteRule = .cascadeDeleteRule,
        many: Bool = true,
        childOptional: Bool = false
    ) {
        let children = NSRelationshipDescription()
        children.name = childrenKey
        children.destinationEntity = child
        children.isOptional = true
        children.minCount = 0
        children.maxCount = many ? 0 : 1
        children.deleteRule = deleteRule

        let owner = NSRelationshipDescription()
        owner.name = parentKey
        owner.destinationEntity = parent
        owner.isOptional = childOptional
        owner.minCount = childOptional ? 0 : 1
        owner.maxCount = 1
        owner.deleteRule = .nullifyDeleteRule

        parent.properties.append(children)
        child.properties.append(owner)
        children.inverseRelationship = owner
        owner.inverseRelationship = children
    }
}
