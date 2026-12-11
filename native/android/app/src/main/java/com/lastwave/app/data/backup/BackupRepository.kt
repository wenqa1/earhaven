package com.lastwave.app.data.backup

import androidx.datastore.core.DataStore
import android.content.Context
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.lastwave.app.data.autoeq.autoEqDataStore
import com.lastwave.app.data.generate.StoredTrack
import com.lastwave.app.data.generate.toGenerated
import com.lastwave.app.playback.automix.api.autoMixDataStore
import com.lastwave.app.data.local.db.SavedPlaylistDao
import com.lastwave.app.data.local.db.SavedPlaylistEntity
import com.lastwave.app.data.local.db.RecommendationExclusionDao
import com.lastwave.app.data.local.db.RecommendationExclusionEntity
import com.lastwave.app.data.local.readSafely
import com.lastwave.app.data.localmusic.LocalOfflineRepository
import com.lastwave.app.data.localmusic.pendingTrackCount
import com.lastwave.app.data.playlist.LOCAL_SONGS_MODE
import com.lastwave.app.data.playlist.PlaylistPublicMirror
import com.lastwave.app.data.playlist.PlaylistRepository
import com.lastwave.app.data.scrobbler.ExtraService
import com.lastwave.app.playback.loudnessDataStore
import com.lastwave.app.playback.usb.internalDirectDataStore
import com.lastwave.app.playback.usb.usbExclusiveDataStore
import com.lastwave.app.util.FileExportHelper
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

private const val SCHEMA_VERSION = 11
private const val BACKUP_TYPE = "earhaven-backup"
private const val LEGACY_BACKUP_TYPE = "lastwave-backup"

/**
 * Preference keys whose on-disk type is Long. Backup schema <= 7 incorrectly
 * narrowed every Long to Int and restored it with an Int key. Preferences keys
 * are name-based, so reading one of those values through a Long key then throws
 * ClassCastException. Keep the names here both to repair old backups and to
 * normalise already-damaged preferences when they are backed up again.
 */
private val LONG_PREFERENCE_NAMES = setOf(
    "ytm_connected_at",
    "ytm_last_sync_at",
)

@Serializable
data class BackupPrefsSnapshot(
    val strings: Map<String, String> = emptyMap(),
    val booleans: Map<String, Boolean> = emptyMap(),
    val integers: Map<String, Int> = emptyMap(),
    val longs: Map<String, Long> = emptyMap(),
    val floats: Map<String, Float> = emptyMap(),
    val stringSets: Map<String, Set<String>> = emptyMap(),
)

@Serializable
data class BackupPlaylistSnapshot(
    val id: Long,
    val title: String,
    val subtitle: String,
    val mode: String,
    val tracksJson: String,
    val createdAtMillis: Long,
    val discoverSignature: String? = null,
    val customCoverUri: String? = null,
    val isPinned: Boolean = false,
)

/** Explicit recommendation exclusions were added to backup schema v7. */
@Serializable
data class BackupRecommendationExclusionSnapshot(
    val trackKey: String,
    val excludedAtMillis: Long,
    val trackName: String = "",
    val artistName: String = "",
)

@Serializable
internal data class BackupFile(
    val type: String = BACKUP_TYPE,
    val schemaVersion: Int = SCHEMA_VERSION,
    val createdAt: Long,
    val appVersion: String,
    val prefs: BackupPrefsSnapshot,
    val playlists: List<BackupPlaylistSnapshot>,
    val recommendationExclusions: List<BackupRecommendationExclusionSnapshot> = emptyList(),
    /** Separate DataStore files (EQ, loudness, automix, USB), added in schema v9. */
    val extraStores: Map<String, BackupPrefsSnapshot> = emptyMap(),
    /** Older backups omit this field and leave the receiving offline library intact. */
    val localOffline: LocalOfflineRepository.BackupSnapshot? = null,
) {
    val playlistCount: Int get() = playlists.size + (localOffline?.library?.playlists?.size ?: 0)
    val hasSupportedType: Boolean get() = type == BACKUP_TYPE || type == LEGACY_BACKUP_TYPE
}

sealed interface RestoreResult {
    data class Success(val playlistCount: Int, val exclusionCount: Int, val pendingTrackCount: Int = 0) : RestoreResult
    data object UnsupportedSchema : RestoreResult
    data object InvalidFile : RestoreResult
    data class Failed(val message: String) : RestoreResult
}

sealed interface BackupCheck {
    data class Valid(val playlistCount: Int) : BackupCheck
    data object UnsupportedSchema : BackupCheck
    data object Invalid : BackupCheck
}

internal class PreparedBackup(
    val content: String,
    val trackLabelsWithoutFingerprints: List<String?>,
)

/**
 * Faithful port of settings.js's Backup & Restore (§8.6): serializes the
 * portable DataStore prefs, saved playlists, and explicit
 * recommendation exclusions into one JSON file, and restores them with a
 * pre-restore snapshot so any failure mid-apply rolls back automatically
 * rather than leaving a half-restored state.
 *
 * Older backups remain compatible; their former automatic history is
 * intentionally ignored and never converted into explicit dislikes.
 */
@Singleton
class BackupRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dataStore: DataStore<Preferences>,
    private val playlistDao: SavedPlaylistDao,
    private val playlistRepository: PlaylistRepository,
    private val recommendationExclusionDao: RecommendationExclusionDao,
    private val playlistPublicMirror: PlaylistPublicMirror,
    private val localOfflineRepository: LocalOfflineRepository,
) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }
    private val mutex = Mutex()

    suspend fun checkBackup(content: String): BackupCheck = withContext(Dispatchers.IO) {
        val backup = runCatching { json.decodeFromString<BackupFile>(content) }.getOrNull()
            ?: return@withContext BackupCheck.Invalid
        when {
            !backup.hasSupportedType -> BackupCheck.Invalid
            backup.schemaVersion > SCHEMA_VERSION -> BackupCheck.UnsupportedSchema
            else -> BackupCheck.Valid(backup.playlistCount)
        }
    }

    internal suspend fun buildBackup(appVersionName: String): PreparedBackup = withContext(Dispatchers.IO) {
        mutex.withLock { buildSnapshot(appVersionName) }
    }

    private suspend fun buildSnapshot(appVersionName: String): PreparedBackup {
        val prefsSnapshot = dataStore.data.first().toSnapshot()
        val extraStores = extraStores().mapValues { (_, store) -> store.data.first().toSnapshot() }
        val allPlaylists = playlistDao.getAll()
        val localTracks = localIndex(allPlaylists)
        val playlists = allPlaylists.filterNot { it.mode == LOCAL_SONGS_MODE }.map {
            BackupPlaylistSnapshot(
                id = it.id,
                title = it.title,
                subtitle = it.subtitle,
                mode = it.mode,
                tracksJson = it.tracksJson,
                createdAtMillis = it.createdAtMillis,
                discoverSignature = it.discoverSignature,
                customCoverUri = it.customCoverUri,
                isPinned = it.isPinned,
            )
        }
        val exclusions = recommendationExclusionDao.getAll().map {
            BackupRecommendationExclusionSnapshot(
                trackKey = it.trackKey,
                excludedAtMillis = it.excludedAtMillis,
                trackName = it.trackName,
                artistName = it.artistName,
            )
        }
        val localOffline = localOfflineRepository.backupSnapshot(localTracks)
        val backup = BackupFile(
            createdAt = System.currentTimeMillis(),
            appVersion = appVersionName,
            prefs = prefsSnapshot,
            playlists = playlists,
            recommendationExclusions = exclusions,
            extraStores = extraStores,
            localOffline = localOffline,
        )
        val content = json.encodeToString(backup)
        if (content.length > FileExportHelper.MAX_RESTORE_TEXT_CHARS) throw IOException("备份超过可恢复的大小限制")
        return PreparedBackup(content, localOffline.trackLabelsWithoutFingerprints())
    }

    suspend fun restore(
        content: String,
        preserveSignedInSession: Boolean = false,
    ): RestoreResult = withContext(Dispatchers.IO) {
        try {
            playlistRepository.withTrackReferenceLease {
                mutex.withLock { restoreLocked(content, preserveSignedInSession) }
            }
        } catch (error: IOException) {
            RestoreResult.Failed(error.message ?: "Restore failed")
        }
    }

    private suspend fun restoreLocked(content: String, preserveSignedInSession: Boolean): RestoreResult {
        val backup = try {
            json.decodeFromString<BackupFile>(content)
        } catch (e: Exception) {
            return RestoreResult.InvalidFile
        }
        if (!backup.hasSupportedType) return RestoreResult.InvalidFile
        if (backup.schemaVersion > SCHEMA_VERSION) return RestoreResult.UnsupportedSchema

        val currentPrefs: Preferences
        val previousStores: Map<String, BackupPrefsSnapshot>
        val previousPlaylists: List<SavedPlaylistEntity>
        val previousExclusions: List<RecommendationExclusionEntity>
        val storedPlaylists = backup.playlists.filterNot { backup.localOffline != null && it.mode == LOCAL_SONGS_MODE }
        val targetLocal: List<SavedPlaylistEntity>
        val preparedOffline: LocalOfflineRepository.BackupSnapshot?
        try {
            currentPrefs = dataStore.data.first()
            previousStores = extraStores().mapValues { (_, store) -> store.data.first().toSnapshot() }
            previousPlaylists = playlistDao.getAll()
            previousExclusions = recommendationExclusionDao.getAll()
            targetLocal = if (backup.localOffline == null) emptyList() else previousPlaylists.filter { local ->
                local.mode == LOCAL_SONGS_MODE && storedPlaylists.none { it.id == local.id }
            }
            preparedOffline = backup.localOffline?.let { localOfflineRepository.prepareBackupRestore(it, localIndex(targetLocal)) }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            return RestoreResult.Failed(error.message ?: "Could not read current settings")
        }
        val preservedAuthStrings = if (preserveSignedInSession) {
            AUTH_PREFERENCE_NAMES.mapNotNull { name ->
                currentPrefs.readSafely(stringPreferencesKey(name))?.let { value -> name to value }
            }.toMap()
        } else {
            emptyMap()
        }

        // Once applied, complete the restore or roll back before allowing cancellation.
        return withContext(NonCancellable) {
            try {
                dataStore.edit { mutablePrefs ->
                    val deviceLanguage = mutablePrefs.readSafely(APP_LANGUAGE_PREFERENCE)
                    mutablePrefs.clear()
                    mutablePrefs.applySnapshot(backup.prefs)
                    mutablePrefs.restoreDeviceLanguage(deviceLanguage)
                    if (preserveSignedInSession) {
                        preservedAuthStrings.forEach { (name, value) ->
                            mutablePrefs[stringPreferencesKey(name)] = value
                        }
                        mutablePrefs[booleanPreferencesKey(GUEST_MODE_PREFERENCE)] = false
                    }
                }
                restoreExtraStores(backup.extraStores)
                playlistDao.replaceAll(targetLocal + storedPlaylists.map { p ->
                    SavedPlaylistEntity(
                        id = p.id,
                        title = p.title,
                        subtitle = p.subtitle,
                        mode = p.mode,
                        tracksJson = p.tracksJson,
                        createdAtMillis = p.createdAtMillis,
                        discoverSignature = p.discoverSignature,
                        customCoverUri = p.customCoverUri,
                        isPinned = p.isPinned,
                    )
                })
                if (backup.schemaVersion >= 7) {
                    recommendationExclusionDao.clear()
                    recommendationExclusionDao.upsertAll(
                        backup.recommendationExclusions.map {
                            RecommendationExclusionEntity(
                                trackKey = it.trackKey,
                                excludedAtMillis = it.excludedAtMillis,
                                trackName = it.trackName,
                                artistName = it.artistName,
                            )
                        },
                    )
                }
                playlistPublicMirror.writeFromDatabase().getOrThrow()
                preparedOffline?.let { localOfflineRepository.installPreparedBackup(it) }
                RestoreResult.Success(
                    backup.playlistCount,
                    backup.recommendationExclusions.size,
                    preparedOffline?.library?.pendingTrackCount() ?: 0,
                )
            } catch (error: Exception) {
                try {
                    dataStore.updateData { latest ->
                        currentPrefs.toMutablePreferences().apply {
                            restoreDeviceLanguage(latest.readSafely(APP_LANGUAGE_PREFERENCE))
                        }
                    }
                    restoreExtraStores(previousStores)
                    playlistDao.replaceAll(previousPlaylists)
                    recommendationExclusionDao.clear()
                    recommendationExclusionDao.upsertAll(previousExclusions)
                    playlistPublicMirror.writeFromDatabase().getOrThrow()
                } catch (_: Exception) {
                    return@withContext RestoreResult.Failed("Restore and rollback failed")
                }
                RestoreResult.Failed(error.message ?: "Restore failed")
            }
        }
    }

    private fun localIndex(playlists: List<SavedPlaylistEntity>) = playlists
        .filter { it.mode == LOCAL_SONGS_MODE }
        .flatMap { playlist ->
            json.decodeFromString<List<StoredTrack>>(playlist.tracksJson).map(StoredTrack::toGenerated)
        }

    private fun extraStores(): Map<String, DataStore<Preferences>> = mapOf(
        "autoeq_prefs" to context.autoEqDataStore,
        "loudness_prefs" to context.loudnessDataStore,
        "automix_prefs" to context.autoMixDataStore,
        "internal_direct_prefs" to context.internalDirectDataStore,
        "usb_exclusive_prefs" to context.usbExclusiveDataStore,
    )

    private suspend fun restoreExtraStores(snapshots: Map<String, BackupPrefsSnapshot>) {
        val stores = extraStores()
        snapshots.forEach { (name, snapshot) ->
            stores[name]?.edit { it.clear(); it.applySnapshot(snapshot) }
        }
    }

    private fun Preferences.toSnapshot(): BackupPrefsSnapshot {
        val strings = mutableMapOf<String, String>()
        val booleans = mutableMapOf<String, Boolean>()
        val integers = mutableMapOf<String, Int>()
        val longs = mutableMapOf<String, Long>()
        val floats = mutableMapOf<String, Float>()
        val stringSets = mutableMapOf<String, Set<String>>()
        for (entry in asMap()) {
            val key = entry.key.name
            if (key == APP_LANGUAGE_PREFERENCE.name) continue
            // Exported files leave the device through a document picker and
            // cloud drives; login and scrobble credentials stay behind.
            if (key in CREDENTIAL_PREFERENCE_NAMES) continue
            when (val value = entry.value) {
                is String -> strings[key] = value
                is Boolean -> booleans[key] = value
                // A timestamp found as Int has already been truncated by the
                // old schema and cannot be reconstructed; reset it safely.
                is Int -> if (key in LONG_PREFERENCE_NAMES) longs[key] = 0L else integers[key] = value
                is Long -> longs[key] = value
                // Float prefs (lyrics scale, app volume, loudness preamp) were silently dropped before v9.
                is Float -> floats[key] = value
                is Set<*> -> stringSets[key] = value.mapNotNull { it as? String }.toSet()
                else -> Unit
            }
        }
        return BackupPrefsSnapshot(strings, booleans, integers, longs, floats, stringSets)
    }

    private fun MutablePreferences.applySnapshot(snapshot: BackupPrefsSnapshot) {
        snapshot.strings.forEach { (k, v) ->
            // Backups made before credentials were stripped may still carry
            // them. Ignore those keys instead of failing the restore; the
            // user reconnects those accounts on this device.
            if (k in CREDENTIAL_PREFERENCE_NAMES) return@forEach
            this[stringPreferencesKey(k)] = v
        }
        snapshot.booleans.forEach { (k, v) -> this[booleanPreferencesKey(k)] = v }
        // Repair v7-and-older backups that wrote Long preferences into the integer bucket.
        snapshot.integers.forEach { (k, v) ->
            if (k in LONG_PREFERENCE_NAMES) this[longPreferencesKey(k)] = 0L else this[intPreferencesKey(k)] = v
        }
        snapshot.longs.forEach { (k, v) -> this[longPreferencesKey(k)] = v }
        snapshot.floats.forEach { (k, v) -> this[floatPreferencesKey(k)] = v }
        snapshot.stringSets.forEach { (k, v) -> this[stringSetPreferencesKey(k)] = v }
    }

    private fun MutablePreferences.restoreDeviceLanguage(language: String?) {
        if (language == null) remove(APP_LANGUAGE_PREFERENCE)
        else this[APP_LANGUAGE_PREFERENCE] = language
    }

    private companion object {
        val APP_LANGUAGE_PREFERENCE = stringPreferencesKey("lw_app_language")
        const val GUEST_MODE_PREFERENCE = "lw_guest_mode"
        val AUTH_PREFERENCE_NAMES = listOf(
            "lw_apikey",
            "lw_apisecret",
            "lw_sessionkey",
            "lw_username",
        )

        /** ListenBrainz / Libre.fm connection settings, from [ExtraService]. */
        val SCROBBLER_PREFERENCE_NAMES = ExtraService.values().flatMap {
            listOf(it.credentialKey.name, it.userKey.name, it.serverKey.name)
        }

        /** Keys never written to a backup and ignored when an older one has them. */
        val CREDENTIAL_PREFERENCE_NAMES: Set<String> = (AUTH_PREFERENCE_NAMES + SCROBBLER_PREFERENCE_NAMES).toSet()
    }
}
