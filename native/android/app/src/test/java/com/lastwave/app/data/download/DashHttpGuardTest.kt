package com.lastwave.app.data.download

import com.google.common.truth.Truth.assertThat
import com.lastwave.app.data.addon.LoopbackHttpServer
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import io.mockk.unmockkAll
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * #110: DASH manifests and their init/media segments must stay on https.
 * Cleartext entries are skipped with a logged error instead of being fetched.
 */
class DashHttpGuardTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val manager = mockk<TrackDownloadManager>()

    @After
    fun tearDown() {
        unmockkAll()
    }

    @Test
    fun rejectsCleartextManifestAndSegmentUrls() {
        assertThat(manager.parseTidalDashManifest("http://cdn.example.test/manifest.mpd")).isNull()
        assertThat(manager.parseTidalDashManifest(dashManifest(
            initUrl = "http://cdn.example.test/init.mp4",
            mediaTemplate = "https://cdn.example.test/seg-\$Number\$.m4s",
        ))).isNull()
        assertThat(manager.parseTidalDashManifest(dashManifest(
            initUrl = "https://cdn.example.test/init.mp4",
            mediaTemplate = "http://cdn.example.test/seg-\$Number\$.m4s",
        ))).isNull()
        // Relative segments inherit a cleartext BaseURL, so they are refused too.
        assertThat(manager.parseTidalDashManifest(
            """
            <MPD mediaPresentationDuration="PT10S">
              <Period><AdaptationSet><Representation>
                <BaseURL>http://cdn.example.test/</BaseURL>
                <SegmentTemplate initialization="init.mp4" media="seg-${'$'}Number${'$'}.m4s"/>
              </Representation></AdaptationSet></Period>
            </MPD>
            """.trimIndent(),
        )).isNull()
    }

    @Test
    fun keepsHttpsManifestAndSegments() {
        val parsed = manager.parseTidalDashManifest(dashManifest(
            initUrl = "https://cdn.example.test/init.mp4",
            mediaTemplate = "https://cdn.example.test/seg-\$Number\$.m4s",
        ))

        val manifest = checkNotNull(parsed)
        assertThat(manifest.initUrl).isEqualTo("https://cdn.example.test/init.mp4")
        assertThat(manifest.mediaTemplate).isEqualTo("https://cdn.example.test/seg-\$Number\$.m4s")
        assertThat(manifest.segmentCount).isEqualTo(10)
    }

    @Test
    fun refusesCleartextSegmentDownloadBeforeAnyRequest() = runBlocking {
        val requests = AtomicInteger(0)
        val client = OkHttpClient.Builder().addInterceptor {
            requests.incrementAndGet()
            error("A cleartext DASH URL must never reach the network")
        }.build()
        try {
            every { manager.downloadClient } returns client
            every { manager.updateProgress(any()) } just runs
            val target = temp.newFile("dash-cleartext.tmp")

            val failure = assertThrows(DownloadProtocolException::class.java) {
                runBlocking {
                    manager.downloadDashSegmentsToTempFile(
                        downloadKey = "track",
                        notificationId = 1,
                        title = "Title",
                        artist = "Artist",
                        formatBadge = "FLAC",
                        initUrl = "http://cdn.example.test/init.mp4",
                        mediaTemplate = "https://cdn.example.test/seg-\$Number\$.m4s",
                        segmentCount = 2,
                        headers = emptyMap(),
                        target = target,
                    )
                }
            }

            assertThat(failure.message).contains("HTTPS")
            assertThat(failure.message).doesNotContain("cdn.example.test")
            assertThat(requests.get()).isEqualTo(0)
            assertThat(target.length()).isEqualTo(0)
        } finally {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test
    fun refusesHttpsToHttpRedirectForDashManifestAndSegments() {
        val cleartextHits = AtomicInteger(0)
        LoopbackHttpServer { socket ->
            cleartextHits.incrementAndGet()
            LoopbackHttpServer.writeHeaders(socket, 2)
            socket.getOutputStream().write("{}".toByteArray(Charsets.US_ASCII))
            socket.getOutputStream().flush()
        }.use { cleartext ->
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(302)
                    .message("Found")
                    .header("Location", "${cleartext.url}/leak")
                    .body("redirect".toResponseBody("text/plain".toMediaType()))
                    .build()
            }.build()
            try {
                every { manager.downloadClient } returns client
                every { manager.updateProgress(any()) } just runs

                // The https manifest fetch is not downgraded to the http redirect target.
                assertThat(manager.parseTidalDashManifest("https://cdn.example.test/manifest.mpd")).isNull()
                assertThat(cleartextHits.get()).isEqualTo(0)

                val target = temp.newFile("dash-redirect.tmp")
                val failure = assertThrows(DownloadProtocolException::class.java) {
                    runBlocking {
                        manager.downloadDashSegmentsToTempFile(
                            downloadKey = "track",
                            notificationId = 1,
                            title = "Title",
                            artist = "Artist",
                            formatBadge = "FLAC",
                            initUrl = "https://cdn.example.test/init.mp4",
                            mediaTemplate = "https://cdn.example.test/seg-\$Number\$.m4s",
                            segmentCount = 2,
                            headers = emptyMap(),
                            target = target,
                        )
                    }
                }

                assertThat(failure.message).contains("HTTPS")
                assertThat(failure.message).doesNotContain("cdn.example.test")
                assertThat(cleartextHits.get()).isEqualTo(0)
                assertThat(target.length()).isEqualTo(0)
            } finally {
                client.dispatcher.executorService.shutdown()
                client.connectionPool.evictAll()
            }
        }
    }

    @Test
    fun downloadsHttpsDashSegments() = runBlocking {
        val requests = CopyOnWriteArrayList<Request>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            requests += chain.request()
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(byteArrayOf(1, 2, 3).toResponseBody("video/mp4".toMediaType()))
                .build()
        }.build()
        try {
            val relaxed = mockk<TrackDownloadManager>(relaxed = true)
            every { relaxed.downloadClient } returns client
            every { relaxed.updateProgress(any()) } just runs
            val target = temp.newFile("dash-https.tmp")

            val result = relaxed.downloadDashSegmentsToTempFile(
                downloadKey = "track",
                notificationId = 1,
                title = "Title",
                artist = "Artist",
                formatBadge = "FLAC",
                initUrl = "https://cdn.example.test/init.mp4",
                mediaTemplate = "https://cdn.example.test/seg-\$Number\$.m4s",
                segmentCount = 2,
                headers = emptyMap(),
                target = target,
            )

            assertThat(result.bytesWritten).isEqualTo(9)
            assertThat(result.completedSegments).isEqualTo(2)
            assertThat(requests).hasSize(3)
            assertThat(requests.all { it.url.scheme == "https" }).isTrue()
            assertThat(target.readBytes()).hasLength(9)
        } finally {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    private fun dashManifest(initUrl: String, mediaTemplate: String): String =
        """
        <MPD mediaPresentationDuration="PT10S">
          <Period><AdaptationSet><Representation>
            <SegmentTemplate initialization="$initUrl" media="$mediaTemplate"/>
          </Representation></AdaptationSet></Period>
        </MPD>
        """.trimIndent()
}
