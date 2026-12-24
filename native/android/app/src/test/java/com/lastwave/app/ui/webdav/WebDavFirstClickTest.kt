package com.lastwave.app.ui.webdav

import android.app.Application
import androidx.lifecycle.viewModelScope
import com.google.common.truth.Truth.assertThat
import com.lastwave.app.data.webdav.WebDavProblem
import com.lastwave.app.data.webdav.WebDavRepository
import io.mockk.mockk
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyStore
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Regression coverage for #120: a folder tap has to reach the WebDAV server even when a
 * refresh is already running, and a listing must not be affected by the previous PROPFIND
 * request body being left unread by the server.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE, application = Application::class)
class WebDavFirstClickTest {
    @get:Rule val temp = TemporaryFolder()
    private val keyStore = KeyStore.getInstance("PKCS12", "SUN").apply { load(null) }
    private lateinit var server: SyntheticWebDavServer
    private lateinit var repository: WebDavRepository
    private var viewModel: WebDavViewModel? = null

    @Before
    fun setUp() {
        keyStore.setEntry(
            KEY_ALIAS,
            KeyStore.SecretKeyEntry(SecretKeySpec(ByteArray(32) { 0x42 }, "AES")),
            KeyStore.PasswordProtection(charArrayOf()),
        )
        server = SyntheticWebDavServer()
        repository = WebDavRepository(temp.newFolder(), { keyStore })
        runBlocking { repository.connect(server.baseUrl, "qa", "qa12345") }
    }

    @After
    fun tearDown() {
        viewModel?.viewModelScope?.cancel()
        viewModel = null
        server.close()
        Dispatchers.resetMain()
    }

    @Test
    fun firstFolderTapDuringRefreshSendsItsOwnPropfind() = withViewModelMain {
        val model = openViewModel()
        val root = awaitState(model) { !it.busy && it.folder != null }
        val big = root.folder!!.entries.first { it.name == "big" }
        server.requests.clear()
        val refreshGate = CountDownLatch(1)
        server.rootGate = refreshGate
        try {
            model.refresh()
            val refreshing = awaitState(model) { it.busy && !it.interactionLocked }
            assertThat(refreshing.interactionLocked).isFalse()
            awaitUntil { server.requests.contains("PROPFIND /dav/") }

            model.open(big)

            val opened = awaitState(model) {
                !it.busy && it.folder?.url?.encodedPath == "/dav/big/"
            }
            assertThat(opened.problem).isNull()
            assertThat(server.requests).contains("PROPFIND /dav/big/")
        } finally {
            server.rootGate = null
            refreshGate.countDown()
        }
    }

    @Test
    fun aLateFailingRefreshCannotReplaceTheFolderTheUserOpened() = withViewModelMain {
        val model = openViewModel()
        val root = awaitState(model) { !it.busy && it.folder != null }
        val big = root.folder!!.entries.first { it.name == "big" }
        server.requests.clear()
        val refreshGate = CountDownLatch(1)
        server.rootGate = refreshGate
        server.failRoot = true
        try {
            model.refresh()
            awaitUntil { server.requests.contains("PROPFIND /dav/") }
            model.open(big)
            awaitState(model) { !it.busy && it.folder?.url?.encodedPath == "/dav/big/" }
        } finally {
            server.rootGate = null
            refreshGate.countDown()
        }
        delay(500)

        val state = model.state.value
        assertThat(state.folder?.url?.encodedPath).isEqualTo("/dav/big/")
        assertThat(state.problem).isNull()
    }

    @Test
    fun aFailedFolderLoadCanBeRetried() = withViewModelMain {
        val model = openViewModel()
        val root = awaitState(model) { !it.busy && it.folder != null }
        val big = root.folder!!.entries.first { it.name == "big" }
        server.requests.clear()
        server.failNextBig.set(true)

        model.open(big)
        val failed = awaitState(model) { !it.busy && it.problem != null }
        assertThat(failed.problem).isEqualTo(WebDavProblem.FOLDER)
        assertThat(failed.folder?.url?.encodedPath).isEqualTo("/dav/")

        model.open(big)
        val retried = awaitState(model) { !it.busy && it.folder?.url?.encodedPath == "/dav/big/" }
        assertThat(retried.problem).isNull()
        assertThat(server.requests.count { it == "PROPFIND /dav/big/" }).isEqualTo(2)
    }

    @Test
    fun listingDoesNotReuseAConnectionWhosePreviousPropfindBodyWasLeftUnread() = runBlocking {
        server.close()
        server = SyntheticWebDavServer(drainRequestBodies = false)
        val poisoned = WebDavRepository(temp.newFolder(), { keyStore })
        poisoned.connect(server.baseUrl, "qa", "qa12345")

        val root = poisoned.browse(null)
        assertThat(root).isNotNull()
        val big = root!!.entries.first { it.name == "big" }
        val bigFolder = poisoned.browse(big.url)

        assertThat(bigFolder).isNotNull()
        assertThat(bigFolder!!.entries).hasSize(1200)
        assertThat(server.requests).containsExactly(
            "PROPFIND /dav/",
            "PROPFIND /dav/",
            "PROPFIND /dav/big/",
        ).inOrder()
    }

    private fun openViewModel(): WebDavViewModel =
        WebDavViewModel(repository, mockk(relaxed = true)).also { viewModel = it }

    private suspend fun awaitState(
        model: WebDavViewModel,
        predicate: (WebDavUiState) -> Boolean,
    ): WebDavUiState {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        while (System.nanoTime() < deadline) {
            val state = model.state.value
            if (predicate(state)) return state
            delay(20)
        }
        throw AssertionError("Timed out waiting for WebDAV state; state=${model.state.value} requests=${server.requests}")
    }

    private suspend fun awaitUntil(predicate: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        while (System.nanoTime() < deadline) {
            if (predicate()) return
            delay(20)
        }
        throw AssertionError("Timed out waiting for the WebDAV test server; requests=${server.requests}")
    }

    private fun withViewModelMain(block: suspend () -> Unit) = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        try {
            block()
        } finally {
            viewModel?.viewModelScope?.cancel()
            Dispatchers.resetMain()
        }
    }

    /**
     * Minimal HTTP/1.1 WebDAV service. [drainRequestBodies] models a compliant server;
     * setting it to false models the QA test double (and some real servers) that leave
     * the PROPFIND XML in the socket, where it is parsed as the next request line and
     * answered with 400 before the handler ever runs.
     */
    private class SyntheticWebDavServer(
        private val drainRequestBodies: Boolean = true,
    ) : Closeable {
        private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        private val workers = Executors.newCachedThreadPool()
        private val connections = AtomicInteger()
        val requests: MutableList<String> = CopyOnWriteArrayList()
        val rawLines: MutableList<String> = CopyOnWriteArrayList()
        val baseUrl = "http://127.0.0.1:${socket.localPort}/dav/"
        @Volatile var rootGate: CountDownLatch? = null
        @Volatile var failRoot = false
        val failNextBig = AtomicBoolean(false)

        init {
            workers.execute {
                while (!socket.isClosed) {
                    val client = try {
                        socket.accept()
                    } catch (_: IOException) {
                        return@execute
                    }
                    workers.execute { serve(client) }
                }
            }
        }

        private fun serve(client: Socket) {
            val connection = connections.incrementAndGet()
            try {
                client.use { stream ->
                    val reader = stream.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                    val output = stream.getOutputStream()
                    while (true) {
                        val requestLine = reader.readLine() ?: return
                        var contentLength = 0
                        while (true) {
                            val header = reader.readLine() ?: return
                            if (header.isEmpty()) break
                            if (header.startsWith("Content-Length:", ignoreCase = true)) {
                                contentLength = header.substringAfter(':').trim().toIntOrNull() ?: 0
                            }
                        }
                        rawLines += "c$connection $requestLine"
                        if (!requestLine.startsWith("PROPFIND ")) {
                            // The previous request body was not drained, so the next
                            // request line starts inside it. Match the QA double: a 400
                            // that never reaches the request handler or its log.
                            respond(output, 400, "", close = true)
                            return
                        }
                        val path = requestLine.split(' ').getOrNull(1) ?: return
                        requests += "PROPFIND $path"
                        if (drainRequestBodies) {
                            repeat(contentLength) { if (reader.read() < 0) return }
                        }
                        if (path == "/dav/") rootGate?.await(5, TimeUnit.SECONDS)
                        val fail = when (path) {
                            "/dav/" -> failRoot
                            "/dav/big/" -> failNextBig.getAndSet(false)
                            else -> false
                        }
                        if (fail) {
                            respond(output, 500, "", close = true)
                            return
                        }
                        val body = multistatus(path) ?: run {
                            respond(output, 404, "", close = true)
                            return
                        }
                        respond(output, 207, body, close = false)
                    }
                }
            } catch (_: IOException) {
                // The client closed the connection while the test was tearing it down.
            }
        }

        private fun respond(output: OutputStream, status: Int, body: String, close: Boolean) {
            val bytes = body.encodeToByteArray()
            val reason = when (status) {
                207 -> "Multi-Status"
                400 -> "Bad Request"
                404 -> "Not Found"
                else -> "Error"
            }
            val connection = if (close) "Connection: close\r\n" else ""
            output.write(
                (
                    "HTTP/1.1 $status $reason\r\nContent-Type: application/xml; charset=utf-8\r\n" +
                        "Content-Length: ${bytes.size}\r\n$connection\r\n"
                    ).toByteArray(),
            )
            output.write(bytes)
            output.flush()
        }

        private fun multistatus(path: String): String? {
            data class Entry(val name: String, val folder: Boolean, val contentType: String?)

            val entries = when (path) {
                "/dav/" -> listOf(
                    Entry("big/", true, null),
                    Entry("a1-flight.wav", false, "audio/wav"),
                    Entry("sample10min.mp4", false, "video/mp4"),
                )
                "/dav/big/" -> (1..1200).map {
                    Entry(String.format(Locale.ROOT, "track-%04d.wav", it), false, "audio/wav")
                }
                else -> return null
            }
            return buildString {
                append("""<?xml version="1.0" encoding="utf-8"?><d:multistatus xmlns:d="DAV:">""")
                fun response(name: String, folder: Boolean, contentType: String?) {
                    val href = path + name
                    append("<d:response><d:href>").append(href).append("</d:href>")
                    append("<d:propstat><d:prop>")
                    if (folder) {
                        append("<d:resourcetype><d:collection/></d:resourcetype>")
                        append("<d:displayname>").append(name.trimEnd('/')).append("</d:displayname>")
                    } else {
                        append("<d:resourcetype/>")
                        append("<d:displayname>").append(name).append("</d:displayname>")
                        if (contentType != null) {
                            append("<d:getcontenttype>").append(contentType).append("</d:getcontenttype>")
                        }
                    }
                    append("</d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>")
                }
                response("", true, null)
                entries.forEach { response(it.name, it.folder, it.contentType) }
                append("</d:multistatus>")
            }
        }

        override fun close() {
            socket.close()
            workers.shutdownNow()
        }
    }

    private companion object {
        const val KEY_ALIAS = "earhaven.webdav.connection"
    }
}