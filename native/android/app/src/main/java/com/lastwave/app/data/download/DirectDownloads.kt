package com.lastwave.app.data.download

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.lastwave.app.R
import com.lastwave.app.data.videoimport.selectVideoAudioTrack
import com.lastwave.app.util.AppLocaleManager
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal enum class DirectDownloadStatus { QUEUED, RUNNING, WAITING, COMPLETE, FAILED, CANCELLED }

internal enum class DirectMediaKind { AUDIO, VIDEO }

internal data class DirectDownloadMedia(
    val kind: DirectMediaKind,
    val mime: String,
    val extension: String,
    val canImportVideo: Boolean = false,
    val canConvertToMp3: Boolean = false,
)

internal data class DirectDownloadTask(
    val id: String,
    val title: String,
    val host: String,
    val status: DirectDownloadStatus,
    val bytes: Long = 0,
    val totalBytes: Long = 0,
    val media: DirectDownloadMedia? = null,
    val error: Int? = null,
    val imported: Boolean = false,
    val importKey: String = id,
) {
    val active: Boolean get() = status in setOf(DirectDownloadStatus.QUEUED, DirectDownloadStatus.RUNNING, DirectDownloadStatus.WAITING)
}

internal data class DirectDownloadInput(val url: String, val filename: String) {
    companion object {
        fun parse(rawUrl: String, rawName: String): DirectDownloadInput {
            val url = rawUrl.trim().takeIf { it.length <= 8192 }?.toHttpUrlOrNull()
            require(url != null && url.scheme == "https" && url.username.isEmpty() && url.password.isEmpty())
            val name = rawName.trim().ifEmpty { url.pathSegments.lastOrNull().orEmpty() }.ifEmpty { "download" }
                .map { if (it.isISOControl() || it in "/\\:*?\"<>|") '_' else it }.joinToString("")
                .trim(' ', '.').take(120).ifEmpty { "download" }
            return DirectDownloadInput(url.newBuilder().fragment(null).build().toString(), name)
        }
    }
}

class DirectDownloadInspector @Inject constructor(@ApplicationContext private val context: Context) {
    internal fun inspect(uri: Uri): DirectDownloadMedia {
        val extractor = MediaExtractor()
        val retriever = MediaMetadataRetriever()
        try {
            extractor.setDataSource(context, uri, null)
            val formats = (0 until extractor.trackCount).map(extractor::getTrackFormat)
            val video = formats.indexOfFirst { it.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("video/") }
            val audio = formats.indexOfFirst { it.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/") }
            val track = if (video >= 0) video else audio
            if (track < 0) throw IOException("No media track")
            extractor.selectTrack(track)
            if (extractor.sampleSize <= 0) throw IOException("No media samples")
            retriever.setDataSource(context, uri)
            val kind = if (video >= 0) DirectMediaKind.VIDEO else DirectMediaKind.AUDIO
            // Container MIME matters: AAC in ADTS and AAC in MP4 must not get the same extension.
            val mime = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
                ?.lowercase(java.util.Locale.ROOT) ?: "application/octet-stream"
            val canImportVideo = video >= 0 && formats.indices.any { index ->
                if (!formats[index].getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")) return@any false
                extractor.unselectTrack(track)
                extractor.selectTrack(index)
                val hasSamples = extractor.sampleSize > 0
                extractor.unselectTrack(index)
                extractor.selectTrack(track)
                hasSamples
            }
            val canConvertToMp3 = video >= 0 && hasConvertibleAudio(uri)
            return DirectDownloadMedia(
                kind = kind,
                mime = mime,
                extension = directDownloadExtension(mime, kind),
                canImportVideo = canImportVideo,
                canConvertToMp3 = canConvertToMp3,
            )
        } finally {
            extractor.release()
            retriever.release()
        }
    }

    private fun hasConvertibleAudio(uri: Uri): Boolean {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(context, uri, null)
            selectVideoAudioTrack(extractor)
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        } finally {
            extractor.release()
        }
    }

}

internal fun directDownloadExtension(mime: String, kind: DirectMediaKind): String = when (mime) {
    "audio/mpeg", "audio/mp3" -> "mp3"
    "audio/flac", "audio/x-flac" -> "flac"
    "audio/wav", "audio/x-wav" -> "wav"
    "audio/aac", "audio/aac-adts" -> "aac"
    "audio/ogg", "application/ogg" -> "ogg"
    "audio/opus" -> "opus"
    "audio/mp4", "video/mp4" -> if (kind == DirectMediaKind.VIDEO) "mp4" else "m4a"
    "video/webm", "audio/webm" -> "webm"
    "video/x-matroska", "audio/x-matroska" -> "mkv"
    "video/3gpp", "audio/3gpp" -> "3gp"
    "audio/amr", "audio/amr-wb" -> "amr"
    else -> "media"
}

internal fun DirectDownloadTask.mediaFilename(): String {
    val extension = media?.extension ?: "media"
    val stem = title.substringBeforeLast('.', title).trim(' ', '.').ifEmpty { "download" }
    return "$stem.$extension"
}

@Serializable
private data class StoredDirectDownload(
    val id: String,
    val downloadId: Long,
    val url: String,
    val filename: String,
    val cancelled: Boolean = false,
    val imported: Boolean = false,
    val pendingAttempt: String? = null,
    val pendingSinceMs: Long = 0,
)

@Singleton
class DirectDownloadRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val inspector: DirectDownloadInspector,
) {
    private val manager get() = context.getSystemService(DownloadManager::class.java)
        ?: throw IOException("Download service unavailable")
    private val preferences get() = context.getSharedPreferences("direct_downloads", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val mutex = Mutex()
    private val inspected = mutableMapOf<Long, DirectDownloadMedia?>()
    @Volatile private var cleanupScope: CoroutineScope? = null

    internal fun startCleanup(applicationScope: CoroutineScope) {
        cleanupScope = applicationScope
        fun reconcile() {
            applicationScope.launch(Dispatchers.IO) {
                reconcileRemovals()
            }
        }
        // DownloadManager sends this from the download provider's UID. Require its
        // sender permission and reconcile our own records, independent of the broadcast ID.
        ContextCompat.registerReceiver(context, object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == DownloadManager.ACTION_DOWNLOAD_COMPLETE) reconcile()
            }
        }, IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
            "android.permission.SEND_DOWNLOAD_COMPLETED_INTENTS", null, ContextCompat.RECEIVER_EXPORTED)
        reconcile()
    }

    private suspend fun reconcileRemovals() {
        try {
            mutex.withLock { if (pendingRemovals().isNotEmpty()) entries() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Keep the removal records so the next query can try again.
        }
    }

    internal fun observeTasks() = flow {
        while (currentCoroutineContext().isActive) {
            emit(tasks())
            delay(1000)
        }
    }.flowOn(Dispatchers.IO)

    internal suspend fun tasks(): List<DirectDownloadTask> = withContext(Dispatchers.IO) {
        mutex.withLock {
            entries().asReversed().map(::readTask)
        }
    }

    internal suspend fun enqueue(rawUrl: String, rawName: String): String = withContext(Dispatchers.IO) {
        val input = DirectDownloadInput.parse(rawUrl, rawName)
        mutex.withLock {
            val current = entries()
            val matching = current.filter { it.url == input.url }
            matching.firstOrNull { readTask(it).active }?.let { return@withLock it.id }
            val pending = matching.lastOrNull { it.pendingAttempt != null }
            val entry = pending?.copy(filename = input.filename)
                ?: StoredDirectDownload(UUID.randomUUID().toString(), NO_DOWNLOAD_ID, input.url, input.filename)
            startDownload(if (pending == null) current + entry else current, entry, input)
            entry.id
        }
    }

    internal suspend fun cancel(id: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = entries()
            val entry = current.firstOrNull { it.id == id } ?: return@withLock
            if (entry.pendingAttempt == null && !readTask(entry).active) return@withLock
            saveAndRemoveDownloads(current.map {
                if (it.id == id) it.copy(cancelled = true, downloadId = NO_DOWNLOAD_ID,
                    pendingAttempt = null, pendingSinceMs = 0) else it
            }, pendingRemovals() + listOfNotNull(entry.pendingAttempt), listOf(entry.downloadId))
        }
    }

    internal suspend fun retry(id: String): String? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = entries()
            val entry = current.firstOrNull { it.id == id } ?: return@withLock null
            val status = readTask(entry).status
            if (status != DirectDownloadStatus.FAILED && status != DirectDownloadStatus.CANCELLED) return@withLock null
            // An unconfirmed registration can still appear after the task is shown as failed.
            val duplicate = current.firstOrNull {
                it.id != id && it.url == entry.url && (it.pendingAttempt != null || readTask(it).active)
            }
            if (duplicate != null) return@withLock duplicate.id
            startDownload(current, entry, DirectDownloadInput.parse(entry.url, entry.filename))
            id
        }
    }

    internal suspend fun completed(id: String): Pair<DirectDownloadTask, Uri> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val entry = entries().firstOrNull { it.id == id } ?: throw IOException("Download unavailable")
            val task = readTask(entry)
            if (task.status != DirectDownloadStatus.COMPLETE) throw IOException("Download incomplete")
            task to (manager.getUriForDownloadedFile(entry.downloadId) ?: throw IOException("Download unavailable"))
        }
    }

    internal suspend fun markImported(id: String, expectedImportKey: String? = null) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = entries()
            val updated = current.map { entry ->
                if (entry.id == id && (expectedImportKey == null || expectedImportKey == "${entry.id}-${entry.downloadId}")) {
                    entry.copy(imported = true)
                } else entry
            }
            if (updated != current) save(updated)
        }
    }

    suspend fun clearAll() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = storedEntries()
            val removals = pendingRemovals() + current.mapNotNull { it.pendingAttempt }
            save(emptyList(), removals + registeredRemovalMarkers(current.map { it.downloadId }).keys)
            inspected.clear()
            entries(allowUnavailableHistory = true)
            scheduleRemovalRetry()
        }
    }

    private fun scheduleRemovalRetry() {
        val scope = cleanupScope ?: return
        if (pendingRemovals().isEmpty()) return
        scope.launch(Dispatchers.IO) {
            delay(REMOVAL_RETRY_DELAY_MS)
            reconcileRemovals()
        }
    }

    internal suspend fun hasPendingRemovals(): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock { pendingRemovals().isNotEmpty() }
    }

    internal suspend fun remove(id: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = entries()
            val entry = current.firstOrNull { it.id == id } ?: return@withLock
            saveAndRemoveDownloads(current.filterNot { it.id == id },
                pendingRemovals() + listOfNotNull(entry.pendingAttempt), listOf(entry.downloadId))
        }
    }

    private fun entries(allowUnavailableHistory: Boolean = false): List<StoredDirectDownload> {
        val stored = storedEntries()
        val removals = pendingRemovals()
        val pendingAttempts = removals.filterNot { it.startsWith(REMOVAL_ID_PREFIX) }
        val remainingRemovals = removeRegisteredDownloads(stored, removals, registeredRemovalIds(removals))
        val pending = pendingAttempts.toSet() + stored.mapNotNull { it.pendingAttempt }
        if (pending.isEmpty()) return stored

        val found = try {
            findPendingDownloads(pending)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (!allowUnavailableHistory) throw error
            return stored
        }
        val foundRemovals = pendingAttempts.filter { it in found }
        val downloadIdsToRemove = foundRemovals.mapTo(mutableSetOf()) { found.getValue(it) }
        val recovered = stored.map { entry ->
            val attempt = entry.pendingAttempt ?: return@map entry
            // The provider may still be handling an enqueue from the previous process.
            val downloadId = found[attempt] ?: return@map entry
            if (entry.downloadId != downloadId) downloadIdsToRemove += entry.downloadId
            attachDownload(entry, downloadId)
        }
        if (recovered != stored || foundRemovals.isNotEmpty()) {
            saveAndRemoveDownloads(recovered, remainingRemovals - foundRemovals, downloadIdsToRemove)
        }
        return recovered
    }

    private fun findPendingDownloads(pending: Set<String>): Map<String, Long> {
        val found = mutableMapOf<String, Long>()
        val cursor = manager.query(DownloadManager.Query()) ?: throw IOException("Download history unavailable")
        cursor.use {
            val description = it.getColumnIndexOrThrow(DownloadManager.COLUMN_DESCRIPTION)
            val id = it.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)
            while (it.moveToNext()) {
                val attempt = it.getString(description)?.substringAfterLast(ATTEMPT_SEPARATOR, "") ?: continue
                if (attempt in pending) found[attempt] = it.getLong(id)
            }
        }
        return found
    }

    private fun StoredDirectDownload.awaitingRegistration(): Boolean =
        pendingAttempt != null && pendingSinceMs > 0 &&
            SystemClock.elapsedRealtime() - pendingSinceMs in 0 until REGISTRATION_GRACE_MS

    private fun storedEntries(): List<StoredDirectDownload> =
        json.decodeFromString(preferences.getString("tasks", "[]") ?: "[]")

    private fun pendingRemovals(): Set<String> = preferences.getStringSet("pending_removals", null).orEmpty()

    private fun save(entries: List<StoredDirectDownload>, removals: Set<String> = pendingRemovals()) {
        // Save the visible list and removal markers together. A marker stores no URL or title.
        val editor = preferences.edit().putString("tasks", json.encodeToString(entries))
        if (removals.isEmpty()) editor.remove("pending_removals")
        else editor.putStringSet("pending_removals", removals)
        if (!editor.commit()) throw IOException("Could not save download tasks")
    }

    private fun saveAndRemoveDownloads(
        entries: List<StoredDirectDownload>,
        removals: Set<String>,
        downloadIds: Collection<Long>,
    ) {
        val registered = registeredRemovalMarkers(downloadIds)
        val pending = removals + registered.keys
        save(entries, pending)
        removeRegisteredDownloads(entries, pending, registered)
    }

    private fun registeredRemovalMarkers(downloadIds: Collection<Long>) =
        downloadIds.filterNot { it == NO_DOWNLOAD_ID }.associateBy { "$REMOVAL_ID_PREFIX$it" }

    private fun registeredRemovalIds(removals: Set<String>): Map<String, Long> =
        removals.mapNotNull { marker ->
            if (!marker.startsWith(REMOVAL_ID_PREFIX)) return@mapNotNull null
            marker.removePrefix(REMOVAL_ID_PREFIX).toLongOrNull()?.let { marker to it }
        }.toMap()

    private fun removeRegisteredDownloads(
        entries: List<StoredDirectDownload>,
        removals: Set<String>,
        registered: Map<String, Long>,
    ): Set<String> {
        val resolved = registered.filterValues(::removeSystemDownload).keys
        if (resolved.isEmpty()) return removals
        val remaining = removals - resolved
        save(entries, remaining)
        return remaining
    }

    private fun startDownload(entries: List<StoredDirectDownload>, entry: StoredDirectDownload, input: DirectDownloadInput) {
        val attempt = UUID.randomUUID().toString().replace("-", "").takeLast(16)
        val request = buildRequest(input, attempt)
        val pending = entry.copy(pendingAttempt = attempt, pendingSinceMs = SystemClock.elapsedRealtime())
        save(entries.map { if (it.id == entry.id) pending else it }, pendingRemovals() + listOfNotNull(entry.pendingAttempt))
        val downloadId = manager.enqueue(request)
        if (downloadId == NO_DOWNLOAD_ID) throw IOException("Could not confirm download registration")
        val updated = attachDownload(pending, downloadId)
        saveAndRemoveDownloads(entries.map { if (it.id == entry.id) updated else it }, pendingRemovals(),
            listOf(entry.downloadId).filterNot { it == downloadId })
    }

    private fun attachDownload(entry: StoredDirectDownload, downloadId: Long): StoredDirectDownload =
        entry.copy(downloadId = downloadId, cancelled = false, imported = false,
            pendingAttempt = null, pendingSinceMs = 0)

    private fun removeSystemDownload(downloadId: Long): Boolean {
        inspected.remove(downloadId)
        return try {
            manager.remove(downloadId) > 0 ||
                manager.query(DownloadManager.Query().setFilterById(downloadId))?.use { it.count == 0 } == true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    private fun buildRequest(input: DirectDownloadInput, attempt: String): DownloadManager.Request {
        val directory = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: throw IOException("Download storage unavailable"), "direct-downloads")
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Download storage unavailable")
        val description = AppLocaleManager.wrap(context).getString(R.string.direct_download_notification)
        // The local file URI can be absent while queued, and redirects can change the source URI.
        // DownloadManager exposes the original description from the moment it accepts the request.
        return DownloadManager.Request(Uri.parse(input.url))
            .setTitle(input.filename)
            .setDescription("$description$ATTEMPT_SEPARATOR$attempt")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, "direct-downloads/$attempt.media")
    }

    private fun readTask(entry: StoredDirectDownload): DirectDownloadTask {
        val task = DirectDownloadTask(entry.id, entry.filename, entry.url.toHttpUrlOrNull()?.host.orEmpty(),
            DirectDownloadStatus.FAILED, error = R.string.direct_download_missing, imported = entry.imported,
            importKey = "${entry.id}-${entry.downloadId}")
        if (entry.awaitingRegistration()) return task.copy(status = DirectDownloadStatus.QUEUED, error = null)
        if (entry.cancelled) return task.copy(status = DirectDownloadStatus.CANCELLED, error = null)
        if (entry.downloadId == NO_DOWNLOAD_ID) return task
        val cursor = manager.query(DownloadManager.Query().setFilterById(entry.downloadId)) ?: return task
        return cursor.use {
            if (!it.moveToFirst()) return@use task
            val status = it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            val bytes = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)).coerceAtLeast(0)
            val total = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)).coerceAtLeast(0)
            val downloading = task.copy(bytes = bytes, totalBytes = total, error = null)
            when (status) {
                DownloadManager.STATUS_PENDING -> downloading.copy(status = DirectDownloadStatus.QUEUED)
                DownloadManager.STATUS_RUNNING -> downloading.copy(status = DirectDownloadStatus.RUNNING)
                DownloadManager.STATUS_PAUSED -> downloading.copy(status = DirectDownloadStatus.WAITING)
                DownloadManager.STATUS_SUCCESSFUL -> {
                    val uri = manager.getUriForDownloadedFile(entry.downloadId)
                    if (uri == null || bytes == 0L) return@use downloading.copy(error = R.string.direct_download_invalid_media)
                    val readable = try {
                        context.contentResolver.openFileDescriptor(uri, "r")?.use { file -> file.statSize != 0L } ?: false
                    } catch (_: Exception) { false }
                    if (!readable) return@use downloading.copy(error = R.string.direct_download_missing)
                    if (!inspected.containsKey(entry.downloadId)) {
                        inspected[entry.downloadId] = try {
                            inspector.inspect(uri)
                        } catch (error: CancellationException) {
                            throw error
                        } catch (_: Exception) {
                            null
                        }
                    }
                    val media = inspected[entry.downloadId]
                    if (media == null) downloading.copy(error = R.string.direct_download_invalid_media)
                    else downloading.copy(status = DirectDownloadStatus.COMPLETE, media = media)
                }
                else -> {
                    val reason = it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
                    downloading.copy(error = when (reason) {
                        DownloadManager.ERROR_CANNOT_RESUME -> R.string.direct_download_cannot_resume
                        DownloadManager.ERROR_INSUFFICIENT_SPACE -> R.string.direct_download_no_space
                        DownloadManager.ERROR_DEVICE_NOT_FOUND -> R.string.direct_download_storage_missing
                        401, 403 -> R.string.direct_download_denied
                        404, 410 -> R.string.direct_download_not_found
                        else -> R.string.direct_download_transfer_failed
                    })
                }
            }
        }
    }

    private companion object {
        const val NO_DOWNLOAD_ID = -1L
        const val ATTEMPT_SEPARATOR = "\n#"
        const val REMOVAL_ID_PREFIX = "id:"
        const val REGISTRATION_GRACE_MS = 5_000L
        const val REMOVAL_RETRY_DELAY_MS = 1_000L
    }
}
