package com.lastwave.app.data.lossless

import com.lastwave.app.data.addon.HybridMediaServer
import com.lastwave.app.data.local.HttpAddonConfig
import com.lastwave.app.data.local.MiscSettings
import com.lastwave.app.data.local.SettingsPreferences
import com.lastwave.app.data.plugin.ModuleManager
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class SearchWarmCancellationTest {
    @Test fun cancelledWarmupCanRetryWithoutRecordingBackendFailure() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val requests = AtomicInteger()
        val firstResponse = CountDownLatch(1)
        // Addon traffic must be https (#110), so the fake endpoint is an
        // interceptor on the https URL instead of a cleartext loopback server.
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            if (requests.incrementAndGet() == 1) {
                started.complete(Unit)
                check(firstResponse.await(10, TimeUnit.SECONDS))
            }
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("{\"tracks\":[]}".toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        try {
            val settings = mockk<SettingsPreferences>()
            every { settings.settings } returns MutableStateFlow(MiscSettings(httpAddons = listOf(
                HttpAddonConfig(url = "https://addon.example.test/a/test-token", enabled = true),
            )))
            val native = mockk<NativeSecrets>()
            every { native.signAddonRequest(any(), any()) } returns null
            val api = LosslessMusicApi(http, mockk<ModuleManager>(), native, settings, mockk<HybridMediaServer>(relaxUnitFun = true))
            val warming = launch { api.warmSearch("Test song", "Test artist", null, LosslessMusicApi.QUALITY_CD_LOSSLESS) }
            withTimeout(2_000) { started.await() }
            withTimeout(2_000) { warming.cancelAndJoin() }
            firstResponse.countDown()
            assertFalse(api.isCoolingDown)
            withTimeout(2_000) { api.warmSearch("Test song", "Test artist", null, LosslessMusicApi.QUALITY_CD_LOSSLESS) }
            assertEquals("Canceled warmup must not suppress its retry", 2, requests.get())
            api.warmSearch("Test song", "Test artist", null, LosslessMusicApi.QUALITY_CD_LOSSLESS)
            assertEquals("Completed warmup should still deduplicate", 2, requests.get())
            assertFalse(api.isCoolingDown)
        } finally {
            firstResponse.countDown()
            http.dispatcher.executorService.shutdown()
            http.connectionPool.evictAll()
        }
    }
}
