package com.lastwave.app.data.fnmusic

import android.app.Application
import android.net.Uri
import androidx.media3.datasource.DataSpec
import com.google.common.truth.Truth.assertThat
import com.lastwave.app.data.webdav.WebDavRepositoryTest.AtomicReplacementShadow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.security.KeyStore
import javax.crypto.KeyGenerator

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [33],
    manifest = Config.NONE,
    application = Application::class,
    shadows = [AtomicReplacementShadow::class],
)
class FnMusicRepositoryTest {
    @get:Rule val directory = TemporaryFolder()
    private val keyStore = KeyStore.getInstance("PKCS12").apply { load(null) }
    private val deviceIds = mutableListOf<String>()
    private val token = "fixture-local-session"
    private var logoutAttempts = 0

    @Test
    fun keepsOnlyAnEncryptedSessionAndPreservesDeviceIdUntilFullReset() = runBlocking {
        val repository = repository()
        val first = repository.connect("https://nas.example.test:5667", "listener", "abc")
        val recovered = repository()
        assertThat(recovered.connection()).isEqualTo(first)
        assertThat(first.address).isEqualTo("https://nas.example.test:5667")
        assertThat(first.displayName).isEqualTo("Listener")
        assertThat(File(directory.root, "fn_music_session").readBytes().decodeToString()).doesNotContain(token)
        assertThat(recovered.playlists()).containsExactly(FnMusicPlaylist("playlist-one", "Rain"))

        recovered.disconnect()
        assertThat(logoutAttempts).isEqualTo(1)
        assertThat(repository.connection()).isNull()
        assertThat(keyStore.aliases().hasMoreElements()).isFalse()
        assertThat(repository.connect(first.address, "listener", "abc").id).isNotEqualTo(first.id)
        assertThat(deviceIds).hasSize(2)
        assertThat(deviceIds[0]).isEqualTo(deviceIds[1])

        repository.clear()
        assertThat(logoutAttempts).isEqualTo(1)
        assertThat(repository.connection()).isNull()
        repository.connect(first.address, "listener", "abc")
        assertThat(deviceIds[2]).isNotEqualTo(deviceIds[1])
    }

    @Test
    fun mediaResolvesAtOpenAndNeverReportsTheNasUrlOrReusesAnOldConnection() = runBlocking {
        val repository = repository()
        val connection = repository.connect("https://nas.example.test:5667", "listener", "abc")
        val reference = connection.reference("track-one")
        val factory = repository.mediaDataSourceFactory()
        val spec = DataSpec.Builder()
            .setUri(reference)
            .setPosition(5)
            .setHttpRequestHeaders(mapOf("Authorization" to "caller-token", "Cookie" to "caller-cookie"))
            .build()
        val media = factory.createDataSource()
        try {
            assertThat(media.open(spec)).isEqualTo(3L)
            assertThat(media.uri).isEqualTo(Uri.parse(reference))
            val bytes = ByteArray(3)
            assertThat(media.read(bytes, 0, bytes.size)).isEqualTo(3)
            assertThat(bytes.decodeToString()).isEqualTo("abc")
        } finally {
            media.close()
        }
        assertThat(media.uri).isNull()

        val injected = DataSpec.Builder().setUri("$reference?guid=other").build()
        val invalid = assertThrows(FnMusicException::class.java) { factory.createDataSource().open(injected) }
        assertThat(invalid.problem).isEqualTo(FnMusicProblem.ADDRESS)

        val replacement = repository.connect(connection.address, "listener", "abc")
        assertThat(replacement.id).isNotEqualTo(connection.id)
        assertThat(repository.connection()).isEqualTo(replacement)
        val stale = assertThrows(FnMusicException::class.java) { factory.createDataSource().open(spec) }
        assertThat(stale.problem).isEqualTo(FnMusicProblem.ADDRESS)
        repository.clear()
        val missing = assertThrows(FnMusicException::class.java) { factory.createDataSource().open(spec) }
        assertThat(missing.problem).isEqualTo(FnMusicProblem.AUTH)
    }

    @Test
    fun playbackQueueIsEncryptedWithTheSessionKeyAndRemovedOnSignOut() = runBlocking {
        val repository = repository()
        repository.connect("https://nas.example.test:5667", "listener", "abc")
        val queue = """
            {"version":2,"queue":[{"title":"Rain","artist":"Listener",
            "playbackUrl":"earhaven-fnmusic://connection/track-one","durationMs":210000}],
            "currentIndex":0,"positionMs":30000}
        """.trimIndent()

        repository.savePlaybackQueue(queue)

        val raw = File(directory.root, "fn_music_queue").readBytes().decodeToString()
        assertThat(raw).doesNotContain("Rain")
        assertThat(raw).doesNotContain("earhaven-fnmusic")
        assertThat(repository().loadPlaybackQueue()).isEqualTo(queue)

        repository.disconnect()
        assertThat(repository().loadPlaybackQueue()).isNull()
        assertThat(File(directory.root, "fn_music_queue").exists()).isFalse()
    }

    @Test
    fun damagedQueueRecordIsDroppedWithoutTouchingTheSavedSession() = runBlocking {
        val repository = repository()
        val connection = repository.connect("https://nas.example.test:5667", "listener", "abc")
        File(directory.root, "fn_music_queue").writeBytes(byteArrayOf(1, 2, 3, 4))

        val damaged = assertThrows(FnMusicException::class.java) { repository.loadPlaybackQueue() }
        assertThat(damaged.problem).isEqualTo(FnMusicProblem.STORAGE)
        repository.clearPlaybackQueue()
        assertThat(File(directory.root, "fn_music_queue").exists()).isFalse()
        assertThat(repository.connection()).isEqualTo(connection)
    }

    @Test
    fun savedQueueIsKeptWhenTheSessionDisappearsAndPlaybackAsksToSignInAgain() = runBlocking {
        val repository = repository()
        val connection = repository.connect("https://nas.example.test:5667", "listener", "abc")
        val queue = """{"version":2,"queue":[],"currentIndex":0,"positionMs":9000}"""
        repository.savePlaybackQueue(queue)

        // Simulate an unreadable/cleared session while the queue record stays.
        File(directory.root, "fn_music_session").delete()

        assertThat(repository.connection()).isNull()
        assertThat(repository.loadPlaybackQueue()).isEqualTo(queue)
        val missingSession = assertThrows(FnMusicException::class.java) {
            repository.mediaDataSourceFactory().createDataSource()
                .open(DataSpec.Builder().setUri(connection.reference("track-one")).build())
        }
        assertThat(missingSession.problem).isEqualTo(FnMusicProblem.AUTH)
    }

    @Test
    fun clearingAllSavedDataDeletesTheQueueRecord() = runBlocking {
        val repository = repository()
        repository.connect("https://nas.example.test:5667", "listener", "abc")
        repository.savePlaybackQueue("""{"version":2,"queue":[],"currentIndex":0,"positionMs":0}""")
        assertThat(File(directory.root, "fn_music_queue").exists()).isTrue()

        repository.clear()

        assertThat(File(directory.root, "fn_music_queue").exists()).isFalse()
        assertThat(repository.loadPlaybackQueue()).isNull()
    }

    private fun repository(): FnMusicRepository {
        val storage = FnMusicStorage(directory.root, { keyStore }, keyPassword = charArrayOf()) {
            KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().also {
                keyStore.setEntry(
                    "earhaven_fn_music_session",
                    KeyStore.SecretKeyEntry(it),
                    KeyStore.PasswordProtection(charArrayOf()),
                )
            }
        }
        val client = FnMusicClient(OkHttpClient.Builder().addInterceptor(::respond).build())
        return FnMusicRepository(storage, client)
    }

    private fun respond(chain: Interceptor.Chain): Response {
        val request = chain.request()
        assertThat(request.url.host).isEqualTo("nas.example.test")
        assertThat(request.url.isHttps).isTrue()
        val cookieExpected = if (request.header("Authorization") == token) "music-token=$token" else null
        assertThat(request.header("Cookie")).isEqualTo(cookieExpected)
        val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
        val body: ResponseBody = when (request.url.encodedPath) {
            "/music/api/v1/sys/config" -> """{"code":0,"data":{"serverGUID":"fixture"}}""".toResponseBody()
            "/music/api/v1/user/password-login" -> {
                val body = Buffer()
                checkNotNull(request.body).writeTo(body)
                deviceIds += Json.parseToJsonElement(body.readUtf8()).jsonObject.getValue("deviceId").jsonPrimitive.content
                """{"code":0,"data":{"userToken":"$token"}}""".toResponseBody()
            }
            "/music/api/v1/user/me" -> {
                assertThat(request.header("Authorization")).isEqualTo(token)
                """{"code":0,"data":{"name":"Listener"}}""".toResponseBody()
            }
            "/music/api/v1/playlist/list" -> {
                assertThat(request.header("Authorization")).isEqualTo(token)
                """{"code":0,"data":{"list":[{"guid":"playlist-one","name":"Rain"}]}}""".toResponseBody()
            }
            "/music/api/v1/user/logout" -> {
                assertThat(request.header("Authorization")).isEqualTo(token)
                logoutAttempts++
                throw IOException("Fixture offline")
            }
            "/music/api/v1/track/stream" -> {
                assertThat(request.header("Authorization")).isEqualTo(token)
                assertThat(request.header("Range")).isEqualTo("bytes=5-")
                assertThat(request.url.queryParameter("guid")).isEqualTo("track-one")
                response.code(206).header("Content-Range", "bytes 5-7/8")
                "abc".toResponseBody("audio/flac".toMediaType())
            }
            else -> error("Unexpected endpoint")
        }
        return response.body(body).build()
    }
}
