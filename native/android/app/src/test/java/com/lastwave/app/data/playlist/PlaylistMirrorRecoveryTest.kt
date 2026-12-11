package com.lastwave.app.data.playlist

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.database.MatrixCursor
import android.net.Uri
import android.provider.MediaStore
import com.lastwave.app.data.local.db.SavedPlaylistDao
import com.lastwave.app.util.FileExportHelper
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE, application = android.app.Application::class)
class PlaylistMirrorRecoveryTest {
    @get:Rule val files = TemporaryFolder()

    private val resolver = mockk<ContentResolver>()
    private val dao = mockk<SavedPlaylistDao>()
    private val mirrorJson = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }
    private val selectedDocument = Uri.parse("content://test.documents/playlist.json")
    private val downloads = mutableMapOf<Pair<String, String>, Long>()
    private lateinit var exporter: FileExportHelper
    private lateinit var mirror: PlaylistPublicMirror

    @Before
    fun setUp() {
        val app = RuntimeEnvironment.getApplication()
        val context = mockk<Context> {
            every { filesDir } returns files.root
            every { contentResolver } returns resolver
            every { getSharedPreferences(any(), any()) } answers { app.getSharedPreferences(firstArg(), secondArg()) }
        }
        every { resolver.takePersistableUriPermission(selectedDocument, Intent.FLAG_GRANT_READ_URI_PERMISSION) } returns Unit
        every { resolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, any(), any(), any(), any()) } answers {
            val (name, path) = arg<Array<String>>(3)
            downloads[name to path]?.let { id ->
                MatrixCursor(arrayOf(MediaStore.Downloads._ID)).apply { addRow(arrayOf(id)) }
            }
        }
        coEvery { dao.getAll() } returns emptyList()
        coEvery { dao.upsertAll(any()) } returns Unit
        exporter = FileExportHelper(context)
        exporter.rememberPlaylistMirrorUri(selectedDocument)
        mirror = PlaylistPublicMirror(dao, exporter)
    }

    @Test
    fun newerSelectedDocumentSurvivesAnOlderPublicExport() = runBlocking {
        writePrivate("lastwave-playlists.json", "invalid JSON")
        publicDownload("earhaven-playlists.json", "Download/EarHaven/Backups/", signedSnapshot(100L, "Older export"))
        document(selectedDocument, signedSnapshot(200L, "Selected playlist", legacy = true))

        assertEquals(1, mirror.restoreIfDatabaseEmpty())
        coVerify(exactly = 1) { dao.upsertAll(match { it.singleOrNull()?.title == "Selected playlist" }) }
    }

    @Test
    fun newerLegacyRecoveryBeatsAnOlderSelectedDocumentAndPublicExport() = runBlocking {
        publicDownload("earhaven-playlists-recovery.json", "Download/EarHaven/Backups/", signedSnapshot(100L, "Older recovery"))
        publicDownload("lastwave-playlists-recovery.json", "Download/LastWave/Backups/", signedSnapshot(300L, "Newer recovery", legacy = true))
        document(selectedDocument, signedSnapshot(200L, "Selected playlist"))

        assertEquals(1, mirror.restoreIfDatabaseEmpty())
        coVerify(exactly = 1) { dao.upsertAll(match { it.singleOrNull()?.title == "Newer recovery" }) }
    }

    @Test
    fun emptyPrivateRecoveryPreventsRestoringExternalCopiesAfterClear() = runBlocking {
        writePrivate("lastwave-playlists-recovery.json", signedSnapshot(100L, null))
        publicDownload("earhaven-playlists.json", "Download/EarHaven/Backups/", signedSnapshot(200L, "Old external library"))
        document(selectedDocument, signedSnapshot(300L, "Old selected library"))

        assertEquals(0, mirror.restoreIfDatabaseEmpty())
        verify(exactly = 0) { resolver.query(any(), any(), any(), any(), any()) }
        verify(exactly = 0) { resolver.openInputStream(any()) }
    }

    @Test
    fun publicSnapshotWithoutSignatureIsNotAutoImported() = runBlocking {
        publicDownload("earhaven-playlists.json", "Download/EarHaven/Backups/", unsignedSnapshot(100L, "Unsigned library"))
        publicDownload("lastwave-playlists.json", "Download/LastWave/Backups/", unsignedSnapshot(200L, "Unsigned legacy", legacy = true))

        assertEquals(0, mirror.restoreIfDatabaseEmpty())
        coVerify(exactly = 0) { dao.upsertAll(any()) }
    }

    @Test
    fun publicSnapshotSignedByAnotherInstallIsNotAutoImported() = runBlocking {
        publicDownload(
            "earhaven-playlists.json",
            "Download/EarHaven/Backups/",
            signedSnapshot(100L, "Other install", secret = "other-install-secret"),
        )

        assertEquals(0, mirror.restoreIfDatabaseEmpty())
        coVerify(exactly = 0) { dao.upsertAll(any()) }
    }

    @Test
    fun publicSnapshotSignedByThisInstallIsAutoImported() = runBlocking {
        publicDownload(
            "earhaven-playlists.json",
            "Download/EarHaven/Backups/",
            signedSnapshot(100L, "Own export"),
        )

        assertEquals(1, mirror.restoreIfDatabaseEmpty())
        coVerify(exactly = 1) { dao.upsertAll(match { it.singleOrNull()?.title == "Own export" }) }
    }

    @Test
    fun publicSnapshotWithSwappedPlaylistsKeepsSignatureButIsNotAutoImported() = runBlocking {
        val signed = mirrorJson.decodeFromString<PlaylistMirrorFile>(signedSnapshot(100L, "Original export"))
        val tampered = signed.copy(
            updatedAtMillis = 200L,
            playlists = listOf(PlaylistMirrorEntry(9L, "Injected library", "", "custom", emptyList(), 9L)),
        )
        publicDownload("earhaven-playlists.json", "Download/EarHaven/Backups/", mirrorJson.encodeToString(tampered))

        assertEquals(0, mirror.restoreIfDatabaseEmpty())
        coVerify(exactly = 0) { dao.upsertAll(any()) }
    }

    @Test
    fun publicSnapshotWithChangedTimestampKeepsSignatureButIsNotAutoImported() = runBlocking {
        val signed = mirrorJson.decodeFromString<PlaylistMirrorFile>(signedSnapshot(100L, "Original export"))
        val tampered = signed.copy(updatedAtMillis = 9_999L)
        publicDownload("earhaven-playlists.json", "Download/EarHaven/Backups/", mirrorJson.encodeToString(tampered))

        assertEquals(0, mirror.restoreIfDatabaseEmpty())
        coVerify(exactly = 0) { dao.upsertAll(any()) }
    }

    @Test
    fun explicitImportAcceptsASnapshotSignedByAnotherInstall() = runBlocking {
        val foreign = signedSnapshot(100L, "Foreign library", secret = "other-install-secret")

        assertEquals(Result.success(1), mirror.importAndMerge(foreign))
        coVerify(exactly = 1) { dao.upsertAll(match { it.singleOrNull()?.title == "Foreign library" }) }
    }

    @Test
    fun explicitImportAcceptsOldSnapshotsWithoutSignature() = runBlocking {
        val old = unsignedSnapshot(100L, "Old library")

        assertEquals(Result.success(1), mirror.importAndMerge(old))
        coVerify(exactly = 1) { dao.upsertAll(match { it.singleOrNull()?.title == "Old library" }) }
    }

    private fun document(uri: Uri, content: String) {
        every { resolver.openInputStream(uri) } answers { content.byteInputStream() }
    }

    private fun publicDownload(name: String, path: String, content: String) {
        val id = downloads.size + 1L
        downloads[name to path] = id
        document(ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id), content)
    }

    private fun writePrivate(name: String, content: String) {
        val directory = File(files.root, "playlist-mirror").apply { mkdirs() }
        File(directory, name).writeText(content)
    }

    private fun snapshotFile(
        timestamp: Long,
        title: String?,
        legacy: Boolean = false,
    ) = PlaylistMirrorFile(
        type = if (legacy) "lastwave-playlists" else "earhaven-playlists",
        updatedAtMillis = timestamp,
        playlists = title?.let { listOf(PlaylistMirrorEntry(1L, it, "", "custom", emptyList(), 1L)) }.orEmpty(),
    )

    private fun unsignedSnapshot(
        timestamp: Long,
        title: String?,
        legacy: Boolean = false,
    ): String = mirrorJson.encodeToString(snapshotFile(timestamp, title, legacy))

    private fun signedSnapshot(
        timestamp: Long,
        title: String?,
        legacy: Boolean = false,
        secret: String = exporter.playlistMirrorSigningSecret(),
    ): String {
        val unsigned = snapshotFile(timestamp, title, legacy)
        val signature = playlistMirrorSignature(secret, mirrorJson.encodeToString(unsigned))
        return mirrorJson.encodeToString(unsigned.copy(installSignature = signature))
    }
}
