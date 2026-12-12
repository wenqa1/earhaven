package com.lastwave.app.data.fnmusic

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val MAX_JSON_BYTES = 2L * 1024 * 1024
private const val API_PATH = "/music/api/v1/"
private val jsonType = "application/json; charset=utf-8".toMediaType()
private val contentRange = Regex("""bytes (\d+)-(\d+)/(\d+|\*)""", RegexOption.IGNORE_CASE)
private val extraAudioTypes = setOf("application/octet-stream", "application/ogg", "video/mp4")

private val fnMusicSchemes = listOf("http://", "https://")

internal fun fnMusicOrigin(address: String): HttpUrl {
    val value = address.trim()
    if (value.length > 2048 || value.any { it == '\\' || it == '@' || it.isISOControl() }) {
        throw FnMusicException(FnMusicProblem.ADDRESS)
    }
    // FnOS NAS devices commonly serve their web UI over plain HTTP and users enter
    // either a bare host or a full URL. A missing scheme therefore defaults to
    // http://, while an explicit https:// stays https and is never downgraded.
    val candidate = when {
        fnMusicSchemes.any { value.startsWith(it, ignoreCase = true) } -> value
        "://" in value -> throw FnMusicException(FnMusicProblem.ADDRESS)
        else -> "http://$value"
    }
    val url = candidate.toHttpUrlOrNull() ?: throw FnMusicException(FnMusicProblem.ADDRESS)
    if (url.query != null || url.fragment != null ||
        url.encodedPath.trimEnd('/') !in setOf("", "/music", "/music/api/v1")
    ) throw FnMusicException(FnMusicProblem.ADDRESS)
    return url.newBuilder().encodedPath("/").build()
}

/** True when [address] resolves to a plain-HTTP FnOS origin, including bare host input. */
internal fun fnMusicUsesCleartext(address: String): Boolean =
    runCatching { fnMusicOrigin(address) }.getOrNull()?.scheme == "http"

internal fun isFnMusicId(value: String): Boolean = value.length in 1..256 && value.first().isAsciiLetterOrDigit() &&
    value.all { it.isAsciiLetterOrDigit() || it in "._:-" }

private fun Char.isAsciiLetterOrDigit(): Boolean = this in 'A'..'Z' || this in 'a'..'z' || this in '0'..'9'

internal fun isFnMusicToken(value: String): Boolean = value.length in 1..8192 && value.all { it in '!'..'~' }

@Singleton
internal class FnMusicClient(transport: OkHttpClient) {
    @Inject constructor() : this(OkHttpClient())

    private val client = transport.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()
    private val apiCalls = client.newBuilder().callTimeout(25, TimeUnit.SECONDS).build()
    private val streamCalls = client.newBuilder().apply {
        interceptors().add(0, Interceptor { chain ->
            val response = chain.proceed(chain.request())
            try {
                checkResponse(response)
                val range = response.header("Content-Range")
                if (!isAudio(response) || !matchesRange(response.code, range, chain.request().header("Range"))) {
                    throw FnMusicException(FnMusicProblem.SERVER)
                }
                if (range != null && !range.startsWith("bytes ")) {
                    response.newBuilder().header("Content-Range", "bytes ${range.substringAfter(' ')}").build()
                } else {
                    response
                }
            } catch (error: FnMusicException) {
                response.close()
                throw error
            }
        })
    }.build()

    suspend fun verifyServer(origin: HttpUrl) {
        val settings = json(request(origin, "sys/config"))
        if (settings.text("serverGUID").isNullOrBlank()) throw FnMusicException(FnMusicProblem.SERVER)
    }

    suspend fun signIn(origin: HttpUrl, username: String, password: String, deviceId: String): String {
        val secret = password.encodeToByteArray()
        val digest = try {
            MessageDigest.getInstance("SHA-256").digest(secret).joinToString("") { "%02x".format(it) }
        } finally {
            secret.fill(0)
        }
        val body = buildJsonObject {
            put("username", username)
            put("password", digest)
            put("deviceId", deviceId)
        }.toString().toRequestBody(jsonType)
        val response = json(request(origin, "user/password-login").post(body), signIn = true)
        return response.text("userToken")?.takeIf(::isFnMusicToken) ?: throw FnMusicException(FnMusicProblem.SERVER)
    }

    suspend fun accountName(origin: HttpUrl, token: String): String? =
        json(request(origin, "user/me", token)).text("name")?.trim()?.take(256)?.takeIf(String::isNotEmpty)

    suspend fun playlists(session: FnMusicSession): List<FnMusicPlaylist> =
        json(request(session.origin, "playlist/list", session.token)).items().map { item ->
            FnMusicPlaylist(item.id(), item.title("name"))
        }

    suspend fun tracks(session: FnMusicSession, playlistId: String?, page: Int): FnMusicPage {
        if (page < 1 || (playlistId != null && !isFnMusicId(playlistId))) throw FnMusicException(FnMusicProblem.ADDRESS)
        val path = if (playlistId == null) "track/list" else "track/playlist-detail/list"
        val url = endpoint(session.origin, path).newBuilder()
            .addQueryParameter("page", page.toString())
            .addQueryParameter("size", FN_MUSIC_PAGE_SIZE.toString())
            .addQueryParameter("sort", if (playlistId == null) "createdAt,desc" else "trackAddedAt,desc")
            .apply { if (playlistId != null) addQueryParameter("playlistGUID", playlistId) }
            .build()
        val data = json(requestTo(url, session.token))
        val tracks = data.items(FN_MUSIC_PAGE_SIZE).map { item ->
            val artists = (item["artists"] as? JsonArray).orEmpty().asSequence().mapNotNull { artist ->
                (artist as? JsonObject)?.text("name")?.trim()?.take(256)?.takeIf(String::isNotEmpty)
            }.take(8).joinToString(" / ").take(512)
            FnMusicTrack(
                id = item.id(),
                title = item.title("title"),
                artist = artists,
                album = (item["album"] as? JsonObject)?.text("name")?.trim()?.take(512)?.takeIf(String::isNotEmpty),
                durationMs = (item["duration"] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 },
            )
        }
        val total = (data["total"] as? JsonPrimitive)?.intOrNull?.takeIf { it >= 0 }
            ?: throw FnMusicException(FnMusicProblem.SERVER)
        return FnMusicPage(tracks, total)
    }

    suspend fun signOut(session: FnMusicSession) {
        send(request(session.origin, "user/logout", session.token).post(ByteArray(0).toRequestBody()).build()) {}
    }

    fun streamUrl(session: FnMusicSession, trackId: String): HttpUrl =
        endpoint(session.origin, "track/stream").newBuilder().addQueryParameter("guid", trackId).build()

    fun mediaCalls(target: HttpUrl, token: String): Call.Factory = Call.Factory { request ->
        if (request.url != target || request.method != "GET") throw FnMusicException(FnMusicProblem.ADDRESS)
        streamCalls.newCall(request.newBuilder().withSessionToken(token).build())
    }

    private fun endpoint(origin: HttpUrl, path: String): HttpUrl =
        origin.newBuilder().encodedPath(API_PATH + path).build()

    private fun request(origin: HttpUrl, path: String, token: String? = null): Request.Builder =
        requestTo(endpoint(origin, path), token)

    private fun requestTo(url: HttpUrl, token: String?): Request.Builder = Request.Builder()
        .url(url)
        .header("Accept", "application/json")
        .apply { if (token != null) withSessionToken(token) }

    private suspend fun json(builder: Request.Builder, signIn: Boolean = false): JsonObject = send(builder.build()) { response ->
        val source = response.body?.source() ?: throw FnMusicException(FnMusicProblem.SERVER)
        if (source.request(MAX_JSON_BYTES + 1)) throw FnMusicException(FnMusicProblem.SERVER)
        val envelope = Json.parseToJsonElement(source.readUtf8()) as? JsonObject
            ?: throw FnMusicException(FnMusicProblem.SERVER)
        val code = (envelope["code"] as? JsonPrimitive)?.intOrNull ?: throw FnMusicException(FnMusicProblem.SERVER)
        if (code != 0 && code != 200) {
            val problem = if (code in setOf(401, 403, 99999, 120001, 120002) || signIn) {
                FnMusicProblem.AUTH
            } else {
                FnMusicProblem.SERVER
            }
            throw FnMusicException(problem)
        }
        envelope["data"] as? JsonObject ?: throw FnMusicException(FnMusicProblem.SERVER)
    }

    private suspend fun <T> send(request: Request, read: (Response) -> T): T = suspendCancellableCoroutine { continuation ->
        val call = apiCalls.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWithException(FnMusicException(FnMusicProblem.NETWORK))
            }

            override fun onResponse(call: Call, response: Response) {
                response.use {
                    if (!continuation.isActive) return
                    try {
                        checkResponse(it)
                        continuation.resume(read(it))
                    } catch (error: FnMusicException) {
                        continuation.resumeWithException(error)
                    } catch (_: IOException) {
                        continuation.resumeWithException(FnMusicException(FnMusicProblem.NETWORK))
                    } catch (_: IllegalArgumentException) {
                        continuation.resumeWithException(FnMusicException(FnMusicProblem.SERVER))
                    }
                }
            }
        })
    }
}

private fun Request.Builder.withSessionToken(token: String): Request.Builder =
    header("Authorization", token)
        .header("Cookie", "music-token=${URLEncoder.encode(token, "UTF-8")}")

private fun checkResponse(response: Response) {
    if (!response.isSuccessful) {
        throw FnMusicException(if (response.code == 401 || response.code == 403) FnMusicProblem.AUTH else FnMusicProblem.SERVER)
    }
}

private fun isAudio(response: Response): Boolean {
    val type = response.body?.contentType() ?: return false
    return type.type == "audio" || "${type.type}/${type.subtype}" in extraAudioTypes
}

private fun matchesRange(code: Int, responseRange: String?, requestedRange: String?): Boolean {
    val offset = requestedRange?.substringAfter("bytes=", "")?.substringBefore('-')?.toLongOrNull() ?: 0L
    if (code == 200) return offset == 0L && responseRange == null
    if (code != 206) return false
    val fields = responseRange?.let(contentRange::matchEntire)?.groupValues ?: return false
    val start = fields[1].toLongOrNull() ?: return false
    val end = fields[2].toLongOrNull() ?: return false
    val total = fields[3].toLongOrNull()
    return start == offset && end >= start && (fields[3] == "*" || (total != null && end < total))
}

private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)
    ?.takeIf(JsonPrimitive::isString)?.content

private fun JsonObject.title(name: String): String =
    text(name)?.trim()?.take(512) ?: throw FnMusicException(FnMusicProblem.SERVER)

private fun JsonObject.id(): String =
    text("guid")?.takeIf(::isFnMusicId) ?: throw FnMusicException(FnMusicProblem.SERVER)

private fun JsonObject.items(limit: Int = Int.MAX_VALUE): List<JsonObject> {
    val list = this["list"] as? JsonArray ?: throw FnMusicException(FnMusicProblem.SERVER)
    if (list.size > limit) throw FnMusicException(FnMusicProblem.SERVER)
    return list.map { item -> item as? JsonObject ?: throw FnMusicException(FnMusicProblem.SERVER) }
}
