package com.lastwave.app.data.update

import android.app.Application
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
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
        assertThat(manager.installableAsset(current, "6.2.0-preview.1")).isEqualTo(asset)
        assertThat(manager.installableAsset(current.copy(tag = "v6.2.0-preview.1"), "6.2.0")).isNull()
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

    @Test
    fun closingUpdateCancelsTheCurrentTransferBeforeTheDialogRerenders() = runBlocking {
        val application = RuntimeEnvironment.getApplication()
        shadowOf(application.packageManager).setCanRequestPackageInstalls(true)
        val started = CompletableDeferred<Call>()
        val finishResponse = CountDownLatch(1)
        val app = "earhaven-android-universal.apk"
        val update = updatePage("99.0.0", app)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val page = when {
                request.url.encodedPath.endsWith("/latest") -> update
                request.url.encodedPath.endsWith("/$app") -> {
                    started.complete(chain.call())
                    check(finishResponse.await(15, TimeUnit.SECONDS))
                    Page(body = "a")
                }
                else -> error("Unexpected request")
            }
            response(request, page)
        }.build()
        val manager = AppUpdateManager(application, client)
        val asset = requireNotNull(withTimeout(5_000) {
            manager.updateInfo.first { it.showDialog && it.isUpdateAvailable }.downloadAsset
        })

        try {
            manager.startUpdate(application, asset)
            assertThat(manager.updateDownload.value.progress).isEqualTo(0)
            val transfer = withTimeout(15_000) { started.await() }
            manager.closeUpdateDialog("98.0.0", asset, skipVersion = true)
            assertThat(manager.updateInfo.value.showDialog).isTrue()
            assertThat(transfer.isCanceled()).isFalse()
            manager.closeUpdateDialog("99.0.0", asset, skipVersion = false)

            assertThat(manager.updateInfo.value.showDialog).isFalse()
            assertThat(transfer.isCanceled()).isTrue()
            finishResponse.countDown()
            withTimeout(15_000) {
                manager.updateDownload.first { !it.isBusy }
            }
            assertThat(manager.updateDownload.value.error).isNull()
            assertThat(manager.updateDownload.value.readyToInstall).isFalse()
        } finally {
            finishResponse.countDown()
        }
    }

    @Test
    fun openingHistoryCancelsTheDialogTransferEvenWhenTheHistoryRequestFails() = runBlocking {
        val application = RuntimeEnvironment.getApplication()
        shadowOf(application.packageManager).setCanRequestPackageInstalls(true)
        val app = "earhaven-android-universal.apk"
        val started = CompletableDeferred<Call>()
        val finishResponse = CountDownLatch(1)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val page = when {
                request.url.encodedPath.endsWith("/latest") -> updatePage("99.0.0", app)
                request.url.encodedPath.endsWith("/$app") -> {
                    started.complete(chain.call())
                    check(finishResponse.await(15, TimeUnit.SECONDS))
                    Page(body = "a")
                }
                else -> Page(code = 503)
            }
            response(request, page)
        }.build()
        val manager = AppUpdateManager(application, client)
        val asset = requireNotNull(withTimeout(5_000) {
            manager.updateInfo.first { it.showDialog }.downloadAsset
        })

        try {
            manager.startUpdate(application, asset)
            val transfer = withTimeout(15_000) { started.await() }

            manager.showReleaseHistory()

            assertThat(manager.releaseHistoryVisible.value).isTrue()
            assertThat(manager.updateInfo.value.showDialog).isFalse()
            assertThat(transfer.isCanceled()).isTrue()
            assertThat(runCatching { manager.loadReleaseHistory() }.isFailure).isTrue()
            finishResponse.countDown()
            val stopped = withTimeout(5_000) { manager.updateDownload.first { !it.isBusy } }
            assertThat(stopped.error).isNull()
            assertThat(stopped.readyToInstall).isFalse()
        } finally {
            manager.cancelDownload()
            finishResponse.countDown()
        }
    }

    @Test
    fun refreshingAnOpenUpdateCancelsTheTransferForTheReplacedRelease() = runBlocking {
        val application = RuntimeEnvironment.getApplication()
        shadowOf(application.packageManager).setCanRequestPackageInstalls(true)
        val app = "earhaven-android-universal.apk"
        val latest = AtomicReference(updatePage("99.0.0", app))
        val started = CompletableDeferred<Call>()
        val finishResponse = CountDownLatch(1)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val page = when {
                request.url.encodedPath.endsWith("/latest") -> latest.get()
                request.url.encodedPath.endsWith("/$app") -> {
                    started.complete(chain.call())
                    check(finishResponse.await(15, TimeUnit.SECONDS))
                    Page(body = "a")
                }
                else -> error("Unexpected request")
            }
            response(request, page)
        }.build()
        val manager = AppUpdateManager(application, client)
        val original = withTimeout(5_000) { manager.updateInfo.first { it.showDialog } }
        val asset = requireNotNull(original.downloadAsset)

        try {
            manager.startUpdate(application, asset)
            val transfer = withTimeout(15_000) { started.await() }

            assertThat(transfer.isCanceled()).isFalse()

            latest.set(updatePage("99.1.0", app))
            manager.checkForUpdate(isSilent = true)
            val replacement = withTimeout(5_000) {
                manager.updateInfo.first { !it.isChecking && it.latestVersion == "99.1.0" }
            }
            assertThat(replacement.showDialog).isTrue()
            assertThat(replacement.downloadAsset).isNotEqualTo(asset)
            assertThat(transfer.isCanceled()).isTrue()

            finishResponse.countDown()
            val stopped = withTimeout(5_000) { manager.updateDownload.first { !it.isBusy } }
            assertThat(stopped.error).isNull()
            assertThat(stopped.readyToInstall).isFalse()
        } finally {
            manager.cancelDownload()
            finishResponse.countDown()
        }
    }

    private fun updatePage(version: String, app: String) = Page(
        body = """{
            "tag_name":"v$version",
            "assets":[{
                "name":"$app",
                "browser_download_url":"https://github.com/wenqa1/earhaven/releases/download/v$version/$app",
                "size":1,
                "digest":"sha256:${"a".repeat(64)}"
            }]
        }""".trimIndent(),
    )

    private fun manager(responsePage: (String?) -> Page): AppUpdateManager {
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                val page = if (request.url.encodedPath.endsWith("/latest")) {
                    Page(code = 404)
                } else {
                    responsePage(request.url.queryParameter("page"))
                }
                response(request, page)
            }
            .build()
        return AppUpdateManager(RuntimeEnvironment.getApplication(), client)
    }

    private fun response(request: okhttp3.Request, page: Page) = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(page.code)
        .message("Test response")
        .body(page.body.toResponseBody("application/json".toMediaType()))
        .apply { if (page.hasNext) header("Link", "<${request.url}>; rel=\"next\"") }
        .build()

    private data class Page(val body: String = "", val code: Int = 200, val hasNext: Boolean = false)
}
