package com.pcxx.earhaven.nativeapp.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "creator")
data class CreatorEntity(
    @PrimaryKey val id: String,
    val name: String,
    val createdAt: Long,
)

@Entity(
    tableName = "audio",
    foreignKeys = [
        ForeignKey(
            entity = CreatorEntity::class,
            parentColumns = ["id"],
            childColumns = ["creatorId"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [Index(value = ["dedupeKey"], unique = true), Index("creatorId")],
)
data class AudioEntity(
    @PrimaryKey val id: String,
    val title: String,
    val artist: String,
    val durationMs: Long,
    val origin: String,
    val dedupeKey: String?,
    val coverMode: String,
    val creatorId: String?,
    val createdAt: Long,
)

@Entity(
    tableName = "audio_location",
    foreignKeys = [
        ForeignKey(
            entity = AudioEntity::class,
            parentColumns = ["id"],
            childColumns = ["audioId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = MediaSourceEntity::class,
            parentColumns = ["id"],
            childColumns = ["sourceId"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [Index(value = ["audioId", "localPath"], unique = true), Index("sourceId")],
)
data class AudioLocationEntity(
    @PrimaryKey val id: String,
    val audioId: String,
    val localPath: String?,
    val webDavUrl: String?,
    val sourceId: String?,
    val isAvailable: Boolean,
    val createdAt: Long,
)

@Entity(tableName = "tag")
data class TagEntity(
    @PrimaryKey val id: String,
    val name: String,
    val createdAt: Long,
)

@Entity(
    tableName = "audio_tag",
    foreignKeys = [
        ForeignKey(
            entity = AudioEntity::class,
            parentColumns = ["id"],
            childColumns = ["audioId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = TagEntity::class,
            parentColumns = ["id"],
            childColumns = ["tagId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["audioId", "tagId"], unique = true), Index("tagId")],
)
data class AudioTagEntity(
    @PrimaryKey val id: String,
    val audioId: String,
    val tagId: String,
    val createdAt: Long,
)

@Entity(tableName = "playlist")
data class PlaylistEntity(
    @PrimaryKey val id: String,
    val name: String,
    val createdAt: Long,
)

@Entity(
    tableName = "playlist_entry",
    foreignKeys = [
        ForeignKey(
            entity = PlaylistEntity::class,
            parentColumns = ["id"],
            childColumns = ["playlistId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = AudioEntity::class,
            parentColumns = ["id"],
            childColumns = ["audioId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["playlistId", "position"], unique = true), Index("audioId")],
)
data class PlaylistEntryEntity(
    @PrimaryKey val id: String,
    val playlistId: String,
    val audioId: String,
    val position: Int,
    val createdAt: Long,
)

@Entity(
    tableName = "playback_progress",
    foreignKeys = [
        ForeignKey(
            entity = AudioLocationEntity::class,
            parentColumns = ["id"],
            childColumns = ["audioLocationId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class PlaybackProgressEntity(
    @PrimaryKey val audioLocationId: String,
    val positionMs: Long,
    val updatedAt: Long,
)

@Entity(
    tableName = "cover",
    foreignKeys = [
        ForeignKey(
            entity = AudioEntity::class,
            parentColumns = ["id"],
            childColumns = ["audioId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("audioId")],
)
data class CoverEntity(
    @PrimaryKey val id: String,
    val audioId: String,
    val kind: String,
    val path: String,
    val framePositionMs: Long?,
    val isSelected: Boolean,
    val createdAt: Long,
)

@Entity(tableName = "import_job")
data class ImportJobEntity(
    @PrimaryKey val id: String,
    val displayName: String,
    val stage: String,
    val progress: Double,
    val candidateFramePositions: String,
    val createdAt: Long,
)

@Entity(tableName = "sleep_settings")
data class SleepSettingsEntity(
    @PrimaryKey val id: String,
    val defaultSleepMinutes: Int?,
    val updatedAt: Long,
)

@Entity(tableName = "theme_definition")
data class ThemeDefinitionEntity(
    @PrimaryKey val id: String,
    val name: String,
    val material: String,
    val base: String,
    val accent: String,
    val homeWallpaperPath: String?,
    val playerWallpaperPath: String?,
    val playerSkin: String,
    val createdAt: Long,
)

@Entity(tableName = "media_source")
data class MediaSourceEntity(
    @PrimaryKey val id: String,
    val name: String,
    val credentialRef: String?,
    val createdAt: Long,
)

@Entity(
    tableName = "player_state",
    foreignKeys = [
        ForeignKey(
            entity = AudioEntity::class,
            parentColumns = ["id"],
            childColumns = ["audioId"],
            onDelete = ForeignKey.SET_NULL,
        ),
        ForeignKey(
            entity = AudioLocationEntity::class,
            parentColumns = ["id"],
            childColumns = ["locationId"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [Index("audioId"), Index("locationId")],
)
data class PlayerStateEntity(
    @PrimaryKey val singleton: Int,
    val audioId: String?,
    val locationId: String? = null,
)

@Entity(
    tableName = "play_queue",
    foreignKeys = [
        ForeignKey(
            entity = AudioEntity::class,
            parentColumns = ["id"],
            childColumns = ["audioId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["audioId"], unique = true)],
)
data class PlayQueueEntity(
    @PrimaryKey val position: Int,
    val audioId: String,
)
