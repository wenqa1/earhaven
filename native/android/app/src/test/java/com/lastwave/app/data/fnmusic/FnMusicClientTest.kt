package com.lastwave.app.data.fnmusic

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertThrows
import org.junit.Test
import javax.net.ssl.SSLHandshakeException

class FnMusicClientTest {
    private val origin = fnMusicOrigin("https://nas.example.test:5667/music")
    private val session = FnMusicSession(
        FnMusicConnection("connection-one", origin.toString(), "Test listener"),
        "fixture-session-token",
    )

    @Test
    fun requiresExplicitHttpsAndAFixedMusicEndpoint() {
        assertThat(origin.toString()).isEqualTo("https://nas.example.test:5667/")
        for (invalid in listOf(
            "nas.example.test",
            "http://nas.example.test",
            "https://name@nas.example.test",
            "https://nas.example.test/music?token=fixture",
            "https://nas.example.test/music#fragment",
            "https://nas.example.test/other",
        )) {
            assertThat(assertThrows(FnMusicException::class.java) { fnMusicOrigin(invalid) }.problem)
                .isEqualTo(FnMusicProblem.ADDRESS)
        }
    }

    @Test
    fun sendsPasswordOnlyAsADigestAndUsesTheSessionForReadOnlyRequests() = runBlocking {
        val client = client { chain ->
            val request = chain.request()
            val body = when (request.url.encodedPath) {
                "/music/api/v1/sys/config" -> {
                    assertThat(request.header("Authorization")).isNull()
                    assertThat(request.header("Cookie")).isNull()
                    """{"code":0,"data":{"serverGUID":"fixture-server"}}"""
                }
                "/music/api/v1/user/password-login" -> {
                    assertThat(request.method).isEqualTo("POST")
                    assertThat(request.header("Authorization")).isNull()
                    assertThat(request.header("Cookie")).isNull()
                    assertThat(request.header("authx")).isNull()
                    val buffer = Buffer()
                    checkNotNull(request.body).writeTo(buffer)
                    val payload = Json.parseToJsonElement(buffer.readUtf8()).jsonObject
                    assertThat(payload.getValue("password").jsonPrimitive.content)
                        .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
                    assertThat(payload.getValue("deviceId").jsonPrimitive.content).isEqualTo("fixture-device")
                    """{"code":0,"data":{"userToken":"fixture-session-token"}}"""
                }
                "/music/api/v1/user/me" -> {
                    assertThat(request.header("Authorization")).isEqualTo(session.token)
                    assertThat(request.header("Cookie")).isEqualTo("music-token=${session.token}")
                    """{"code":0,"data":{"name":"Test listener"}}"""
                }
                "/music/api/v1/playlist/list" -> {
                    assertThat(request.header("Authorization")).isEqualTo(session.token)
                    """{"code":0,"data":{"list":[{"guid":"playlist-one","name":"Rain"}]}}"""
                }
                "/music/api/v1/track/list", "/music/api/v1/track/playlist-detail/list" -> {
                    assertThat(request.header("Authorization")).isEqualTo(session.token)
                    val isPlaylist = request.url.encodedPath.endsWith("/playlist-detail/list")
                    assertThat(request.url.queryParameter("page")).isEqualTo("2")
                    assertThat(request.url.queryParameter("size")).isEqualTo("50")
                    assertThat(request.url.queryParameter("playlistGUID")).isEqualTo(if (isPlaylist) "playlist-one" else null)
                    assertThat(request.url.queryParameter("sort"))
                        .isEqualTo(if (isPlaylist) "trackAddedAt,desc" else "createdAt,desc")
                    """{
                        "code":0,
                        "data":{"total":52,"list":[
                            {"guid":"track-one","title":"Rain","artists":[{"name":"Listener"}],"album":{"name":"Evening"},"duration":74000},
                            {"guid":"cue-one","title":"Suite","isCue":true}
                        ]}
                    }""".trimIndent()
                }
                else -> error("Unexpected fixture endpoint: ${request.url.encodedPath}")
            }
            response(request, body = body.toResponseBody())
        }

        client.verifyServer(origin)
        assertThat(client.signIn(origin, "test-user", "abc", "fixture-device")).isEqualTo(session.token)
        assertThat(client.accountName(origin, session.token)).isEqualTo("Test listener")
        assertThat(client.playlists(session)).containsExactly(FnMusicPlaylist("playlist-one", "Rain"))
        for (playlistId in listOf(null, "playlist-one")) {
            val page = client.tracks(session, playlistId, page = 2)
            assertThat(page.total).isEqualTo(52)
            assertThat(page.tracks).containsExactly(
                FnMusicTrack("track-one", "Rain", "Listener", "Evening", 74000),
                FnMusicTrack("cue-one", "Suite", "", null, null, isCue = true),
            ).inOrder()
        }
    }

    @Test
    fun distinguishesAuthTlsAndBoundedResponseFailures() {
        fun playlistsError(intercept: (Interceptor.Chain) -> Response): FnMusicException =
            assertThrows(FnMusicException::class.java) { runBlocking { client(intercept).playlists(session) } }

        val expired = playlistsError { response(it.request(), body = """{"code":99999}""".toResponseBody()) }
        val unauthorized = playlistsError { response(it.request(), code = 401) }
        val redirect = playlistsError {
            response(it.request(), code = 302, location = "https://redirect.example.test/replacement")
        }
        val tls = playlistsError { throw SSLHandshakeException("fixture certificate exception") }
        val html = playlistsError { response(it.request(), body = "<html>fixture</html>".toResponseBody()) }
        val tooLarge = playlistsError {
            response(it.request(), body = (" ".repeat(2 * 1024 * 1024) + "{}").toResponseBody())
        }

        assertThat(expired.problem).isEqualTo(FnMusicProblem.AUTH)
        assertThat(unauthorized.problem).isEqualTo(FnMusicProblem.AUTH)
        assertThat(redirect.problem).isEqualTo(FnMusicProblem.SERVER)
        assertThat(tls.problem).isEqualTo(FnMusicProblem.NETWORK)
        assertThat(tls.cause).isNull()
        assertThat(html.problem).isEqualTo(FnMusicProblem.SERVER)
        assertThat(tooLarge.problem).isEqualTo(FnMusicProblem.SERVER)
    }

    @Test
    fun restrictsMediaToItsExactHttpsTargetAndRequiresSeekRanges() {
        val client = client { chain ->
            val request = chain.request()
            assertThat(request.header("Authorization")).isEqualTo(session.token)
            assertThat(request.header("Cookie")).isEqualTo("music-token=${session.token}")
            assertThat(request.header("Range")).isEqualTo("bytes=5-")
            response(
                request,
                code = 206,
                contentRange = if (request.url.queryParameter("guid") == "correct") "Bytes 5-7/8" else "bytes 0-2/8",
                body = "abc".toResponseBody("audio/flac".toMediaType()),
            )
        }
        fun callFor(trackId: String): Call {
            val target = client.streamUrl(session, trackId)
            return client.mediaCalls(target, session.token).newCall(
                Request.Builder().url(target).header("Range", "bytes=5-").build(),
            )
        }
        callFor("correct").execute().use {
            assertThat(it.header("Content-Range")).isEqualTo("bytes 5-7/8")
            assertThat(it.body?.string()).isEqualTo("abc")
        }
        val badRange = assertThrows(FnMusicException::class.java) { callFor("incorrect").execute() }
        assertThat(badRange.problem).isEqualTo(FnMusicProblem.SERVER)

        val target = client.streamUrl(session, "correct")
        val redirected = target.newBuilder().host("redirect.example.test").build()
        val crossOrigin = assertThrows(FnMusicException::class.java) {
            client.mediaCalls(target, session.token).newCall(Request.Builder().url(redirected).build())
        }
        assertThat(crossOrigin.problem).isEqualTo(FnMusicProblem.ADDRESS)
    }

    @Test
    fun encodesCookieValuesWithoutInterpretingTokenPunctuationAsCookieFields() = runBlocking {
        val token = "test+token/=/;example"
        val client = client { chain ->
            val request = chain.request()
            assertThat(request.header("Authorization")).isEqualTo(token)
            assertThat(request.header("Cookie")).isEqualTo("music-token=test%2Btoken%2F%3D%2F%3Bexample")
            response(request, body = """{"code":0,"data":{"name":"Listener"}}""".toResponseBody())
        }

        assertThat(client.accountName(origin, token)).isEqualTo("Listener")
    }

    private fun client(intercept: (Interceptor.Chain) -> Response): FnMusicClient =
        FnMusicClient(OkHttpClient.Builder().addInterceptor(intercept).build())

    private fun response(
        request: Request,
        code: Int = 200,
        body: ResponseBody = "".toResponseBody(),
        location: String? = null,
        contentRange: String? = null,
    ): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("Test response")
        .body(body)
        .apply {
            if (location != null) header("Location", location)
            if (contentRange != null) header("Content-Range", contentRange)
        }
        .build()
}
