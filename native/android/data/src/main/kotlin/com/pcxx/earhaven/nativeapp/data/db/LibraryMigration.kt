package com.pcxx.earhaven.nativeapp.data.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.util.UUID

internal val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE playback_progress RENAME TO legacy_playback_progress")
        db.execSQL("ALTER TABLE player_state RENAME TO legacy_player_state")
        db.execSQL("ALTER TABLE play_queue RENAME TO legacy_play_queue")
        db.execSQL("ALTER TABLE audio RENAME TO legacy_audio")

        createRoomTables(db)
        createLegacyIdMap(db)
        val missingCurrentAudio = db.query("""
            SELECT 1 FROM legacy_player_state AS old
            LEFT JOIN migration_audio_ids AS ids ON ids.legacyId = old.audio_id
            WHERE old.audio_id IS NOT NULL AND ids.audioId IS NULL LIMIT 1
        """.trimIndent()).use { it.moveToFirst() }
        check(!missingCurrentAudio) { "Legacy player state references missing audio" }
        db.execSQL("""
            INSERT INTO audio (id, title, artist, durationMs, origin, dedupeKey, coverMode, creatorId, createdAt)
            SELECT ids.audioId, old.title, old.artist, old.duration_ms, 'local_audio', old.id, 'auto', NULL, old.imported_at
            FROM legacy_audio AS old JOIN migration_audio_ids AS ids ON ids.legacyId = old.id
        """.trimIndent())
        db.execSQL("""
            INSERT INTO audio_location (id, audioId, localPath, webDavUrl, sourceId, isAvailable, createdAt)
            SELECT ids.locationId, ids.audioId, old.id, NULL, NULL, 1, old.imported_at
            FROM legacy_audio AS old JOIN migration_audio_ids AS ids ON ids.legacyId = old.id
        """.trimIndent())
        db.execSQL("""
            INSERT INTO cover (id, audioId, kind, path, framePositionMs, isSelected, createdAt)
            SELECT ids.coverId, ids.audioId, 'auto', old.artwork_name, NULL, 1, old.imported_at
            FROM legacy_audio AS old JOIN migration_audio_ids AS ids ON ids.legacyId = old.id
            WHERE old.artwork_name IS NOT NULL
        """.trimIndent())
        db.execSQL("""
            INSERT INTO playback_progress (audioLocationId, positionMs, updatedAt)
            SELECT ids.locationId, old.position_ms, old.updated_at
            FROM legacy_playback_progress AS old LEFT JOIN migration_audio_ids AS ids ON ids.legacyId = old.audio_id
        """.trimIndent())
        db.execSQL("""
            INSERT INTO player_state (singleton, audioId)
            SELECT old.singleton, ids.audioId
            FROM legacy_player_state AS old LEFT JOIN migration_audio_ids AS ids ON ids.legacyId = old.audio_id
        """.trimIndent())
        db.execSQL("""
            INSERT INTO play_queue (position, audioId)
            SELECT old.position, ids.audioId
            FROM legacy_play_queue AS old LEFT JOIN migration_audio_ids AS ids ON ids.legacyId = old.audio_id
        """.trimIndent())

        db.execSQL("DROP TABLE legacy_playback_progress")
        db.execSQL("DROP TABLE legacy_player_state")
        db.execSQL("DROP TABLE legacy_play_queue")
        db.execSQL("DROP TABLE legacy_audio")
        db.execSQL("DROP TABLE temp.migration_audio_ids")
    }
}

internal val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE player_state ADD COLUMN locationId TEXT REFERENCES audio_location(id) ON DELETE SET NULL")
        db.execSQL("CREATE INDEX index_player_state_locationId ON player_state(locationId)")
        db.execSQL("""
            UPDATE player_state SET locationId = (
                SELECT id FROM audio_location
                WHERE audioId = player_state.audioId AND localPath IS NOT NULL
                ORDER BY isAvailable DESC, createdAt, id LIMIT 1
            )
        """.trimIndent())
    }
}

private fun createLegacyIdMap(db: SupportSQLiteDatabase) {
    db.execSQL("""
        CREATE TEMP TABLE migration_audio_ids (
            legacyId TEXT NOT NULL PRIMARY KEY,
            audioId TEXT NOT NULL,
            locationId TEXT NOT NULL,
            coverId TEXT
        )
    """.trimIndent())
    val insertSql = "INSERT INTO migration_audio_ids (legacyId, audioId, locationId, coverId) VALUES (?, ?, ?, ?)"
    db.compileStatement(insertSql).use { insert ->
        db.query("SELECT id, artwork_name FROM legacy_audio").use { cursor ->
            while (cursor.moveToNext()) {
                insert.bindString(1, cursor.getString(0))
                insert.bindString(2, UUID.randomUUID().toString())
                insert.bindString(3, UUID.randomUUID().toString())
                if (cursor.isNull(1)) {
                    insert.bindNull(4)
                } else {
                    insert.bindString(4, UUID.randomUUID().toString())
                }
                insert.executeInsert()
            }
        }
    }
}

private fun createRoomTables(db: SupportSQLiteDatabase) {
    db.execSQL("""
        CREATE TABLE creator (
            id TEXT NOT NULL PRIMARY KEY,
            name TEXT NOT NULL,
            createdAt INTEGER NOT NULL
        )
    """.trimIndent())
    db.execSQL("""
        CREATE TABLE audio (
            id TEXT NOT NULL PRIMARY KEY,
            title TEXT NOT NULL,
            artist TEXT NOT NULL,
            durationMs INTEGER NOT NULL,
            origin TEXT NOT NULL,
            dedupeKey TEXT,
            coverMode TEXT NOT NULL,
            creatorId TEXT REFERENCES creator(id) ON DELETE SET NULL,
            createdAt INTEGER NOT NULL
        )
    """.trimIndent())
    db.execSQL("CREATE UNIQUE INDEX index_audio_dedupeKey ON audio(dedupeKey)")
    db.execSQL("CREATE INDEX index_audio_creatorId ON audio(creatorId)")
    db.execSQL("""
        CREATE TABLE media_source (
            id TEXT NOT NULL PRIMARY KEY,
            name TEXT NOT NULL,
            credentialRef TEXT,
            createdAt INTEGER NOT NULL
        )
    """.trimIndent())
    db.execSQL("""
        CREATE TABLE audio_location (
            id TEXT NOT NULL PRIMARY KEY,
            audioId TEXT NOT NULL REFERENCES audio(id) ON DELETE CASCADE,
            localPath TEXT,
            webDavUrl TEXT,
            sourceId TEXT REFERENCES media_source(id) ON DELETE RESTRICT,
            isAvailable INTEGER NOT NULL,
            createdAt INTEGER NOT NULL
        )
    """.trimIndent())
    db.execSQL("CREATE UNIQUE INDEX index_audio_location_audioId_localPath ON audio_location(audioId, localPath)")
    db.execSQL("CREATE INDEX index_audio_location_sourceId ON audio_location(sourceId)")
    db.execSQL("""
        CREATE TABLE tag (
            id TEXT NOT NULL PRIMARY KEY,
            name TEXT NOT NULL,
            createdAt INTEGER NOT NULL
        )
    """.trimIndent())
    db.execSQL("""
        CREATE TABLE audio_tag (
            id TEXT NOT NULL PRIMARY KEY,
            audioId TEXT NOT NULL REFERENCES audio(id) ON DELETE CASCADE,
            tagId TEXT NOT NULL REFERENCES tag(id) ON DELETE CASCADE,
            createdAt INTEGER NOT NULL
        )
    """.trimIndent())
    db.execSQL("CREATE UNIQUE INDEX index_audio_tag_audioId_tagId ON audio_tag(audioId, tagId)")
    db.execSQL("CREATE INDEX index_audio_tag_tagId ON audio_tag(tagId)")
    db.execSQL("""
        CREATE TABLE playlist (
            id TEXT NOT NULL PRIMARY KEY,
            name TEXT NOT NULL,
            createdAt INTEGER NOT NULL
        )
    """.trimIndent())
    db.execSQL("""
        CREATE TABLE playlist_entry (
            id TEXT NOT NULL PRIMARY KEY,
            playlistId TEXT NOT NULL REFERENCES playlist(id) ON DELETE CASCADE,
            audioId TEXT NOT NULL REFERENCES audio(id) ON DELETE CASCADE,
            position INTEGER NOT NULL,
            createdAt INTEGER NOT NULL
        )
    """.trimIndent())
    db.execSQL("CREATE UNIQUE INDEX index_playlist_entry_playlistId_position ON playlist_entry(playlistId, position)")
    db.execSQL("CREATE INDEX index_playlist_entry_audioId ON playlist_entry(audioId)")
    db.execSQL("""
        CREATE TABLE playback_progress (
            audioLocationId TEXT NOT NULL PRIMARY KEY REFERENCES audio_location(id) ON DELETE CASCADE,
            positionMs INTEGER NOT NULL,
            updatedAt INTEGER NOT NULL
        )
    """.trimIndent())
    db.execSQL("""
        CREATE TABLE cover (
            id TEXT NOT NULL PRIMARY KEY,
            audioId TEXT NOT NULL REFERENCES audio(id) ON DELETE CASCADE,
            kind TEXT NOT NULL,
            path TEXT NOT NULL,
            framePositionMs INTEGER,
            isSelected INTEGER NOT NULL,
            createdAt INTEGER NOT NULL
        )
    """.trimIndent())
    db.execSQL("CREATE INDEX index_cover_audioId ON cover(audioId)")
    db.execSQL("""
        CREATE TABLE import_job (
            id TEXT NOT NULL PRIMARY KEY,
            displayName TEXT NOT NULL,
            stage TEXT NOT NULL,
            progress REAL NOT NULL,
            candidateFramePositions TEXT NOT NULL,
            createdAt INTEGER NOT NULL
        )
    """.trimIndent())
    db.execSQL("""
        CREATE TABLE sleep_settings (
            id TEXT NOT NULL PRIMARY KEY,
            defaultSleepMinutes INTEGER,
            updatedAt INTEGER NOT NULL
        )
    """.trimIndent())
    db.execSQL("""
        CREATE TABLE theme_definition (
            id TEXT NOT NULL PRIMARY KEY,
            name TEXT NOT NULL,
            material TEXT NOT NULL,
            base TEXT NOT NULL,
            accent TEXT NOT NULL,
            homeWallpaperPath TEXT,
            playerWallpaperPath TEXT,
            playerSkin TEXT NOT NULL,
            createdAt INTEGER NOT NULL
        )
    """.trimIndent())
    db.execSQL("""
        CREATE TABLE player_state (
            singleton INTEGER NOT NULL PRIMARY KEY,
            audioId TEXT REFERENCES audio(id) ON DELETE SET NULL
        )
    """.trimIndent())
    db.execSQL("CREATE INDEX index_player_state_audioId ON player_state(audioId)")
    db.execSQL("""
        CREATE TABLE play_queue (
            position INTEGER NOT NULL PRIMARY KEY,
            audioId TEXT NOT NULL REFERENCES audio(id) ON DELETE CASCADE
        )
    """.trimIndent())
    db.execSQL("CREATE UNIQUE INDEX index_play_queue_audioId ON play_queue(audioId)")
}
