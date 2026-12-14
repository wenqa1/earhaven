package com.earhaven.rebuild

import android.content.ContentResolver
import android.net.Uri
import android.os.CancellationSignal
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal data class FolderAudioChoice(val documentId: String, val displayName: String?, val uri: Uri)
internal data class FolderPreview(val audio: List<FolderAudioChoice>, val ending: Ending) {
    enum class Ending { Complete, Limited, Unavailable }
}

private val folderWorker = Dispatchers.IO.limitedParallelism(1)
private const val FOLDER_PREVIEW_MS = 4_500L

/**
 * Only list immediate children of the root explicitly selected in the system picker.
 * This reader neither opens a child media file nor takes or releases persistent permission.
 */
internal suspend fun previewSelectedFolder(resolver: ContentResolver, tree: Uri): FolderPreview {
    val failed = FolderPreview(emptyList(), FolderPreview.Ending.Unavailable)
    if (tree.scheme != ContentResolver.SCHEME_CONTENT || tree.authority.isNullOrBlank() ||
        !DocumentsContract.isTreeUri(tree)) return failed
    return try {
        withTimeoutOrNull(FOLDER_PREVIEW_MS + 500L) {
            withContext(folderWorker) {
                suspendCancellableCoroutine { pending ->
                    val signal = CancellationSignal()
                    pending.invokeOnCancellation { runCatching { signal.cancel() } }
                    pending.resumeWith(runCatching { inspectTree(resolver, tree, signal) })
                }
            }
        } ?: FolderPreview(emptyList(), FolderPreview.Ending.Limited)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        failed
    }
}

private fun inspectTree(resolver: ContentResolver, tree: Uri, signal: CancellationSignal): FolderPreview {
    val root = DocumentsContract.getTreeDocumentId(tree)
    if (!validOpaqueDocumentId(root)) return FolderPreview(emptyList(), FolderPreview.Ending.Unavailable)
    val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, root)
    val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS)
    val cutoff = SystemClock.elapsedRealtime() + FOLDER_PREVIEW_MS
    val found = mutableListOf<FolderAudioChoice>()
    val seen = mutableSetOf<String>()
    val ending: FolderPreview.Ending = resolver.query(children, columns, null, null, null, signal)?.use { rows ->
        val idCol = rows.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID)
        val nameCol = rows.getColumnIndex(Document.COLUMN_DISPLAY_NAME)
        val mimeCol = rows.getColumnIndex(Document.COLUMN_MIME_TYPE)
        val flagsCol = rows.getColumnIndex(Document.COLUMN_FLAGS)
        var count = 0
        var finished = false
        while (count < MAX_FOLDER_PROVIDER_ROWS && found.size < MAX_FOLDER_AUDIO_PREVIEW &&
            !signal.isCanceled && SystemClock.elapsedRealtime() < cutoff) {
            if (!rows.moveToNext()) { finished = true; break }
            count++
            val id = rows.getString(idCol) ?: continue
            if (!validOpaqueDocumentId(id) || id == root || !seen.add(id)) continue
            val name = if (nameCol < 0) null else rows.getString(nameCol)
            val mime = if (mimeCol < 0) null else rows.getString(mimeCol)
            val flags = if (flagsCol < 0) 0 else rows.getInt(flagsCol)
            if (!isFolderAudio(mime, name, directory = mime == Document.MIME_TYPE_DIR,
                    virtual = flags and Document.FLAG_VIRTUAL_DOCUMENT != 0)
            ) continue
            val child = DocumentsContract.buildDocumentUriUsingTree(tree, id)
            found += FolderAudioChoice(id, safeFolderLabel(name), child)
        }
        if (finished) FolderPreview.Ending.Complete else FolderPreview.Ending.Limited
    } ?: FolderPreview.Ending.Unavailable
    return FolderPreview(found.sortedWith(compareBy<FolderAudioChoice> { it.displayName.orEmpty().lowercase(Locale.ROOT) }
        .thenBy { it.documentId }), ending)
}
