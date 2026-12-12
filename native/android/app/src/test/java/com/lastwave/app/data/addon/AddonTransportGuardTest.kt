package com.lastwave.app.data.addon

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * #110: only the FnOS music module may use cleartext. An addon the user enters
 * as http:// is refused before any request, while https:// keeps working.
 */
class AddonTransportGuardTest {
    private val requests = CopyOnWriteArrayList<Request>()

    private val client = OkHttpClient.Builder().addInterceptor { chain ->
        requests += chain.request()
        Response.Builder()
            .request(chain.request())
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body("""{"id":"fixture","name":"Fixture Addon"}""".toResponseBody("application/json".toMediaType()))
            .build()
    }.build()

    @After
    fun tearDown() {
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }

    @Test
    fun cleartextAddonIsRejectedBeforeAnyRequest() = runBlocking {
        val addon = AddonClient("http://addon.example.test/a/fixture-token", client)

        val manifest = addon.manifest()
        val search = addon.search("query", "lossless")
        val stream = addon.stream("track-id", "lossless")
        val prewarm = addon.prewarm("track-id", "lossless", atmos = false)
        val health = addon.health()

        for (failure in listOf(manifest.exceptionOrNull(), search.exceptionOrNull(), stream.exceptionOrNull())) {
            val error = checkNotNull(failure)
            assertThat(error).isInstanceOf(AddonHttpsRequiredException::class.java)
            assertThat(error.message).contains("https")
            // The entered address is never echoed back into an error or log.
            assertThat(error.message).doesNotContain("addon.example.test")
            assertThat(error.message).doesNotContain("fixture-token")
        }
        assertThat(prewarm).isFalse()
        assertThat(health).isEqualTo(AddonHealth.Rejected(AddonClient.HTTPS_REQUIRED_REASON))
        assertThat(requests).isEmpty()
    }

    @Test
    fun httpsAddonIsNotAffected() = runBlocking {
        // A bare host defaults to https://, and an explicit https:// stays as is.
        val addon = AddonClient("addon.example.test/a/fixture-token", client)

        assertThat(addon.baseUrl).isEqualTo("https://addon.example.test/a/fixture-token")
        val manifest = addon.manifest().getOrThrow()

        assertThat(manifest.id).isEqualTo("fixture")
        assertThat(manifest.displayName).isEqualTo("Fixture Addon")
        assertThat(requests).hasSize(1)
        assertThat(requests.single().url.scheme).isEqualTo("https")
    }

    @Test
    fun requiresHttpsOnlyMatchesCleartextBases() {
        assertThat(AddonClient.requiresHttps("http://addon.example.test/a/token")).isTrue()
        assertThat(AddonClient.requiresHttps("HTTP://addon.example.test/a/token")).isTrue()
        assertThat(AddonClient.requiresHttps("https://addon.example.test/a/token")).isFalse()
        assertThat(AddonClient.requiresHttps("addon.example.test/a/token")).isFalse()
        assertThat(AddonClient.requiresHttps("")).isFalse()
    }
}
