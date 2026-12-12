package com.lastwave.app.data.plugin

import android.content.Context
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * #110: the playback-time segmented DASH path must never fetch its generated
 * MPD, init segment or media chunks over cleartext HTTP.
 *
 * The provider supplies a [SegmentedStreamDescriptor]; [SegmentedDashBridge]
 * writes an MPD to the cache whose `<BaseURL>` is that stream's base URL, and
 * ExoPlayer resolves and fetches it through the player's DataSource. Both the
 * generation boundary and the DASH DataSource wrapper are covered here.
 */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class SegmentedDashHttpsGuardTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var cacheDir: File
    private lateinit var bridge: SegmentedDashBridge

    @Before
    fun setUp() {
        cacheDir = temp.newFolder("cache")
        val context = mockk<Context>()
        every { context.cacheDir } returns cacheDir
        bridge = SegmentedDashBridge(context)
    }

    @Test
    fun rejectsCleartextBaseUrlInGeneratedManifest() {
        val failure = assertThrows(DashHttpsRequiredException::class.java) {
            SegmentedMpdBuilder.build(descriptor("http://cdn.example.test/audio/"))
        }

        assertThat(failure.message).contains("HTTPS")
        assertThat(failure.message).doesNotContain("cdn.example.test")
    }

    @Test
    fun rejectsCleartextBaseUrlRegardlessOfCaseOrLeadingWhitespace() {
        for (baseUrl in listOf(
            "HTTP://cdn.example.test/audio/",
            "  http://cdn.example.test/audio/",
        )) {
            assertThrows(DashHttpsRequiredException::class.java) {
                SegmentedMpdBuilder.build(descriptor(baseUrl))
            }
        }
    }

    @Test
    fun keepsHttpsBaseUrlInGeneratedManifest() {
        val xml = SegmentedMpdBuilder.build(descriptor("https://cdn.example.test/audio/"))

        assertThat(xml).contains("<BaseURL>https://cdn.example.test/audio/</BaseURL>")
    }

    @Test
    fun keepsLocalOfflineBaseUrlInGeneratedManifest() {
        val xml = SegmentedMpdBuilder.build(
            descriptor("https://ignored.example.test/audio/"),
            baseUrlOverride = "file:///data/user/0/app/cache/track.m4a",
        )

        assertThat(xml).contains("<BaseURL>file:///data/user/0/app/cache/track.m4a</BaseURL>")
    }

    @Test
    fun bridgeRejectsCleartextStreamingBaseAndWritesNoManifest() {
        val failure = assertThrows(DashHttpsRequiredException::class.java) {
            bridge.toMediaItem(descriptor("http://cdn.example.test/audio/"), "Title", "Artist", null, null)
        }

        assertThat(failure.message).doesNotContain("cdn.example.test")
        assertThat(File(cacheDir, "segdrm_mpd").exists()).isFalse()
    }

    @Test
    fun bridgeKeepsHttpsStreamingBase() {
        val uri = bridge.mpdUri(descriptor("https://cdn.example.test/audio/"))
        val file = File(requireNotNull(uri.path))

        assertThat(file.isFile).isTrue()
        assertThat(file.readText()).contains("<BaseURL>https://cdn.example.test/audio/</BaseURL>")
    }

    @Test
    fun bridgeKeepsLocalOfflineBase() {
        val uri = bridge.mpdUriForBase(
            descriptor("https://ignored.example.test/audio/"),
            "file:///data/user/0/app/cache/track.m4a",
        )
        val file = File(requireNotNull(uri.path))

        assertThat(file.readText()).contains("<BaseURL>file:///data/user/0/app/cache/track.m4a</BaseURL>")
    }

    @Test
    fun rejectsInlineManifestWithCleartextUrlNodes() {
        val cleartextBase = manifestXml(baseUrl = "http://cdn.example.test/audio/")
        val baseFailure = assertThrows(DashHttpsRequiredException::class.java) {
            bridge.mpdUriForBase(descriptor("data:"), dataDashUrl(cleartextBase))
        }
        assertThat(baseFailure.message).doesNotContain("cdn.example.test")

        val cleartextMedia = manifestXml(
            baseUrl = "https://cdn.example.test/audio/",
            media = "http://cdn.example.test/seg-\$Number\$.m4s",
        )
        assertThrows(DashHttpsRequiredException::class.java) {
            bridge.mpdUriForBase(descriptor("data:"), cleartextMedia)
        }

        val cleartextInit = manifestXml(
            baseUrl = "https://cdn.example.test/audio/",
            initialization = "http://cdn.example.test/init.mp4",
            media = "https://cdn.example.test/seg-\$Number\$.m4s",
        )
        assertThrows(DashHttpsRequiredException::class.java) {
            bridge.mpdUriForBase(descriptor("data:"), cleartextInit)
        }
    }

    @Test
    fun rejectsCleartextUrlsHiddenInEntitiesOrCdataOrComments() {
        for (baseUrl in listOf(
            "http&#58;//cdn.example.test/audio/",
            "http&#x3A;//cdn.example.test/audio/",
            "<![CDATA[http://cdn.example.test/audio/]]>",
            "<!--hidden-->http://cdn.example.test/audio/",
        )) {
            val xml = manifestXml(baseUrl = baseUrl)
            assertThrows(DashHttpsRequiredException::class.java) {
                bridge.mpdUriForBase(descriptor("data:"), dataDashUrl(xml))
            }
        }
    }

    @Test
    fun rejectsCleartextLocationAndPrefixedBaseUrl() {
        val location = manifestXml(baseUrl = "https://cdn.example.test/audio/")
            .replace("</MPD>", "<Location>http://cdn.example.test/</Location></MPD>")
        assertThrows(DashHttpsRequiredException::class.java) {
            bridge.mpdUriForBase(descriptor("data:"), dataDashUrl(location))
        }

        val prefixed = manifestXml(baseUrl = "http://cdn.example.test/audio/")
            .replace("<MPD ", "<MPD xmlns:dash=\"urn:mpeg:dash:schema:mpd:2011\" ")
            .replace("<BaseURL>", "<dash:BaseURL>")
            .replace("</BaseURL>", "</dash:BaseURL>")
        assertThrows(DashHttpsRequiredException::class.java) {
            bridge.mpdUriForBase(descriptor("data:"), dataDashUrl(prefixed))
        }
    }

    @Test
    fun allowsInlineHttpsManifestWithoutTrippingOnSchemaNamespace() {
        val xml = manifestXml(baseUrl = "https://cdn.example.test/audio/")
        assertThat(xml).contains("http://www.w3.org/2001/XMLSchema-instance")
        val plainXmlUri = bridge.mpdUriForBase(descriptor("data:"), xml)
        assertThat(File(requireNotNull(plainXmlUri.path)).readText())
            .contains("<BaseURL>https://cdn.example.test/audio/</BaseURL>")

        val dataUri = bridge.mpdUriForBase(descriptor("data:"), dataDashUrl(xml))
        assertThat(File(requireNotNull(dataUri.path)).readText())
            .contains("<BaseURL>https://cdn.example.test/audio/</BaseURL>")
    }

    @Test
    fun dashDataSourceRefusesCleartextBeforeDelegateOpen() {
        val delegate = mockk<DataSource.Factory>()
        val upstream = mockk<DataSource>()
        every { delegate.createDataSource() } returns upstream
        val guarded = SegmentedDashHttpsGuard.httpsOnlyDataSourceFactory(delegate).createDataSource()

        val failure = assertThrows(DashHttpsRequiredException::class.java) {
            guarded.open(DataSpec(Uri.parse("http://cdn.example.test/seg-1.m4s")))
        }

        assertThat(failure.message).doesNotContain("cdn.example.test")
        verify(exactly = 0) { upstream.open(any()) }
    }

    @Test
    fun dashDataSourcePassesHttpsThrough() {
        val delegate = mockk<DataSource.Factory>()
        val upstream = mockk<DataSource>()
        every { delegate.createDataSource() } returns upstream
        every { upstream.open(any()) } returns 1024L
        val guarded = SegmentedDashHttpsGuard.httpsOnlyDataSourceFactory(delegate).createDataSource()

        assertThat(guarded.open(DataSpec(Uri.parse("https://cdn.example.test/seg-1.m4s"))))
            .isEqualTo(1024L)
        verify(exactly = 1) { upstream.open(any()) }
    }

    @Test
    fun cleartextFailureIsDetectedThroughWrappingCauses() {
        val wrapped = IllegalStateException("outer", RuntimeException(DashHttpsRequiredException()))

        assertThat(SegmentedDashHttpsGuard.isHttpsRequiredFailure(wrapped)).isTrue()
        assertThat(SegmentedDashHttpsGuard.isHttpsRequiredFailure(IllegalStateException("other"))).isFalse()
    }

    @Test
    fun cleartextUrlDetectionCoversSchemesAndLocalSources() {
        assertThat(SegmentedDashHttpsGuard.isCleartextUrl("http://cdn.example.test/a")).isTrue()
        assertThat(SegmentedDashHttpsGuard.isCleartextUrl("HTTP:cdn.example.test/a")).isTrue()
        assertThat(SegmentedDashHttpsGuard.isCleartextUrl("  http://cdn.example.test/a")).isTrue()
        assertThat(SegmentedDashHttpsGuard.isCleartextUrl("https://cdn.example.test/a")).isFalse()
        assertThat(SegmentedDashHttpsGuard.isCleartextUrl("HTTPS://cdn.example.test/a")).isFalse()
        assertThat(SegmentedDashHttpsGuard.isCleartextUrl("file:///data/cache/a.m4a")).isFalse()
        assertThat(SegmentedDashHttpsGuard.isCleartextUrl("content://media/external/audio/1")).isFalse()
        assertThat(SegmentedDashHttpsGuard.isCleartextUrl(null)).isFalse()
    }

    private fun descriptor(baseUrl: String) = SegmentedStreamDescriptor(
        trackId = "track-1",
        stream = SegmentedStreamRef(
            quality = "HD",
            baseUrl = baseUrl,
            initializationRange = "0-999",
            segments = listOf(SegmentedChunkRef(index = 0, range = "1000-1999")),
        ),
    )

    private fun manifestXml(
        baseUrl: String,
        initialization: String? = null,
        media: String? = null,
    ): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>")
        append("<MPD xmlns=\"urn:mpeg:dash:schema:mpd:2011\" ")
        append("xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" type=\"static\">")
        append("<Period><AdaptationSet mimeType=\"audio/mp4\" contentType=\"audio\">")
        append("<Representation id=\"HD\" codecs=\"flac\" bandwidth=\"100000\">")
        append("<BaseURL>").append(baseUrl).append("</BaseURL>")
        if (initialization != null || media != null) {
            append("<SegmentTemplate")
            initialization?.let { append(" initialization=\"").append(it).append('"') }
            media?.let { append(" media=\"").append(it).append('"') }
            append("/>")
        } else {
            append("<SegmentList timescale=\"1000\" duration=\"10000\">")
            append("<Initialization range=\"0-999\"/>")
            append("<SegmentURL mediaRange=\"1000-1999\"/>")
            append("</SegmentList>")
        }
        append("</Representation></AdaptationSet></Period></MPD>")
    }

    private fun dataDashUrl(xml: String): String =
        "data:application/dash+xml;base64," +
            android.util.Base64.encodeToString(xml.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP)
}
