package com.lastwave.app.data.webdav

import android.content.Context
import android.net.Uri
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE, application = android.app.Application::class)
class WebDavClientTest {
    @Test
    fun keepsOnlyReadableAudioAndImmediateFolders() {
        val folder = webDavRoot("https://nas.example.test:5443/dav/音频", false)
        val result = readDirectory(multiStatus(
            response(folder.encodedPath, isFolder = true),
            response("雨声/", isFolder = true, name = "夜里 &amp; 雨声"),
            response("录音%20%23%3F.wav"),
            response("录音%20%23%3F.wav"),
            response("无权限.flac", status = 404),
            response("sub/深层文件.wav"),
            response("../其他.wav"),
            response("https://external.example.test/dav/音频/文件.wav"),
            response("https://nas.example.test:5444/dav/音频/文件.wav"),
            response("/dav/音频备份/其他.wav"),
            response("假的%2F文件.wav"),
            response("notes.txt"),
        ).toResponseBody(), folder)

        assertThat(result.map(WebDavEntry::name)).containsExactly("夜里 & 雨声", "录音 #?.wav").inOrder()
        assertThat(result[0].isFolder).isTrue()
        assertThat(result[1].url.encodedPath).endsWith("%20%23%3F.wav")
    }

    @Test
    fun listsAllTracksInLargeDirectory() = runBlocking {
        val root = webDavRoot("https://nas.example.test/dav/", false)
        val entries = clientWithListing(musicDirectory(1_428)).list(root, root, authorization = null)

        assertThat(entries).hasSize(1_428)
        assertThat(entries.first().name).isEqualTo("Track 0001")
        assertThat(entries.last().name).isEqualTo("Track 1428")
    }

    @Test
    fun emptyCollectionIsValidAndNonDavResponsesFail() {
        val root = webDavRoot("https://nas.example.test/dav/", false)
        val empty = multiStatus(response("/dav/", isFolder = true))
        assertThat(readDirectory(empty.toResponseBody(), root)).isEmpty()
        for (xml in listOf(
            multiStatus(response("/dav/", isFolder = true, status = 403)),
            "<html><body>Sign in</body></html>",
            "<!DOCTYPE d:multistatus>" + empty,
            empty + "<trailing/>",
        )) {
            assertThrows(Exception::class.java) { readDirectory(xml.toResponseBody(), root) }
        }
    }

    @Test
    fun deniedDirectoryCannotBeValidatedByReadableChildren() {
        val root = webDavRoot("https://nas.example.test/dav/", false)
        val xml = multiStatus(
            response("/dav/sound.wav"),
            response("/dav/", isFolder = true, status = 403),
        )
        val denied = assertThrows(WebDavException::class.java) { readDirectory(xml.toResponseBody(), root) }
        assertThat(denied.problem).isEqualTo(WebDavProblem.AUTH)
    }

    @Test
    fun rejectsExcessivelyNestedDirectoryResponse() {
        val root = webDavRoot("https://nas.example.test/dav/", false)
        val xml = multiStatus(response("/dav/", isFolder = true), "<x>".repeat(65) + "</x>".repeat(65))
        val error = assertThrows(WebDavException::class.java) { readDirectory(xml.toResponseBody(), root) }
        assertThat(error.problem).isEqualTo(WebDavProblem.FOLDER)
    }

    @Test
    fun reportsDirectoryTooLargeWhenListingExceedsElementLimit() {
        val root = webDavRoot("https://nas.example.test/dav/", false)
        val client = clientWithListing(musicDirectory(6_300))
        val error = assertThrows(WebDavException::class.java) {
            runBlocking { client.list(root, root, authorization = null) }
        }
        assertThat(error.problem).isEqualTo(WebDavProblem.DIRECTORY_TOO_LARGE)
    }

    @Test
    fun reportsDirectoryTooLargeWhenListingExceedsByteLimit() {
        val root = webDavRoot("https://nas.example.test/dav/", false)
        val xml = multiStatus(response("/dav/", isFolder = true), " ".repeat(4 * 1024 * 1024))
        val client = clientWithListing(xml)
        val error = assertThrows(WebDavException::class.java) {
            runBlocking { client.list(root, root, authorization = null) }
        }
        assertThat(error.problem).isEqualTo(WebDavProblem.DIRECTORY_TOO_LARGE)
    }

    @Test
    fun reportsTruncatedConnectionAsStorageError() {
        val context: Context = RuntimeEnvironment.getApplication()
        val stored = File(context.noBackupFilesDir, "webdav_connection")
        stored.writeBytes(ByteArray(5))
        try {
            val error = assertThrows(WebDavException::class.java) {
                runBlocking { WebDavRepository(context).savedConnection() }
            }
            assertThat(error.problem).isEqualTo(WebDavProblem.STORAGE)
        } finally {
            stored.delete()
        }
    }

    @Test
    fun productionAddressRequiresHttpsAndSeparateCredentials() {
        for (address in listOf(
            "http://127.0.0.1:8000/dav", "http://nas.example.test/dav", "https://fixture@nas.example.test/dav/",
            "https://nas.example.test/dav/?token=fixture", "https://nas.example.test/dav%2Fa/",
        )) {
            assertThrows(WebDavException::class.java) { webDavRoot(address, false) }
        }
        assertThat(webDavRoot("http://127.0.0.1:8000/dav", true).encodedPath).isEqualTo("/dav/")
        assertThrows(WebDavException::class.java) { webDavRoot("http://nas.example.test/dav", true) }
        assertThrows(WebDavException::class.java) { webDavAuthorization("bad:user", "value") }
    }

    @Test
    fun mediaReferenceResolvesOnlyUnderItsSavedRootAndConnection() {
        val root = webDavRoot("https://nas.example.test:5443/dav/音频/", false)
        val reference = Uri.parse("$WEBDAV_SCHEME://source${root.encodedPath}雨%20%23.wav")
        val resolved = resolveWebDavMedia(root, "source", reference)
        assertThat(resolved.host).isEqualTo(root.host)
        assertThat(resolved.port).isEqualTo(5443)
        assertThat(resolved.pathSegments.last()).isEqualTo("雨 #.wav")
        for (badUrl in listOf(
            "$WEBDAV_SCHEME://other${root.encodedPath}雨.wav",
            "$WEBDAV_SCHEME://source${root.encodedPath}../雨.wav",
            "$WEBDAV_SCHEME://source${root.encodedPath}雨.wav?query=x",
            "$WEBDAV_SCHEME://source${root.encodedPath}雨.wav/",
        )) {
            assertThrows(WebDavException::class.java) { resolveWebDavMedia(root, "source", Uri.parse(badUrl)) }
        }
    }

    @Test
    fun mediaBoundaryKeepsReservedEscapesDistinctAndAcceptsEquivalentUnreservedEscapes() {
        val root = webDavRoot("https://nas.example.test/d%61v/music%3bprivate/", false)
        val matching = Uri.parse("$WEBDAV_SCHEME://source/dav/music%3Bprivate/song.wav")
        val outside = Uri.parse("$WEBDAV_SCHEME://source/dav/music;private/song.wav")
        assertThat(resolveWebDavMedia(root, "source", matching).encodedPath).endsWith("/music%3Bprivate/song.wav")
        assertThrows(WebDavException::class.java) { resolveWebDavMedia(root, "source", outside) }
    }

    private fun multiStatus(vararg responses: String): String =
        "<d:multistatus xmlns:d='DAV:'>${responses.joinToString("")}</d:multistatus>"

    private fun musicDirectory(trackCount: Int): String = multiStatus(
        response("/dav/", isFolder = true),
        *(1..trackCount).map { index ->
            val number = index.toString().padStart(4, '0')
            response(
                "/dav/track-$number.flac",
                name = "Track $number",
                extraProperties = "<d:getcontentlength>5120000</d:getcontentlength>",
            )
        }.toTypedArray(),
    )

    private fun clientWithListing(xml: String): WebDavClient = WebDavClient(
        OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(207)
                .message("Multi-Status")
                .body(xml.toResponseBody())
                .build()
        }.build(),
    )

    private fun response(
        href: String,
        isFolder: Boolean = false,
        name: String? = null,
        status: Int = 200,
        extraProperties: String = "",
    ): String {
        val collection = if (isFolder) "<d:collection/>" else ""
        val displayName = name?.let { "<d:displayname>$it</d:displayname>" }.orEmpty()
        return """<d:response><d:href>$href</d:href><d:propstat><d:prop>
            <d:resourcetype>$collection</d:resourcetype>$displayName$extraProperties
            </d:prop><d:status>HTTP/1.1 $status Status</d:status></d:propstat></d:response>"""
    }
}
