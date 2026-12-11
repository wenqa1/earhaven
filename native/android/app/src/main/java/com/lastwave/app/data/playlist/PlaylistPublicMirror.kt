package com.lastwave.app.data.playlist

import android.util.Log
import com.lastwave.app.data.generate.StoredTrack
import com.lastwave.app.data.local.db.SavedPlaylistDao
import com.lastwave.app.data.local.db.SavedPlaylistEntity
import com.lastwave.app.util.FileExportHelper
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton

private const val MIRROR_TYPE = "earhaven-playlists"
private const val LEGACY_MIRROR_TYPE = "lastwave-playlists"
private const val MIRROR_SCHEMA = 4
private const val TAG = "PlaylistPublicMirror"

@Serializable
data class PlaylistMirrorEntry(
    val id: Long,
    val title: String,
    val subtitle: String,
    val mode: String,
    val tracks: List<StoredTrack>,
    val createdAtMillis: Long,
    val discoverSignature: String? = null,
    val customCoverUri: String? = null,
    val isPinned: Boolean = false,
)

@Serializable
data class PlaylistMirrorFile(
    val type: String = MIRROR_TYPE,
    val schemaVersion: Int = MIRROR_SCHEMA,
    val updatedAtMillis: Long,
    /**
     * HMAC-SHA256 of the rest of this file, keyed by a private per-install
     * secret. Snapshots without a valid signature are not auto-restored.
     */
    val installSignature: String? = null,
    val playlists: List<PlaylistMirrorEntry>,
)

/** Public Downloads/EarHaven JSON mirror. Room remains the fast runtime
 * source; this file is the uninstall and destructive-migration recovery. */
@Singleton
class PlaylistPublicMirror @Inject constructor(
    private val dao: SavedPlaylistDao,
    private val fileExportHelper: FileExportHelper,
) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }
    private val mutex = Mutex()

    fun playlistCount(content: String): Int? = decode(content)?.playlists?.size

    suspend fun restoreIfDatabaseEmpty(): Int = mutex.withLock {
        val local = dao.getAll()
        if (local.isNotEmpty()) {
            return@withLock 0
        }

        val recovery = fileExportHelper.readPlaylistRecoverySnapshot(
            ::decode,
            PlaylistMirrorFile::updatedAtMillis,
            ::isFromThisInstall,
        )
        recovery.exceptionOrNull()?.let { Log.w(TAG, "Playlist JSON recovery failed", it) }
        val mirror = recovery.getOrNull() ?: return@withLock 0

        dao.upsertAll(mirror.playlists.map { it.toEntity() })
        mirror.playlists.size
    }

    /** Retire recovery data before clearing Room, while startup recovery is locked out. */
    internal suspend fun clearLibrary() = mutex.withLock {
        writeLocked(emptyList()).getOrThrow()
        dao.clear()
    }

    suspend fun writeFromDatabase(): Result<Unit> = mutex.withLock {
        writeLocked(dao.getAll())
    }

    suspend fun importAndMerge(content: String): Result<Int> = mutex.withLock {
        val mirror = decode(content)
            ?: return@withLock Result.failure(IllegalArgumentException("Invalid EarHaven playlist JSON"))
        try {
            dao.upsertAll(mirror.playlists.map { it.toEntity() })
            writeLocked(dao.getAll()).onFailure { error ->
                Log.e(TAG, "Imported playlists but couldn't refresh public JSON", error)
            }
            Result.success(mirror.playlists.size)
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    private fun decode(content: String): PlaylistMirrorFile? = try {
        json.decodeFromString<PlaylistMirrorFile>(content)
            .takeIf { (it.type == MIRROR_TYPE || it.type == LEGACY_MIRROR_TYPE) && it.schemaVersion <= MIRROR_SCHEMA }
    } catch (e: Exception) {
        null
    }

    /**
     * Automatic recovery only trusts a public snapshot this install wrote.
     * The signature covers the whole file except itself, so copying it over
     * edited playlists or timestamps does not pass. The explicit import path
     * keeps accepting snapshots from other installs.
     */
    private fun isFromThisInstall(file: PlaylistMirrorFile): Boolean {
        val signature = file.installSignature ?: return false
        val expected = try {
            playlistMirrorSignature(
                fileExportHelper.playlistMirrorSigningSecret(),
                json.encodeToString(file.copy(installSignature = null)),
            )
        } catch (e: Exception) {
            Log.w(TAG, "Playlist snapshot signature check failed", e)
            return false
        }
        return MessageDigest.isEqual(
            expected.toByteArray(Charsets.UTF_8),
            signature.toByteArray(Charsets.UTF_8),
        )
    }

    internal suspend fun snapshotForExport(): String = encodeMirror(dao.getAll())

    /** User-initiated only (Export backup): also copies the library to Downloads. */
    internal suspend fun exportToDownloads(content: String): Result<Unit> =
        fileExportHelper.writePublicPlaylistMirrorToDownloads(content)

    private suspend fun writeLocked(entities: List<SavedPlaylistEntity>): Result<Unit> =
        fileExportHelper.writePublicPlaylistMirror(encodeMirror(entities))

    private fun encodeMirror(entities: List<SavedPlaylistEntity>): String {
        val unsigned = PlaylistMirrorFile(
            updatedAtMillis = System.currentTimeMillis(),
            playlists = entities.map { entity ->
                PlaylistMirrorEntry(
                    id = entity.id,
                    title = entity.title,
                    subtitle = entity.subtitle,
                    mode = entity.mode,
                    tracks = runCatching {
                        json.decodeFromString<List<StoredTrack>>(entity.tracksJson)
                    }.getOrDefault(emptyList()),
                    createdAtMillis = entity.createdAtMillis,
                    discoverSignature = entity.discoverSignature,
                    customCoverUri = entity.customCoverUri,
                    isPinned = entity.isPinned,
                )
            },
        )
        val signature = playlistMirrorSignature(
            fileExportHelper.playlistMirrorSigningSecret(),
            json.encodeToString(unsigned),
        )
        return json.encodeToString(unsigned.copy(installSignature = signature))
    }

    private fun PlaylistMirrorEntry.toEntity() = SavedPlaylistEntity(
        id = id,
        title = title,
        subtitle = subtitle,
        mode = mode,
        tracksJson = json.encodeToString(tracks),
        createdAtMillis = createdAtMillis,
        discoverSignature = discoverSignature,
        customCoverUri = customCoverUri,
        isPinned = isPinned,
    )
}

/**
 * HMAC-SHA256 of [payload] with the install's playlist signing secret, as
 * lowercase hex. The secret never goes into the public snapshot.
 */
internal fun playlistMirrorSignature(secret: String, payload: String): String {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
    return mac.doFinal(payload.toByteArray(Charsets.UTF_8)).joinToString("") { byte ->
        "%02x".format(java.util.Locale.ROOT, byte.toInt() and 0xFF)
    }
}
