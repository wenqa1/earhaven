package com.lastwave.app.data.webdav

import android.app.Application
import android.net.Uri
import android.util.AtomicFile
import android.util.Log
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.KeyStore
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [33],
    manifest = Config.NONE,
    application = Application::class,
    shadows = [WebDavRepositoryTest.AtomicReplacementShadow::class],
)
class WebDavRepositoryTest {
    @get:Rule val directory = TemporaryFolder()
    private val keyStore = KeyStore.getInstance("PKCS12", "SUN").apply { load(null) }
    private val connection = LegacyConnection(
        "fixture-connection", "https://nas.example.test/dav/", "fixture-user", "fixture-password",
    )
    private val connectionFile get() = File(directory.root, "webdav_connection")
    private val playlistFile get() = File(directory.root, "webdav_playlist")

    @Test
    fun renamePreservesTheStrictLegacyConnectionAndPersistsTheName() = runBlocking<Unit> {
        installKey()
        writeConnectionFixture()
        val repository = newRepository()
        assertThat(repository.connect(connection.address, connection.username, "").playlist)
            .isEqualTo(WebDavPlaylist(connection.id, null))
        val previousConnection = connectionFile.readBytes()

        assertThat(repository.renamePlaylist(connection.id, "  Archive  "))
            .isEqualTo(WebDavPlaylist(connection.id, "Archive"))

        assertThat(connectionFile.readBytes().contentEquals(previousConnection)).isTrue()
        assertThat(readWithLegacyCodec()).isEqualTo(connection)
        writeConnectionFixture()
        val restored = newRepository()
        assertThat(restored.savedConnection()?.playlist).isEqualTo(WebDavPlaylist(connection.id, "Archive"))
        assertThat(restored.connect(connection.address, connection.username, "").playlist.name).isEqualTo("Archive")
        assertThat(readWithLegacyCodec()).isEqualTo(connection)
    }

    @Test
    fun reupgradingKeepsThePreviewRenameAndRetriesFailedMigration() = runBlocking<Unit> {
        installKey()
        writeConnectionFixture()
        newRepository().renamePlaylist(connection.id, "Before rollback")
        val previousPlaylist = playlistFile.readBytes()
        writeConnectionFixture(previewName = JsonPrimitive("Renamed in preview"))
        val previewConnection = connectionFile.readBytes()
        val blockedWrite = blockWrite(playlistFile)
        val renamed = WebDavPlaylist(connection.id, "Renamed in preview")
        val repository = newRepository()

        assertThat(repository.browse()?.playlist).isEqualTo(renamed)
        assertThat(repository.savedConnection()?.playlist).isEqualTo(renamed)
        assertThat(connectionFile.readBytes().contentEquals(previewConnection)).isTrue()
        assertThat(playlistFile.readBytes().contentEquals(previousPlaylist)).isTrue()
        assertThat(File(blockedWrite, "fixture").delete()).isTrue()
        assertThat(blockedWrite.delete()).isTrue()

        assertThat(repository.savedConnection()?.playlist).isEqualTo(renamed)
        assertThat(readWithLegacyCodec()).isEqualTo(connection)
        assertThat(newRepository().savedConnection()?.playlist).isEqualTo(renamed)
    }

    @Test
    fun reconnectingMigratesTheNameWrittenByThePreviewOverAnOlderName() = runBlocking<Unit> {
        installKey()
        writeConnectionFixture()
        newRepository().renamePlaylist(connection.id, "Before rollback")
        writeConnectionFixture(previewName = JsonPrimitive("Renamed in preview"))

        val reconnected = newRepository().connect(connection.address, connection.username, "")

        assertThat(reconnected.playlist).isEqualTo(WebDavPlaylist(connection.id, "Renamed in preview"))
        assertThat(readWithLegacyCodec()).isEqualTo(connection)
        assertThat(newRepository().savedConnection()?.playlist).isEqualTo(reconnected.playlist)
    }

    @Test
    fun renameWaitsForPreviewConnectionMigrationBeforeChangingTheName() = runBlocking<Unit> {
        installKey()
        writeConnectionFixture(previewName = JsonPrimitive("Previous name"))
        val previewConnection = connectionFile.readBytes()
        val blockedWrite = blockWrite(connectionFile)
        val repository = newRepository()

        assertThat(repository.savedConnection()?.playlist?.name).isEqualTo("Previous name")
        assertThat(connectionFile.readBytes().contentEquals(previewConnection)).isTrue()
        val previousPlaylist = playlistFile.readBytes()

        val result = runCatching { repository.renamePlaylist(connection.id, "New name") }

        assertThat((result.exceptionOrNull() as? WebDavException)?.problem).isEqualTo(WebDavProblem.STORAGE)
        assertThat(connectionFile.readBytes().contentEquals(previewConnection)).isTrue()
        assertThat(playlistFile.readBytes().contentEquals(previousPlaylist)).isTrue()
        assertThat(repository.savedConnection()?.playlist?.name).isEqualTo("Previous name")

        assertThat(File(blockedWrite, "fixture").delete()).isTrue()
        assertThat(blockedWrite.delete()).isTrue()
        assertThat(repository.renamePlaylist(connection.id, "New name"))
            .isEqualTo(WebDavPlaylist(connection.id, "New name"))
        assertThat(readWithLegacyCodec()).isEqualTo(connection)
        assertThat(newRepository().savedConnection()?.playlist?.name).isEqualTo("New name")
    }

    @Test
    fun malformedPreviewNameLeavesTheLegacyConnectionUsable() = runBlocking<Unit> {
        installKey()
        writeConnectionFixture(previewName = JsonObject(emptyMap()))

        assertThat(newRepository().savedConnection()?.playlist).isEqualTo(WebDavPlaylist(connection.id, null))
        assertThat(readWithLegacyCodec()).isEqualTo(connection)
    }

    @Test
    fun invalidPreviewValuesKeepTheValidNameForTheSameConnection() = runBlocking<Unit> {
        installKey()
        writeConnectionFixture()
        val original = newRepository().renamePlaylist(connection.id, "Saved archive")
        val previousPlaylist = playlistFile.readBytes()

        for (invalidName in listOf(JsonNull, JsonObject(emptyMap()), JsonPrimitive(42), JsonPrimitive(" "))) {
            writeConnectionFixture(previewName = invalidName)
            assertThat(newRepository().savedConnection()?.playlist).isEqualTo(original)
            assertThat(readWithLegacyCodec()).isEqualTo(connection)
            assertThat(playlistFile.readBytes().contentEquals(previousPlaylist)).isTrue()
        }
    }

    @Test
    fun connectionReplacementByTheLegacyAppDoesNotReusePrivateNames() = runBlocking<Unit> {
        installKey()
        writeConnectionFixture()
        newRepository().renamePlaylist(connection.id, "Private archive")
        val replacement = connection.copy(id = "replacement", address = "https://nas.example.test/other/")

        writeConnectionFixture(replacement)
        assertThat(newRepository().savedConnection()?.playlist).isEqualTo(WebDavPlaylist(replacement.id, null))

        writeConnectionFixture(replacement, previewName = JsonNull)
        assertThat(newRepository().savedConnection()?.playlist).isEqualTo(WebDavPlaylist(replacement.id, null))
        assertThat(readWithLegacyCodec()).isEqualTo(replacement)

        assertThat(connectionFile.delete()).isTrue()
        keyStore.deleteEntry(KEY_ALIAS)
        assertThat(newRepository().savedConnection()).isNull()
        installKey(0x24)
        writeConnectionFixture(replacement)
        assertThat(newRepository().savedConnection()?.playlist).isEqualTo(WebDavPlaylist(replacement.id, null))
    }

    @Test
    fun failureWritingTheNameLeavesThePriorNameAndCredentialsReadable() = runBlocking<Unit> {
        installKey()
        writeConnectionFixture()
        val repository = newRepository()
        repository.renamePlaylist(connection.id, "Previous name")
        val previousConnection = connectionFile.readBytes()
        val previousPlaylist = playlistFile.readBytes()
        blockWrite(playlistFile)

        val result = runCatching { repository.renamePlaylist(connection.id, "New name") }

        assertThat((result.exceptionOrNull() as? WebDavException)?.problem).isEqualTo(WebDavProblem.STORAGE)
        assertThat(connectionFile.readBytes().contentEquals(previousConnection)).isTrue()
        assertThat(playlistFile.readBytes().contentEquals(previousPlaylist)).isTrue()
        assertThat(newRepository().savedConnection()?.playlist?.name).isEqualTo("Previous name")
    }

    @Test
    fun corruptNameLeavesTheConnectionReadableAndClearRemovesBothFiles() = runBlocking<Unit> {
        installKey()
        writeConnectionFixture()
        val repository = newRepository()
        repository.renamePlaylist(connection.id, "Private archive")
        playlistFile.writeBytes(ByteArray(5))

        assertThat(repository.savedConnection()).isEqualTo(
            WebDavConnectionInfo(connection.address, connection.username, WebDavPlaylist(connection.id, null)),
        )
        repository.clear()
        assertThat(connectionFile.exists()).isFalse()
        assertThat(playlistFile.exists()).isFalse()
        assertThat(keyStore.containsAlias(KEY_ALIAS)).isFalse()
        assertThat(repository.savedConnection()).isNull()
    }

    @Test
    fun failedClearPreservesTheKeyAndTheConnection() = runBlocking<Unit> {
        installKey()
        writeConnectionFixture()
        val repository = newRepository()
        repository.renamePlaylist(connection.id, "Private archive")
        blockWrite(playlistFile)

        val result = runCatching { repository.clear() }

        assertThat((result.exceptionOrNull() as? WebDavException)?.problem).isEqualTo(WebDavProblem.STORAGE)
        assertThat(keyStore.containsAlias(KEY_ALIAS)).isTrue()
        assertThat(readWithLegacyCodec()).isEqualTo(connection)
    }

    @Test
    fun removingConnectionKeepsTheCompletedPreviewForConversionButResetClearsIt() = runBlocking<Unit> {
        installKey()
        writeConnectionFixture()
        val client = WebDavClient(OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
                .body("synthetic video".toResponseBody()).build()
        }.build())
        val repository = newRepository(client)
        val reference = Uri.parse("earhaven-webdav://${connection.id}/dav/clip.mp4")
        val preview = repository.downloadVideo(reference) {}

        repository.clear()
        assertThat(preview.file.isFile).isTrue()
        assertThat(repository.savedConnection()).isNull()
        val stale = runCatching { repository.downloadVideo(reference) {} }
        assertThat((stale.exceptionOrNull() as? WebDavException)?.problem).isEqualTo(WebDavProblem.VIDEO_DOWNLOAD)

        repository.clearAllSavedData()
        assertThat(preview.file.exists()).isFalse()
    }

    @Test
    fun cancellingAConnectionReplacementLeavesBothFilesIdentical() = runBlocking<Unit> {
        installKey()
        writeConnectionFixture()
        newRepository().renamePlaylist(connection.id, "Current archive")
        val previousConnection = connectionFile.readBytes()
        val previousPlaylist = playlistFile.readBytes()
        val requestStarted = CompletableDeferred<Unit>()
        val releaseRequest = CountDownLatch(1)
        val client = WebDavClient(OkHttpClient.Builder().addInterceptor {
            requestStarted.complete(Unit)
            releaseRequest.await(5, TimeUnit.SECONDS)
            throw IOException("Fixture request ended")
        }.build())

        val reconnect = launch {
            newRepository(client).connect("https://nas.example.test/other/", connection.username, "")
        }
        try {
            withTimeout(5_000) { requestStarted.await() }
            reconnect.cancelAndJoin()
        } finally {
            releaseRequest.countDown()
        }

        assertThat(connectionFile.readBytes().contentEquals(previousConnection)).isTrue()
        assertThat(playlistFile.readBytes().contentEquals(previousPlaylist)).isTrue()
    }

    private fun newRepository(client: WebDavClient = listingClient()) =
        WebDavRepository(directory.root, { keyStore }, client)

    private fun blockWrite(file: File): File {
        val blockedWrite = File("${file.path}.new")
        assertThat(blockedWrite.mkdir()).isTrue()
        File(blockedWrite, "fixture").writeText("blocks replacement")
        return blockedWrite
    }

    private fun listingClient() = WebDavClient(OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val body = """
            <d:multistatus xmlns:d="DAV:"><d:response><d:href>${request.url.encodedPath}</d:href>
            <d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop>
            <d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response></d:multistatus>
        """.trimIndent()
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(207).message("Multi-Status")
            .body(body.toResponseBody()).build()
    }.build())

    private fun installKey(seed: Byte = 0x42) {
        val key = SecretKeySpec(ByteArray(32) { seed }, "AES")
        keyStore.setEntry(KEY_ALIAS, KeyStore.SecretKeyEntry(key), KeyStore.PasswordProtection(charArrayOf()))
    }

    private fun writeConnectionFixture(saved: LegacyConnection = connection, previewName: JsonElement? = null) {
        val contents = if (previewName == null) Json.encodeToString(saved) else {
            val fields = Json.encodeToJsonElement(saved).jsonObject
            JsonObject(fields + ("playlistName" to previewName)).toString()
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, keyStore.getKey(KEY_ALIAS, null))
        connectionFile.writeBytes(cipher.iv + cipher.doFinal(contents.encodeToByteArray()))
    }

    private fun readWithLegacyCodec(): LegacyConnection {
        val encrypted = connectionFile.readBytes()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, keyStore.getKey(KEY_ALIAS, null), GCMParameterSpec(128, encrypted.copyOfRange(0, 12)))
        return Json.decodeFromString<LegacyConnection>(cipher.doFinal(encrypted, 12, encrypted.size - 12).decodeToString())
    }

    @Serializable
    private data class LegacyConnection(val id: String, val address: String, val username: String, val password: String)

    @Implements(AtomicFile::class)
    class AtomicReplacementShadow {
        companion object {
            @JvmStatic
            @Implementation
            fun rename(source: File, target: File) {
                if (target.isDirectory) target.delete()
                try {
                    Files.move(source.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
                } catch (error: IOException) {
                    Log.e("AtomicFile", "Failed to commit test fixture", error)
                }
            }
        }
    }

    private companion object {
        const val KEY_ALIAS = "earhaven.webdav.connection"
    }
}
