package com.lastwave.app.data.accounts

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE, application = android.app.Application::class)
class MusicAccountClientTest {
    @Test
    fun qqUsesAdvertisedChannelAndReadsAccountPlaylistsWithHeader() = runBlocking {
        val endpoint = checkNotNull(musicAccountEndpoint("https://music.example.test/api/qq/"))
        var polls = 0
        val client = fixture { request ->
            when (request.url.encodedPath) {
                "/api/qq/login/channels" -> """{"code":200,"data":{"channels":["qq","qqmusic"],"configured":true}}"""
                "/api/qq/login/qr/key" -> {
                    assertThat(request.url.queryParameter("channel")).isEqualTo("qqmusic")
                    """{"code":200,"data":{"unikey":"synthetic-key"}}"""
                }
                "/api/qq/login/qr/create" -> """{"code":200,"data":{"qrimg":"data:image/png;base64,cXI="}}"""
                "/api/qq/login/qr/check" -> {
                    assertThat(request.header("X-QQ-Session")).isNull()
                    assertThat(request.url.queryParameter("key")).isEqualTo("synthetic-key")
                    if (polls++ == 0) """{"code":802}""" else """{"code":803,"cookie":"qqmusic_session=synthetic-session; Path=/"}"""
                }
                "/api/qq/login/status" -> {
                    assertSession(request)
                    """{"code":200,"data":{"profile":{"nickname":"测试 QQ","str_musicid":"test-uid"}}}"""
                }
                "/api/qq/user/playlist" -> {
                    assertSession(request)
                    if (request.url.queryParameter("favoriteOffset") == null) {
                        """{"code":200,"playlist":[{"tid":"123","dirname":"自己的歌单"}],"more":true,"nextFavoriteOffset":1}"""
                    } else {
                        """{"code":200,"playlist":[{"tid":"123","dirname":"自己的歌单"},{"tid":"234","title":"已收藏"}],"more":false}"""
                    }
                }
                "/api/qq/logout" -> {
                    assertSession(request)
                    """{"code":200}"""
                }
                else -> error("unexpected route")
            }
        }
        val provider = MusicAccountProvider.QQ
        val qr = client.beginQr(provider, endpoint)
        assertThat(qr.channel).isEqualTo(QrChannel.QQ_MUSIC)
        assertThat(client.pollQr(provider, endpoint, qr.key)).isEqualTo(MusicQrStatus.Scanned)
        val session = (client.pollQr(provider, endpoint, qr.key) as MusicQrStatus.Confirmed).session
        val account = client.profile(provider, session)
        assertThat(account.name).isEqualTo("测试 QQ")
        val playlists = client.playlists(provider, session, account)
        assertThat(playlists.items.map { it.name }).containsExactly("自己的歌单", "已收藏").inOrder()
        assertThat(playlists.complete).isTrue()
        client.logout(provider, session)
    }

    @Test
    fun neteaseOnlySendsRequiredCookiesToConfiguredService() = runBlocking {
        val endpoint = checkNotNull(musicAccountEndpoint("https://music.example.test"))
        val client = fixture { request ->
            when (request.url.encodedPath) {
                "/login/qr/check" -> """{"code":803,"cookie":"MUSIC_U=synthetic-music; Path=/; __csrf=synthetic-csrf; other=ignore"}"""
                "/login/status" -> {
                    assertThat(request.header("Cookie")).isEqualTo("MUSIC_U=synthetic-music; __csrf=synthetic-csrf")
                    assertThat(request.url.queryParameter("cookie")).isNull()
                    """{"data":{"code":200,"profile":{"userId":579,"nickname":"测试网易云"}}}"""
                }
                "/user/playlist" -> {
                    assertThat(request.url.queryParameter("uid")).isEqualTo("579")
                    """{"code":200,"playlist":[{"id":579,"name":"手机歌单"}],"more":false}"""
                }
                else -> error("unexpected route")
            }
        }
        val provider = MusicAccountProvider.NETEASE
        val session = (client.pollQr(provider, endpoint, "test-key") as MusicQrStatus.Confirmed).session
        val profile = client.profile(provider, session)
        assertThat(profile.name).isEqualTo("测试网易云")
        assertThat(client.playlists(provider, session, profile).items.single().name).isEqualTo("手机歌单")
    }

    @Test
    fun qrExpiryAndMissingCredentialNeverCreateSession() = runBlocking {
        val endpoint = checkNotNull(musicAccountEndpoint("https://music.example.test"))
        for ((json, reason) in listOf(
            """{"code":800}""" to MusicAccountProblem.EXPIRED,
            """{"code":800,"failureReason":"upstream-rejected"}""" to MusicAccountProblem.REJECTED,
            """{"code":803,"cookie":"Path=/"}""" to MusicAccountProblem.INVALID_RESPONSE,
        )) {
            val error = runCatching { fixture { json }.pollQr(MusicAccountProvider.QQ, endpoint, "test-key") }.exceptionOrNull()
            assertThat((error as MusicAccountException).problem).isEqualTo(reason)
        }
    }

    @Test
    fun refusesCleartextEmbeddedCredentialsAndUntrustedRedirects() = runBlocking {
        assertThat(musicAccountEndpoint("http://music.example.test")).isNull()
        assertThat(musicAccountEndpoint("https://user:pass@music.example.test")).isNull()
        assertThat(musicAccountEndpoint("https://music.example.test?token=fixture")).isNull()
        val endpoint = checkNotNull(musicAccountEndpoint("https://music.example.test"))
        var calls = 0
        val client = MusicAccountClient(OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            val request = chain.request()
            assertThat(request.url.host).isEqualTo("music.example.test")
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(302).message("Redirect")
                .header("Location", "https://other.example.test/account")
                .body("{}".toResponseBody()).build()
        }.build())
        val session = MusicAccountSession(endpoint, "synthetic-session")
        val error = runCatching { client.profile(MusicAccountProvider.QQ, session) }.exceptionOrNull()
        assertThat((error as MusicAccountException).problem).isEqualTo(MusicAccountProblem.INVALID_RESPONSE)
        assertThat(calls).isEqualTo(1)
    }

    @Test
    fun missingProfileCanBeRetriedButExplicitExpiryRequiresLogin() = runBlocking {
        val session = MusicAccountSession(checkNotNull(musicAccountEndpoint("https://music.example.test")), "synthetic-session")
        for ((body, expected) in listOf(
            """{"code":200,"data":{}}""" to MusicAccountProblem.INVALID_RESPONSE,
            """{"code":301}""" to MusicAccountProblem.EXPIRED,
            """{"data":{"code":403}}""" to MusicAccountProblem.EXPIRED,
        )) {
            val failure = runCatching { fixture { body }.profile(MusicAccountProvider.QQ, session) }.exceptionOrNull()
            assertThat((failure as MusicAccountException).problem).isEqualTo(expected)
        }
    }

    @Test
    fun failedLogoutBodyDoesNotReportRemoteLogoutSuccess() = runBlocking {
        val session = MusicAccountSession(checkNotNull(musicAccountEndpoint("https://music.example.test")), "synthetic-session")
        val failure = runCatching {
            fixture { """{"code":503}""" }.logout(MusicAccountProvider.QQ, session)
        }.exceptionOrNull()
        assertThat((failure as MusicAccountException).problem).isEqualTo(MusicAccountProblem.INVALID_RESPONSE)
    }

    private fun assertSession(request: Request) {
        assertThat(request.header("X-QQ-Session")).isEqualTo("synthetic-session")
        assertThat(request.url.queryParameter("cookie")).isNull()
    }

    private fun fixture(respond: (Request) -> String) = MusicAccountClient(OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
            .body(respond(request).toResponseBody()).build()
    }.build())
}
