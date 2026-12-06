package com.lastwave.app.data.update

import android.app.Application
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE, application = Application::class)
class ReleaseHistoryTest {
    @Test
    fun historyReadsPublishedReleasesFromMultiplePagesAndOnlyOffersVerifiedApks() = runBlocking {
        val validDigest = "sha256:${"a".repeat(64)}"
        val androidApk = "earhaven-android-universal.apk"
        val manager = manager { page ->
            when (page) {
                "1" -> Page(
                    body = """
                        [
                            {
                                "tag_name": "v6.2.0",
                                "name": null,
                                "body": "Release notes",
                                "assets": [
                                    {
                                        "name": "$androidApk",
                                        "browser_download_url": "https://github.com/wenqa1/earhaven/releases/download/v6.2.0/$androidApk",
                                        "size": 100,
                                        "digest": "$validDigest"
                                    },
                                    {
                                        "name": "$androidApk",
                                        "browser_download_url": "https://github.com/elsewhere/earhaven/releases/download/v6.2.0/$androidApk",
                                        "digest": "$validDigest"
                                    }
                                ]
                            },
                            {"tag_name": "v7.0.0", "draft": true}
                        ]
                    """.trimIndent(),
                    hasNext = true,
                )
                "2" -> Page(
                    body = """
                        [
                            {
                                "tag_name": "v6.1.0",
                                "assets": [
                                    {
                                        "name": "$androidApk",
                                        "browser_download_url": "https://github.com/wenqa1/earhaven/releases/download/v6.1.0/$androidApk",
                                        "digest": null
                                    }
                                ]
                            }
                        ]
                    """.trimIndent(),
                )
                else -> error("Unexpected release page $page")
            }
        }

        val releases = manager.loadReleaseHistory()

        assertThat(releases.map(AppRelease::tag)).containsExactly("v6.2.0", "v6.1.0").inOrder()
        val current = releases.first()
        assertThat(current.title).isEmpty()
        assertThat(current.notes).isEqualTo("Release notes")
        val asset = current.assets.single()
        assertThat(asset.digest).isEqualTo(validDigest)
        assertThat(manager.installableAsset(current, "5.3.0")).isEqualTo(asset)
        assertThat(manager.installableAsset(current, "6.2.0")).isNull()
        assertThat(manager.installableAsset(current.copy(isPrerelease = true), "5.3.0")).isNull()
        assertThat(manager.installableAsset(releases.last(), "5.3.0")).isNull()
    }

    @Test
    fun historyDistinguishesAnEmptyReleaseListFromAnHttpError() = runBlocking {
        val empty = manager { Page(body = "[]") }
        assertThat(empty.loadReleaseHistory()).isEmpty()

        val unavailable = manager { Page(code = 503) }
        assertThat(runCatching { unavailable.loadReleaseHistory() }.isFailure).isTrue()
    }

    private fun manager(responsePage: (String?) -> Page): AppUpdateManager {
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                val page = if (request.url.encodedPath.endsWith("/latest")) {
                    Page(code = 404)
                } else {
                    responsePage(request.url.queryParameter("page"))
                }
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(page.code)
                    .message("Test response")
                    .body(page.body.toResponseBody("application/json".toMediaType()))
                    .apply { if (page.hasNext) header("Link", "<${request.url}>; rel=\"next\"") }
                    .build()
            }
            .build()
        return AppUpdateManager(RuntimeEnvironment.getApplication(), client)
    }

    private data class Page(val body: String = "", val code: Int = 200, val hasNext: Boolean = false)
}
