package com.lastwave.app.data.webdav

import android.util.Xml
import com.lastwave.app.data.generate.LocalAudioFormats
import com.lastwave.app.data.videoimport.VideoAudioSnapshot
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal const val WEBDAV_SCHEME = "earhaven-webdav"
private const val DAV_NAMESPACE = "DAV:"
private const val MAX_DIRECTORY_BYTES = 4L * 1024 * 1024
private const val MAX_DIRECTORY_DEPTH = 64
private const val MAX_DIRECTORY_ELEMENTS = 50_000
private const val VIDEO_STORAGE_RESERVE_BYTES = 64L * 1024 * 1024
private val PATH_ESCAPE = Regex("%[0-9a-fA-F]{2}")
private val BYTE_RANGE = Regex("""bytes (\d+)-\d+/(?:\d+|\*)""")
private const val PROPFIND = """<d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/><d:displayname/><d:getcontenttype/></d:prop></d:propfind>"""
private val VIDEO_EXTENSIONS = setOf("mp4", "m4v", "webm", "mkv", "3gp", "3gpp", "mov", "ts")

internal enum class WebDavProblem {
    ADDRESS, HTTPS, AUTH, FOLDER, DIRECTORY_TOO_LARGE, CONNECTION, TLS, STORAGE, PLAYBACK, CAST, VIDEO_DOWNLOAD, VIDEO_STORAGE,
}
internal class WebDavException(val problem: WebDavProblem) : IOException()
internal enum class WebDavEntryKind { FOLDER, AUDIO, VIDEO, VIDEO_WITH_AUDIO_PLAYBACK }
internal data class WebDavEntry(val url: HttpUrl, val name: String, val kind: WebDavEntryKind) {
    val canConvertVideo: Boolean get() = kind == WebDavEntryKind.VIDEO || kind == WebDavEntryKind.VIDEO_WITH_AUDIO_PLAYBACK
}

private fun String.isWebDavVideoName(): Boolean = substringAfterLast('.', "").lowercase(Locale.ROOT) in VIDEO_EXTENSIONS

internal fun webDavRoot(address: String, allowLoopbackHttp: Boolean): HttpUrl {
    val url = address.trim().takeIf { it.length <= 2_048 }?.toHttpUrlOrNull()
        ?: throw WebDavException(WebDavProblem.ADDRESS)
    if (!url.isDavPath()) throw WebDavException(WebDavProblem.ADDRESS)
    if (!url.isHttps && !(allowLoopbackHttp && (url.host == "127.0.0.1" || url.host == "localhost"))) {
        throw WebDavException(WebDavProblem.HTTPS)
    }
    return url.asFolder()
}

private fun HttpUrl.isDavPath(): Boolean =
    encodedUsername.isEmpty() && encodedPassword.isEmpty() && query == null && fragment == null &&
        davSegments().all { segment ->
            segment.isNotEmpty() && segment != "." && segment != ".." &&
                segment.none { it == '/' || it == '\\' || it.isISOControl() }
        }

private fun HttpUrl.davSegments(): List<String> =
    if (encodedPath.endsWith('/')) pathSegments.dropLast(1) else pathSegments

private fun HttpUrl.encodedDavSegments(): List<String> {
    val segments = if (encodedPath.endsWith('/')) encodedPathSegments.dropLast(1) else encodedPathSegments
    return segments.map { segment ->
        PATH_ESCAPE.replace(segment) { escape ->
            val char = escape.value.substring(1).toInt(16).toChar()
            if (char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' || char in "-._~") {
                char.toString()
            } else {
                escape.value.uppercase()
            }
        }
    }
}

private fun HttpUrl.asFolder(): HttpUrl =
    if (encodedPath.endsWith('/')) this else newBuilder().addPathSegment("").build()

internal fun HttpUrl.isWithinWebDav(root: HttpUrl): Boolean {
    if (!isDavPath() || scheme != root.scheme || host != root.host || port != root.port) return false
    val rootSegments = root.encodedDavSegments()
    return encodedDavSegments().take(rootSegments.size) == rootSegments
}

internal class WebDavClient(
    private val transport: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val request = chain.request()
            val received = chain.proceed(request)
            if (request.method != "GET") return@addInterceptor received
            val requestedOffset = request.header("Range")?.substringAfter("bytes=", "")?.substringBefore('-')?.toLongOrNull()
            val rangeHeader = received.header("Content-Range")
            val contentRange = rangeHeader?.takeIf { it.startsWith("bytes ", ignoreCase = true) }
                ?.let { "bytes ${it.substringAfter(' ')}" }
            val response = if (contentRange != null && contentRange != rangeHeader) {
                received.newBuilder().header("Content-Range", contentRange).build()
            } else received
            when {
                !response.isSuccessful -> {
                    // Media3 otherwise buffers the entire error body before reporting its status.
                    response.body?.close()
                    response.newBuilder().body(ByteArray(0).toResponseBody()).build()
                }
                requestedOffset != null && requestedOffset > 0 -> {
                    val actualOffset = contentRange?.let(BYTE_RANGE::matchEntire)?.groupValues?.get(1)?.toLongOrNull()
                    if (response.code != 206 || actualOffset != requestedOffset) {
                        response.close()
                        throw WebDavException(WebDavProblem.PLAYBACK)
                    }
                    response
                }
                else -> response
            }
        }
        .build(),
) {
    val mediaCalls: Call.Factory get() = transport

    suspend fun list(root: HttpUrl, folder: HttpUrl, authorization: String?): List<WebDavEntry> =
        suspendCancellableCoroutine { continuation ->
            if (!folder.isWithinWebDav(root)) {
                continuation.resumeWithException(WebDavException(WebDavProblem.ADDRESS))
                return@suspendCancellableCoroutine
            }
            val request = Request.Builder().url(folder)
                .header("Depth", "1")
                .method("PROPFIND", PROPFIND.toRequestBody("application/xml; charset=utf-8".toMediaType()))
                .apply { authorization?.let { header("Authorization", it) } }
                .build()
            // A PROPFIND carries an XML body. Some servers (and WebDAV test doubles) do not
            // drain that body before parsing the next request on a kept-alive connection, so
            // the leftover XML breaks the following request and the request never reaches
            // the server's handler. Listings are infrequent: use a throwaway connection
            // instead of risking a poisoned pooled one.
            val call = transport.newBuilder()
                .callTimeout(25, TimeUnit.SECONDS)
                .connectionPool(ConnectionPool(0, 1, TimeUnit.NANOSECONDS))
                .build()
                .newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(WebDavException(
                        if (e is SSLException) WebDavProblem.TLS else WebDavProblem.CONNECTION,
                    ))
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = try {
                        response.use {
                            when (it.code) {
                                401, 403 -> throw WebDavException(WebDavProblem.AUTH)
                                207 -> readDirectory(it.body ?: throw WebDavException(WebDavProblem.FOLDER), folder)
                                else -> throw WebDavException(WebDavProblem.FOLDER)
                            }
                        }
                    } catch (e: WebDavException) {
                        continuation.resumeWithException(e)
                        return
                    } catch (_: XmlPullParserException) {
                        continuation.resumeWithException(WebDavException(WebDavProblem.FOLDER))
                        return
                    } catch (_: IOException) {
                        continuation.resumeWithException(WebDavException(WebDavProblem.CONNECTION))
                        return
                    }
                    continuation.resume(result)
                }
            })
        }

    suspend fun downloadVideo(
        root: HttpUrl,
        target: HttpUrl,
        authorization: String?,
        directory: File,
        onProgress: (Int) -> Unit,
    ): VideoAudioSnapshot {
        if (!target.isWithinWebDav(root) || target.encodedDavSegments().size <= root.encodedDavSegments().size ||
            !target.pathSegments.last().isWebDavVideoName()
        ) throw WebDavException(WebDavProblem.VIDEO_DOWNLOAD)
        val request = Request.Builder().url(target)
            .apply { authorization?.let { header("Authorization", it) } }
            .build()
        val call = transport.newCall(request)
        var written: VideoAudioSnapshot? = null
        try {
            return withContext(Dispatchers.IO) {
                coroutineScope {
                    val operation = coroutineContext
                    val cancelRead = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                        try {
                            awaitCancellation()
                        } finally {
                            if (!operation.isActive) call.cancel()
                        }
                    }
                    try {
                        call.execute().use { response ->
                            operation.ensureActive()
                            when (response.code) {
                                401, 403 -> throw WebDavException(WebDavProblem.AUTH)
                                200 -> Unit
                                else -> throw WebDavException(WebDavProblem.VIDEO_DOWNLOAD)
                            }
                            if (response.header("Content-Range") != null) throw WebDavException(WebDavProblem.VIDEO_DOWNLOAD)
                            saveVideoResponse(
                                response.body ?: throw WebDavException(WebDavProblem.VIDEO_DOWNLOAD),
                                directory, operation, onProgress,
                            ).also { written = it }
                        }
                    } catch (error: IOException) {
                        operation.ensureActive()
                        throw when (error) {
                            is WebDavException -> error
                            is SSLException -> WebDavException(WebDavProblem.TLS)
                            else -> WebDavException(WebDavProblem.VIDEO_DOWNLOAD)
                        }
                    } finally {
                        cancelRead.cancel()
                    }
                }
            }
        } catch (error: Exception) {
            // Cancellation can also win while returning the completed file to the caller.
            written?.let { withContext(NonCancellable + Dispatchers.IO) { it.file.delete() } }
            throw error
        }
    }
}

private fun saveVideoResponse(
    body: ResponseBody,
    directory: File,
    operation: CoroutineContext,
    onProgress: (Int) -> Unit,
): VideoAudioSnapshot {
    val length = body.contentLength()
    if (length == 0L) throw WebDavException(WebDavProblem.VIDEO_DOWNLOAD)
    if (!directory.mkdirs() && !directory.isDirectory) throw WebDavException(WebDavProblem.VIDEO_STORAGE)
    val budget = directory.usableSpace - VIDEO_STORAGE_RESERVE_BYTES
    if (budget <= 0 || length > budget) throw WebDavException(WebDavProblem.VIDEO_STORAGE)
    val file = videoStorage { File.createTempFile("video-", ".part", directory) }
    var complete = false
    try {
        val digest = MessageDigest.getInstance("SHA-256")
        val input = body.byteStream()
        val output = videoStorage { FileOutputStream(file) }
        output.use {
            var written = 0L
            var lastProgress = -1
            val buffer = ByteArray(256 * 1024)
            while (true) {
                operation.ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                written += count
                if (written > budget) throw WebDavException(WebDavProblem.VIDEO_STORAGE)
                if (length >= 0 && written > length) throw WebDavException(WebDavProblem.VIDEO_DOWNLOAD)
                videoStorage { output.write(buffer, 0, count) }
                digest.update(buffer, 0, count)
                if (length > 0) {
                    val progress = (written * 100.0 / length).toInt().coerceAtMost(99)
                    if (progress != lastProgress) {
                        lastProgress = progress
                        onProgress(progress)
                    }
                }
            }
            operation.ensureActive()
            if (written == 0L || (length >= 0 && length != written)) {
                throw WebDavException(WebDavProblem.VIDEO_DOWNLOAD)
            }
            videoStorage { output.fd.sync() }
        }
        return VideoAudioSnapshot(file, digest.digest()).also { complete = true }
    } finally {
        if (!complete) file.delete()
    }
}

private inline fun <T> videoStorage(action: () -> T): T = try {
    action()
} catch (_: IOException) {
    throw WebDavException(WebDavProblem.VIDEO_STORAGE)
}

internal fun webDavAuthorization(username: String, password: String): String? {
    if (username.isBlank() && password.isEmpty()) return null
    if (username.isBlank() || username.any { it == ':' || it.isISOControl() } ||
        username.length > 256 || password.length > 2_048
    ) throw WebDavException(WebDavProblem.AUTH)
    return Credentials.basic(username, password, StandardCharsets.UTF_8)
}

internal fun readDirectory(body: ResponseBody, folder: HttpUrl): List<WebDavEntry> {
    // Bound the decoded body even when the server uses chunked or gzip transfer.
    val source = body.source()
    if (source.request(MAX_DIRECTORY_BYTES + 1)) throw WebDavException(WebDavProblem.DIRECTORY_TOO_LARGE)
    val xml = BoundedDavXml(Xml.newPullParser()).apply {
        setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
        setInput(source.inputStream(), null)
    }
    do {
        val token = xml.nextToken()
        if (token == XmlPullParser.DOCDECL || token == XmlPullParser.END_DOCUMENT) {
            throw WebDavException(WebDavProblem.FOLDER)
        }
    } while (token != XmlPullParser.START_TAG)
    if (xml.namespace != DAV_NAMESPACE || xml.name != "multistatus") throw WebDavException(WebDavProblem.FOLDER)

    val parent = folder.encodedDavSegments()
    var hasReadableFolder = false
    val entries = linkedMapOf<List<String>, WebDavEntry>()
    xml.forEachDavChild { element ->
        if (element != "response") return@forEachDavChild
        val result = xml.readDavResponse()
        val url = result.href?.takeIf(String::isNotBlank)?.let(folder::resolve)?.takeIf { it.isWithinWebDav(folder) }
            ?: return@forEachDavChild
        val segments = url.encodedDavSegments()
        if (segments == parent) {
            if (!result.readable || !result.collection) {
                throw WebDavException(if (result.denied) WebDavProblem.AUTH else WebDavProblem.FOLDER)
            }
            hasReadableFolder = true
            return@forEachDavChild
        }
        if (!result.readable || segments.size != parent.size + 1) return@forEachDavChild
        val fileName = url.davSegments().last()
        val kind = when {
            result.collection -> WebDavEntryKind.FOLDER
            fileName.isWebDavVideoName() -> when {
                result.contentType?.startsWith("audio/", ignoreCase = true) == true ->
                    WebDavEntryKind.AUDIO.takeIf { LocalAudioFormats.isSupported(fileName) }
                LocalAudioFormats.isSupported(fileName) -> WebDavEntryKind.VIDEO_WITH_AUDIO_PLAYBACK
                else -> WebDavEntryKind.VIDEO
            }
            LocalAudioFormats.isSupported(fileName) -> WebDavEntryKind.AUDIO
            else -> null
        }
        if (kind != null) {
            entries.putIfAbsent(segments, WebDavEntry(
                url = if (result.collection) url.asFolder() else url,
                name = result.displayName?.takeIf { it.isNotBlank() && it.length <= 255 && it.none(Char::isISOControl) } ?: fileName,
                kind = kind,
            ))
        }
    }
    if (!hasReadableFolder) throw WebDavException(WebDavProblem.FOLDER)
    while (xml.next() != XmlPullParser.END_DOCUMENT) {
        if (xml.eventType == XmlPullParser.START_TAG) throw WebDavException(WebDavProblem.FOLDER)
    }
    return entries.values.sortedWith(compareBy<WebDavEntry> { it.kind != WebDavEntryKind.FOLDER }.thenBy { it.name.lowercase() })
}

private class BoundedDavXml(private val parser: XmlPullParser) : XmlPullParser by parser {
    private var elements = 0

    override fun next(): Int = checkToken(parser.next())

    override fun nextToken(): Int = checkToken(parser.nextToken())

    private fun checkToken(token: Int): Int {
        if (token == XmlPullParser.START_TAG) {
            if (depth > MAX_DIRECTORY_DEPTH) throw WebDavException(WebDavProblem.FOLDER)
            if (++elements > MAX_DIRECTORY_ELEMENTS) throw WebDavException(WebDavProblem.DIRECTORY_TOO_LARGE)
        }
        return token
    }
}

private class DavResponse {
    var href: String? = null
    var readable: Boolean = false
    var denied: Boolean = false
    var collection: Boolean = false
    var displayName: String? = null
    var contentType: String? = null
}

private fun XmlPullParser.readDavResponse(): DavResponse = DavResponse().also { result ->
    var resourceStatus: String? = null
    forEachDavChild { element ->
        when (element) {
            "href" -> result.href = nextText().trim()
            "status" -> resourceStatus = nextText()
            "propstat" -> {
                var status: String? = null
                var collection = false
                var displayName: String? = null
                var contentType: String? = null
                forEachDavChild { property ->
                    when (property) {
                        "status" -> status = nextText()
                        "prop" -> forEachDavChild { name ->
                            when (name) {
                                "displayname" -> displayName = nextText().trim()
                                "getcontenttype" -> contentType = nextText().trim()
                                "resourcetype" -> forEachDavChild { if (it == "collection") collection = true }
                            }
                        }
                    }
                }
                when (status.davStatusCode()) {
                    in 200..299 -> {
                        result.readable = true
                        result.collection = result.collection || collection
                        result.displayName = displayName ?: result.displayName
                        result.contentType = contentType ?: result.contentType
                    }
                    401, 403 -> result.denied = true
                }
            }
        }
    }
    if (resourceStatus != null) {
        when (resourceStatus.davStatusCode()) {
            in 200..299 -> Unit
            401, 403 -> {
                result.readable = false
                result.denied = true
            }
            else -> result.readable = false
        }
    }
}

private fun String?.davStatusCode(): Int =
    this?.trim()?.substringAfter(' ', "")?.substringBefore(' ')?.toIntOrNull() ?: 0

private inline fun XmlPullParser.forEachDavChild(read: (String) -> Unit) {
    val parentDepth = depth
    while (true) {
        when (next()) {
            XmlPullParser.START_TAG -> if (depth == parentDepth + 1 && namespace == DAV_NAMESPACE) read(name)
            XmlPullParser.END_TAG -> if (depth == parentDepth) return
            XmlPullParser.END_DOCUMENT -> throw XmlPullParserException("Incomplete WebDAV response")
        }
    }
}
