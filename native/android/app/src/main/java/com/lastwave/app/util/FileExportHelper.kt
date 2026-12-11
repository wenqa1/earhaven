package com.lastwave.app.util

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.app.Activity
import android.content.ClipData
import android.content.ContextWrapper
import android.graphics.Bitmap
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.lastwave.app.data.generate.GeneratedTrack
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Native equivalent of bridge.js's saveFile()/shareFileContent(): writes an
 * export file to the app's external Documents dir (survives uninstall on
 * API<29's scoped-storage-exempt path, and is user-visible via a file
 * manager either way) and/or opens a system share sheet for it via
 * FileProvider — matching the original's Save + Share export actions.
 */
@Singleton
class FileExportHelper @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    companion object {
        private const val PUBLIC_EXPORT_SUBDIR = "EarHaven"
        private const val PUBLIC_BACKUP_SUBDIR = "$PUBLIC_EXPORT_SUBDIR/Backups"
        private const val PUBLIC_PLAYLIST_SUBDIR = "$PUBLIC_EXPORT_SUBDIR/Playlists"
        private const val LEGACY_EXPORT_SUBDIR = "LastWave"
        internal const val MAX_RESTORE_TEXT_CHARS = 64 * 1024 * 1024
        private const val PLAYLIST_MIRROR_FILENAME = "earhaven-playlists.json"
        private const val PLAYLIST_RECOVERY_FILENAME = "earhaven-playlists-recovery.json"
        // Keep the installed version's private filenames so clearing the library replaces both snapshots.
        private const val PRIVATE_PLAYLIST_MIRROR_FILENAME = "lastwave-playlists.json"
        private const val PRIVATE_PLAYLIST_RECOVERY_FILENAME = "lastwave-playlists-recovery.json"
        internal const val DIAGNOSTICS_FILE_PREFIX = "earhaven-diagnostics-"
        private const val MIRROR_PREFS = "playlist_file_mirror"
        private const val PRIVATE_MIRROR_DIR = "playlist-mirror"
        private const val MIRROR_URI_KEY = "persisted_uri"
        private const val INSTALL_SECRET_KEY = "install_secret"
    }

    private fun documentsDir(): File {
        val dir = context.getExternalFilesDir("Documents") ?: context.filesDir
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    /** Writes [content] to a file named [filename] under app-external
     *  Documents/. Returns the written File on success. */
    fun saveToDocuments(filename: String, content: String): File {
        val file = File(documentsDir(), filename)
        file.writeText(content)
        return file
    }

    /** Writes [content] to a Uri the user picked via Storage Access
     *  Framework (ACTION_CREATE_DOCUMENT / CreateDocument contract).
     *
     *  Used for Backup export instead of [saveToDocuments]: files written
     *  under getExternalFilesDir() live in the app-private
     *  Android/data/<package>/ tree, which the system's document picker
     *  (the same picker Restore uses to open a file) does not browse into
     *  on modern Android — the backup would exist but be unreachable from
     *  Restore's file picker. Writing through a SAF Uri the user chose
     *  themselves guarantees the file is somewhere they can navigate back
     *  to later. */
    suspend fun writeTextToUri(uri: Uri, content: String): Long = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        runCatching {
            resolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        val bytes = content.toByteArray(Charsets.UTF_8)
        var writeSucceeded = false

        // Attempt 1: ParcelFileDescriptor with direct hardware descriptor sync (bypasses buffered filesystem lag)
        val pfd = runCatching {
            resolver.openFileDescriptor(uri, "rwt")
                ?: resolver.openFileDescriptor(uri, "wt")
                ?: resolver.openFileDescriptor(uri, "w")
        }.getOrNull()

        if (pfd != null) {
            try {
                pfd.use { descriptor ->
                    java.io.FileOutputStream(descriptor.fileDescriptor).use { fos ->
                        fos.write(bytes)
                        fos.flush()
                        try {
                            descriptor.fileDescriptor.sync()
                        } catch (syncErr: Exception) {
                            // Ignored if provider doesn't support direct sync
                        }
                    }
                }
                writeSucceeded = true
            } catch (pfdError: Exception) {
                writeSucceeded = false
            }
        }

        // Attempt 2: Standard OutputStream fallback if PFD was rejected by DocumentProvider
        if (!writeSucceeded) {
            val stream = runCatching { resolver.openOutputStream(uri, "wt") }.getOrNull()
                ?: runCatching { resolver.openOutputStream(uri, "w") }.getOrNull()
                ?: resolver.openOutputStream(uri)
                ?: throw IOException("Couldn't open output stream for $uri")

            stream.use { output ->
                output.write(bytes)
                output.flush()
            }
        }

        bytes.size.toLong()
    }

    /** Read a user-selected backup or playlist JSON with a bound on decoded text. */
    suspend fun readTextFromUri(uri: Uri): String? = withContext(Dispatchers.IO) {
        context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { reader ->
            val buffer = CharArray(DEFAULT_BUFFER_SIZE)
            val text = StringBuilder()
            while (true) {
                ensureActive()
                val count = reader.read(buffer)
                if (count == -1) break
                if (count > MAX_RESTORE_TEXT_CHARS - text.length) throw IOException("Backup file exceeds the size limit")
                text.append(buffer, 0, count)
            }
            text.toString()
        }
    }

    /** Opens the system share sheet for [filename]/[content] via
     *  FileProvider — mirrors shareFileContent()'s mime-typed file share. */
    fun shareFile(filename: String, content: String, mimeType: String) {
        // Diagnostics reports carry a timestamp in the name, so each share left a new
        // file in Documents forever. Drop old ones; the share sheet has long since read them.
        val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        documentsDir().listFiles { file ->
            file.lastModified() < cutoff &&
                (file.name.startsWith(DIAGNOSTICS_FILE_PREFIX) || file.name.startsWith("lastwave-diagnostics-"))
        }
            ?.forEach { it.delete() }
        val file = saveToDocuments(filename, content)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.provider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(Intent.createChooser(intent, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Plain-text share fallback (used if file sharing isn't available for
     *  some reason) — mirrors shareText(). */
    fun shareText(text: String, subject: String) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, text)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(Intent.createChooser(intent, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /**
     * Unwraps [Context] hierarchy to find an [Activity] context for launching share dialogs.
     */
    private fun findActivity(context: Context): Activity? {
        var ctx = context
        while (ctx is ContextWrapper) {
            if (ctx is Activity) return ctx
            ctx = ctx.baseContext
        }
        return null
    }

    /**
     * Cache hygiene for share cards: purges files older than 24h and enforces a 10-file cap.
     */
    fun cleanLyricsCardCache(cacheDir: File) {
        val dir = File(cacheDir, "shared/lyrics_cards")
        if (!dir.exists()) return
        val files = dir.listFiles() ?: return
        val now = System.currentTimeMillis()
        val maxAge = 24 * 60 * 60 * 1000L

        for (file in files) {
            if (now - file.lastModified() > maxAge) {
                file.delete()
            }
        }

        val remaining = dir.listFiles() ?: return
        if (remaining.size > 10) {
            val sorted = remaining.sortedBy { it.lastModified() }
            val excess = remaining.size - 10
            for (i in 0 until excess) {
                sorted[i].delete()
            }
        }
    }

    /**
     * Exports a rendered bitmap to cacheDir/shared/lyrics_cards and triggers the system
     * share sheet via FileProvider with image/png and ClipData uri grant.
     */
    suspend fun shareImage(
        activityContext: Context,
        bitmap: Bitmap,
        title: String,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            cleanLyricsCardCache(context.cacheDir)
            val dir = File(context.cacheDir, "shared/lyrics_cards")
            if (!dir.exists()) dir.mkdirs()

            val sanitized = sanitizeFilename(title)
            val timestamp = System.currentTimeMillis()
            val file = File(dir, "lyrics_${sanitized}_$timestamp.png")

            file.outputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                out.flush()
            }

            val authority = "${context.packageName}.provider"
            val uri = FileProvider.getUriForFile(context, authority, file)

            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri("Lyrics Card", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }

            val chooser = Intent.createChooser(intent, null).apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }

            val activity = findActivity(activityContext)
            if (activity != null) {
                activity.startActivity(chooser)
            } else {
                context.startActivity(chooser)
            }

            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Saves a rendered card bitmap to Pictures/EarHaven via MediaStore.Images
     * with IS_PENDING handling for API 29+.
     */
    suspend fun saveImageToGallery(
        bitmap: Bitmap,
        title: String,
    ): Result<Uri> = withContext(Dispatchers.IO) {
        try {
            val resolver = context.contentResolver
            val sanitized = sanitizeFilename(title)
            val filename = "lyrics_${sanitized}_${System.currentTimeMillis()}.png"
            val relativePath = "${Environment.DIRECTORY_PICTURES}/EarHaven"

            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, filename)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, relativePath)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
            }

            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("Failed to create MediaStore entry for $filename")

            resolver.openOutputStream(uri)?.use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                out.flush()
            } ?: throw IOException("Failed to open output stream for $uri")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val updateValues = ContentValues().apply {
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                }
                resolver.update(uri, updateValues, null, null)
            }

            Result.success(uri)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun sanitizeFilename(title: String): String =
        title.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifBlank { "playlist" }

    /**
     * Auto-saves a generated playlist as an M3U file to the public
     * Download/EarHaven/Playlists folder — separate from [saveToDocuments]'s
     * app-private export copy, and visible outside the app / after
     * uninstall. Always runs off the main thread. Never throws: genuine
     * failures come back as [Result.failure] for the caller to decide
     * whether to surface; an already-existing file (same playlist saved
     * before) is treated as success, not a failure, so callers don't
     * need their own duplicate-save tracking.
     */
    suspend fun savePlaylistToPublicDownloads(title: String, tracks: List<GeneratedTrack>): Result<Unit> =
        withContext(Dispatchers.IO) {
            try {
                val filename = "${sanitizeFilename(title)}.m3u"
                val content = PlaylistExportFormat.toM3u(title, tracks)

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    saveViaMediaStore(filename, content)
                } else {
                    saveViaLegacyFile(filename, content)
                }
                Result.success(Unit)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    /** Automatic mirror: written ONLY to app-private storage (no files visible
     * in Downloads). The public copy is made on demand by [writePublicPlaylistMirrorToDownloads]. */
    suspend fun writePublicPlaylistMirror(content: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val dir = File(context.filesDir, PRIVATE_MIRROR_DIR).apply { mkdirs() }
            for (name in listOf(PRIVATE_PLAYLIST_RECOVERY_FILENAME, PRIVATE_PLAYLIST_MIRROR_FILENAME)) {
                val tmp = File(dir, "$name.tmp")
                tmp.writeText(content)
                if (!tmp.renameTo(File(dir, name))) {
                    File(dir, name).writeText(content)
                    tmp.delete()
                }
            }
        }
    }

    private fun readPrivateMirror(filename: String): String? =
        File(File(context.filesDir, PRIVATE_MIRROR_DIR), filename).takeIf { it.isFile }?.readText()

    /** Explicit user action only (Export backup): copies the library to Download/EarHaven/Backups. */
    suspend fun writePublicPlaylistMirrorToDownloads(content: String): Result<Unit> = withContext(Dispatchers.IO) {
        // Write a complete recovery generation first. If the process or
        // device stops while the primary is being replaced, startup can
        // still recover the same snapshot from this companion file.
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                writeMirrorViaMediaStore(PLAYLIST_RECOVERY_FILENAME, content)
            } else {
                writeMirrorViaLegacyFile(PLAYLIST_RECOVERY_FILENAME, content)
            }
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                writeMirrorViaMediaStore(PLAYLIST_MIRROR_FILENAME, content)
            } else {
                writeMirrorViaLegacyFile(PLAYLIST_MIRROR_FILENAME, content)
            }
        }
    }

    /**
     * One place a recovery snapshot can come from. Private storage and a
     * document the user picked earlier are [trusted]; the public Downloads
     * copies can be written by any app and need this install's signature.
     */
    private class SnapshotSource(
        val read: suspend () -> String?,
        val trusted: Boolean = false,
    )

    /** Recover from private snapshots first, including an empty library written by a clear. */
    internal suspend fun <T : Any> readPlaylistRecoverySnapshot(
        decode: (String) -> T?,
        updatedAtMillis: (T) -> Long,
        isFromThisInstall: (T) -> Boolean,
    ): Result<T?> = withContext(Dispatchers.IO) {
        val privateSnapshot = readNewestPlaylistSnapshot(
            decode,
            updatedAtMillis,
            isFromThisInstall,
            SnapshotSource({ readPrivateMirror(PRIVATE_PLAYLIST_MIRROR_FILENAME) }, trusted = true),
            SnapshotSource({ readPrivateMirror(PRIVATE_PLAYLIST_RECOVERY_FILENAME) }, trusted = true),
        )
        if (privateSnapshot.getOrNull() != null) return@withContext privateSnapshot

        val externalSnapshot = readNewestPlaylistSnapshot(
            decode,
            updatedAtMillis,
            isFromThisInstall,
            // Any app may write these public files: only restore our own.
            SnapshotSource({ readPublicMirror(PLAYLIST_MIRROR_FILENAME, PUBLIC_EXPORT_SUBDIR) }),
            SnapshotSource({ readPublicMirror(PLAYLIST_RECOVERY_FILENAME, PUBLIC_EXPORT_SUBDIR) }),
            SnapshotSource({ persistedPlaylistMirrorUri()?.let { readTextFromUri(it) } }, trusted = true),
            SnapshotSource({ readPublicMirror(PRIVATE_PLAYLIST_MIRROR_FILENAME, LEGACY_EXPORT_SUBDIR) }),
            SnapshotSource({ readPublicMirror(PRIVATE_PLAYLIST_RECOVERY_FILENAME, LEGACY_EXPORT_SUBDIR) }),
        )
        if (externalSnapshot.isSuccess && externalSnapshot.getOrNull() == null) privateSnapshot else externalSnapshot
    }

    private suspend fun <T : Any> readNewestPlaylistSnapshot(
        decode: (String) -> T?,
        updatedAtMillis: (T) -> Long,
        isFromThisInstall: (T) -> Boolean,
        vararg sources: SnapshotSource,
    ): Result<T?> {
        var newest: T? = null
        var firstFailure: Exception? = null
        for (source in sources) {
            try {
                val content = source.read() ?: continue
                val snapshot = decode(content) ?: throw IOException("Invalid playlist snapshot")
                if (!source.trusted && !isFromThisInstall(snapshot)) continue
                if (newest == null || updatedAtMillis(snapshot) > updatedAtMillis(newest)) {
                    newest = snapshot
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (firstFailure == null) firstFailure = error
            }
        }
        if (newest != null) return Result.success(newest)
        return firstFailure?.let { Result.failure(it) } ?: Result.success(null)
    }

    private suspend fun readPublicMirror(filename: String, subdir: String): String? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            publicDownloadUri(filename, subdir)?.let { readTextFromUri(it) }
        } else {
            readMirrorViaLegacyFile(filename, subdir)
        }

    /**
     * Random per-install secret used to sign playlist snapshots. The public
     * Downloads copies are writable by other apps, so automatic recovery only
     * accepts content whose HMAC was made with this secret. It never leaves
     * app-private storage and is cleared with the app's data.
     */
    fun playlistMirrorSigningSecret(): String {
        val prefs = context.getSharedPreferences(MIRROR_PREFS, Context.MODE_PRIVATE)
        prefs.getString(INSTALL_SECRET_KEY, null)?.takeIf { it.isNotEmpty() }?.let { return it }
        val secret = java.util.UUID.randomUUID().toString() + java.util.UUID.randomUUID().toString()
        prefs.edit().putString(INSTALL_SECRET_KEY, secret).apply()
        return secret
    }

    /** Keeps a mirror selected via ACTION_OPEN_DOCUMENT available for recovery. */
    fun rememberPlaylistMirrorUri(uri: Uri) {
        runCatching {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.getSharedPreferences(MIRROR_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(MIRROR_URI_KEY, uri.toString())
            .apply()
    }

    private fun persistedPlaylistMirrorUri(): Uri? =
        context.getSharedPreferences(MIRROR_PREFS, Context.MODE_PRIVATE)
            .getString(MIRROR_URI_KEY, null)
            ?.let(Uri::parse)

    private fun publicDownloadUri(filename: String, subdir: String): Uri? {
        val resolver = context.contentResolver
        val root = "${Environment.DIRECTORY_DOWNLOADS}/$subdir"
        val candidatePaths = listOf(
            "$root/Backups/",
            "$root/",
        )
        for (relativePath in candidatePaths) {
            val uri = resolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Downloads._ID),
                "${MediaStore.Downloads.DISPLAY_NAME}=? AND ${MediaStore.Downloads.RELATIVE_PATH}=?",
                arrayOf(filename, relativePath),
                "${MediaStore.Downloads.DATE_MODIFIED} DESC",
            )?.use { cursor ->
                if (!cursor.moveToFirst()) null
                else Uri.withAppendedPath(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.Downloads._ID)).toString(),
                )
            }
            if (uri != null) return uri
        }
        return null
    }

    private fun writeMirrorViaMediaStore(filename: String, content: String) {
        val resolver = context.contentResolver
        val existing = runCatching { publicDownloadUri(filename, PUBLIC_EXPORT_SUBDIR) }.getOrNull()
        if (existing != null) {
            val updated = runCatching {
                resolver.openOutputStream(existing, "wt")?.use {
                    it.write(content.toByteArray())
                } ?: throw IOException("Couldn't write $filename")
            }.isSuccess
            if (updated) return
        }

        val uri = resolver.insert(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, filename)
                put(MediaStore.Downloads.MIME_TYPE, "application/json")
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$PUBLIC_BACKUP_SUBDIR")
            },
        ) ?: throw IOException("MediaStore refused to create $filename")
        resolver.openOutputStream(uri, "wt")?.use { it.write(content.toByteArray()) }
            ?: throw IOException("Couldn't write $filename")
    }

    private fun writeMirrorViaLegacyFile(filename: String, content: String) {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        if (!granted) throw SecurityException("Storage permission is required")
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), PUBLIC_BACKUP_SUBDIR)
        if (!dir.exists() && !dir.mkdirs()) throw IOException("Couldn't create ${dir.path}")
        File(dir, filename).writeText(content)
    }

    private fun readMirrorViaLegacyFile(filename: String, subdir: String): String? {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        if (!granted) throw SecurityException("Storage permission is required")
        val root = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), subdir)
        val candidateDirs = listOf(
            File(root, "Backups"),
            root,
        )
        for (dir in candidateDirs) {
            val file = File(dir, filename)
            if (file.exists()) return file.readText()
        }
        return null
    }

    /** API 29+: MediaStore Downloads; no permission is needed for files
     * created by the current app installation. */
    private fun saveViaMediaStore(filename: String, content: String) {
        val resolver = context.contentResolver
        val relativePath = "${Environment.DIRECTORY_DOWNLOADS}/$PUBLIC_PLAYLIST_SUBDIR"

        val alreadyExists = resolver.query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Downloads._ID),
            "${MediaStore.Downloads.DISPLAY_NAME}=? AND ${MediaStore.Downloads.RELATIVE_PATH}=?",
            arrayOf(filename, "$relativePath/"),
            null,
        )?.use { it.moveToFirst() } ?: false
        if (alreadyExists) return

        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, filename)
            put(MediaStore.Downloads.MIME_TYPE, "audio/x-mpegurl")
            put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("MediaStore refused to create $filename")
        resolver.openOutputStream(uri)?.use { it.write(content.toByteArray()) }
            ?: throw IOException("Couldn't open output stream for $filename")
    }

    /** API 24-28: legacy public-storage File access, gated on the
     *  (dangerous, runtime-requested) WRITE_EXTERNAL_STORAGE permission.
     *  There's no Activity/UI context available from this layer to prompt
     *  for that permission, so if it isn't already granted this is a
     *  silent no-op rather than a crash or a confusing background error —
     *  the playlist is already safely stored in Room either way. */
    private fun saveViaLegacyFile(filename: String, content: String) {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        if (!granted) return

        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), PUBLIC_PLAYLIST_SUBDIR)
        if (!dir.exists() && !dir.mkdirs()) throw IOException("Couldn't create ${dir.path}")
        val file = File(dir, filename)
        if (file.exists()) return
        file.writeText(content)
    }
}

/** Port of playlist.js's exportAsCsv()/exportAsM3u() content builders — pure
 *  functions kept outside the DI class for easy testing. */
object PlaylistExportFormat {
    private fun csvEscape(value: String): String {
        val needsQuoting = value.contains(',') || value.contains('"') || value.contains('\n')
        val escaped = value.replace("\"", "\"\"")
        return if (needsQuoting) "\"$escaped\"" else escaped
    }

    fun toCsv(tracks: List<GeneratedTrack>): String {
        val header = "Track,Artist"
        val rows = tracks.joinToString("\n") { "${csvEscape(it.name)},${csvEscape(it.artist)}" }
        return "$header\n$rows"
    }

    /** [templateLabel] matches the mode->label mapping used in the M3U
     *  filename, e.g. "AiMix", "MyRecommendation", "ByGenre",
     *  "SimilarTracks", "MyMix". */
    fun templateLabelFor(mode: String): String = when (mode) {
        "recommendations" -> "MyRecommendation"
        "tag" -> "ByGenre"
        "similar-tracks", "start-mix" -> "SimilarTracks"
        "mix" -> "MyMix"
        "discover" -> "AiMix"
        else -> "AiMix"
    }

    fun toM3u(title: String, tracks: List<GeneratedTrack>): String {
        val sb = StringBuilder()
        sb.append("#EXTM3U\n")
        sb.append("#PLAYLIST:$title\n")
        for (t in tracks) {
            sb.append("#EXTINF:-1,${t.artist} - ${t.name}\n")
            sb.append(if (t.url.isNotBlank()) t.url else "").append('\n')
        }
        return sb.toString()
    }
}
