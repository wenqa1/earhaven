package com.lastwave.app.data.jam

import android.content.Context
import com.google.common.truth.Truth.assertThat
import com.lastwave.app.R
import com.lastwave.app.data.local.SettingsPreferences
import com.lastwave.app.util.AppLocaleManager
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * #110: Jam rooms must use wss://. A ws:// address is refused with a clear
 * message before OkHttp opens anything, while wss:// keeps connecting.
 */
class JamTransportGuardTest {
    private val client = mockk<OkHttpClient>()
    private val settingsPreferences = mockk<SettingsPreferences>()
    private val context = mockk<Context>()
    private lateinit var repository: JamRepository

    @Before
    fun setUp() {
        every { settingsPreferences.settings } returns emptyFlow()
        every { context.getString(R.string.jam_secure_server_required) } returns SECURE_REQUIRED_MESSAGE
        mockkObject(AppLocaleManager.Companion)
        every { AppLocaleManager.wrap(context) } returns context
        repository = JamRepository(client, settingsPreferences, context)
    }

    @After
    fun tearDown() {
        unmockkObject(AppLocaleManager.Companion)
        unmockkAll()
    }

    @Test
    fun cleartextWebSocketIsRefusedBeforeAnySocketOpens() {
        repository.serverUrl = "ws://jam.example.test/ws"

        repository.createRoom("Host")

        val state = repository.sessionState.value
        assertThat(state).isInstanceOf(JamSessionState.Error::class.java)
        assertThat((state as JamSessionState.Error).message).isEqualTo(SECURE_REQUIRED_MESSAGE)
        verify(exactly = 0) { client.newWebSocket(any<Request>(), any<WebSocketListener>()) }
    }

    @Test
    fun secureWebSocketStillConnects() {
        val socket = mockk<WebSocket>(relaxed = true)
        every { client.newWebSocket(any<Request>(), any<WebSocketListener>()) } returns socket
        repository.serverUrl = "wss://jam.example.test/ws"

        repository.createRoom("Host")

        assertThat(repository.sessionState.value).isInstanceOf(JamSessionState.Connecting::class.java)
        verify(exactly = 1) { client.newWebSocket(any<Request>(), any<WebSocketListener>()) }
    }

    @Test
    fun cleartextRoomCountsAndInviteLinksAreSkipped() = runBlocking {
        repository.serverUrl = "ws://jam.example.test/ws"

        assertThat(repository.fetchRoomCounts()).isEmpty()
        assertThat(repository.inviteLink("ABC123")).isEmpty()
        verify(exactly = 0) { client.newCall(any()) }
    }

    @Test
    fun cleartextSchemesAreRecognizedCaseInsensitively() {
        assertThat(JamRepository.isCleartextServerUrl("ws://jam.example.test/ws")).isTrue()
        assertThat(JamRepository.isCleartextServerUrl("WS://jam.example.test/ws")).isTrue()
        assertThat(JamRepository.isCleartextServerUrl("http://jam.example.test/ws")).isTrue()
        assertThat(JamRepository.isCleartextServerUrl("wss://jam.example.test/ws")).isFalse()
        assertThat(JamRepository.isCleartextServerUrl("https://jam.example.test/ws")).isFalse()
        assertThat(JamRepository.isCleartextServerUrl("")).isFalse()
    }

    private companion object {
        const val SECURE_REQUIRED_MESSAGE = "Jam needs a secure wss:// server"
    }
}
