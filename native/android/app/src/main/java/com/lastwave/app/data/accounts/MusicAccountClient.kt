package com.lastwave.app.data.accounts

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal enum class MusicAccountProvider { NETEASE, QQ }

internal enum class QrChannel(val parameter: String) {
    NETEASE(""), QQ_MUSIC("qqmusic"), QQ("qq"), WECHAT("wechat"),
}

internal class MusicAccountSession(val endpoint: HttpUrl, val credential: String)
internal class MusicQr(val channel: QrChannel, val key: String, val image: String)
internal data class MusicAccountProfile(val id: String, val name: String)
internal data class MusicAccountPlaylist(val id: String, val name: String)
internal data class MusicAccountPlaylists(val items: List<MusicAccountPlaylist>, val complete: Boolean)

internal enum class MusicAccountProblem { INVALID_SERVICE, EXPIRED, REJECTED, INVALID_RESPONSE }

internal class MusicAccountException(val problem: MusicAccountProblem) : IOException()

internal sealed interface MusicQrStatus {
    data object Waiting : MusicQrStatus
    data object Scanned : MusicQrStatus
    class Confirmed(val session: MusicAccountSession) : MusicQrStatus
}

internal fun musicAccountEndpoint(input: String): HttpUrl? = input.trim().toHttpUrlOrNull()?.takeIf {
    it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null
}

internal class MusicAccountClient(
    transport: OkHttpClient = OkHttpClient(),
) {
    private val http = transport.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .callTimeout(22, TimeUnit.SECONDS)
        .build()

    suspend fun beginQr(
        provider: MusicAccountProvider,
        endpoint: HttpUrl,
        onKeyReceived: (String) -> Unit = {},
    ): MusicQr {
        val channel = if (provider == MusicAccountProvider.QQ) {
            val response = request(provider, endpoint, "login/channels").data()
            val channels = response.optJSONArray("channels") ?: invalidResponse()
            val available = List(channels.length()) { channels.optString(it) }
            if (!response.optBoolean("configured")) throw MusicAccountException(MusicAccountProblem.INVALID_SERVICE)
            listOf(QrChannel.QQ_MUSIC, QrChannel.QQ, QrChannel.WECHAT).firstOrNull { it.parameter in available }
                ?: throw MusicAccountException(MusicAccountProblem.INVALID_SERVICE)
        } else QrChannel.NETEASE
        val channelParameters = if (channel == QrChannel.NETEASE) emptyMap() else mapOf("channel" to channel.parameter)
        val key = request(provider, endpoint, "login/qr/key", channelParameters).data()
            .optString("unikey").takeIf { it.isNotBlank() && it.length <= 16_384 } ?: invalidResponse()
        onKeyReceived(key)
        val image = request(provider, endpoint, "login/qr/create", mapOf("key" to key, "qrimg" to "true"))
            .data().optString("qrimg")
        if (!image.startsWith("data:image/png;base64,") && !image.startsWith("data:image/jpeg;base64,")) invalidResponse()
        return MusicQr(channel, key, image)
    }

    suspend fun pollQr(provider: MusicAccountProvider, endpoint: HttpUrl, key: String): MusicQrStatus {
        val reply = request(provider, endpoint, "login/qr/check", mapOf("key" to key))
        return when (reply.optInt("code")) {
            800 -> throw MusicAccountException(
                if (reply.optString("failureReason") == "qr-timeout" ||
                    listOf("failureReason", "failureStage", "failureHint", "upstreamErrorKey").none { reply.has(it) }) {
                    MusicAccountProblem.EXPIRED
                } else MusicAccountProblem.REJECTED,
            )
            801 -> MusicQrStatus.Waiting
            802 -> MusicQrStatus.Scanned
            803 -> {
                val cookies = reply.optString("cookie")
                val credential = when (provider) {
                    MusicAccountProvider.NETEASE -> {
                        val user = cookieValue(cookies, "MUSIC_U") ?: invalidResponse()
                        listOfNotNull("MUSIC_U=$user", cookieValue(cookies, "__csrf")?.let { "__csrf=$it" }).joinToString("; ")
                    }
                    MusicAccountProvider.QQ -> cookieValue(cookies, "qqmusic_session") ?: invalidResponse()
                }
                MusicQrStatus.Confirmed(MusicAccountSession(endpoint, credential))
            }
            else -> invalidResponse()
        }
    }

    suspend fun cancelQr(provider: MusicAccountProvider, endpoint: HttpUrl, key: String) {
        if (provider == MusicAccountProvider.QQ) request(provider, endpoint, "login/qr/cancel", mapOf("key" to key))
    }

    suspend fun profile(provider: MusicAccountProvider, session: MusicAccountSession): MusicAccountProfile {
        val response = request(provider, session.endpoint, "login/status", credential = session.credential)
        response.requireAccountSuccess()
        val data = response.data()
        data.requireAccountSuccess()
        val profile = data.optJSONObject("profile") ?: invalidResponse()
        val id = when (provider) {
            MusicAccountProvider.NETEASE -> profile.optString("userId")
            MusicAccountProvider.QQ -> profile.firstString("str_musicid", "musicid")
        }
        if (id.isBlank() || id == "0") invalidResponse()
        return MusicAccountProfile(id, profile.firstString("nickname", "nick").take(120))
    }

    suspend fun playlists(
        provider: MusicAccountProvider,
        session: MusicAccountSession,
        profile: MusicAccountProfile,
    ): MusicAccountPlaylists {
        val found = linkedMapOf<String, MusicAccountPlaylist>()
        var offset = 0
        repeat(10) {
            val parameters = when (provider) {
                MusicAccountProvider.NETEASE -> mapOf("uid" to profile.id, "limit" to "50", "offset" to offset.toString())
                MusicAccountProvider.QQ -> if (offset > 0) mapOf("favoriteOffset" to offset.toString()) else emptyMap()
            }
            val response = request(provider, session.endpoint, "user/playlist", parameters, session.credential)
            val code = response.optInt("code")
            if (code == 401 || code == 403 || code == 301) throw MusicAccountException(MusicAccountProblem.EXPIRED)
            if (code != 200) invalidResponse()
            val page = response.optJSONArray("playlist") ?: invalidResponse()
            val previousCount = found.size
            for (index in 0 until page.length()) {
                val item = page.optJSONObject(index) ?: continue
                val id = item.firstString("tid", "dissid", "disstid", "id")
                val name = item.firstString("name", "title", "dissname", "dirname").trim().take(180)
                if (id.length in 1..24 && id.all { it in '0'..'9' } && id.any { it != '0' } && name.isNotEmpty()) {
                    found[id] = MusicAccountPlaylist(id, name)
                }
            }
            if (!response.optBoolean("more")) return MusicAccountPlaylists(found.values.toList(), complete = true)
            val nextOffset = if (provider == MusicAccountProvider.QQ) response.optInt("nextFavoriteOffset") else offset + page.length()
            if (nextOffset <= offset || found.size == previousCount) return MusicAccountPlaylists(found.values.toList(), complete = false)
            offset = nextOffset
        }
        return MusicAccountPlaylists(found.values.toList(), complete = false)
    }

    suspend fun logout(provider: MusicAccountProvider, session: MusicAccountSession) {
        val response = request(provider, session.endpoint, "logout", credential = session.credential)
        if (response.optInt("code") != 200) invalidResponse()
    }

    private fun JSONObject.requireAccountSuccess() {
        when (optInt("code", 200)) {
            200 -> Unit
            301, 401, 403 -> throw MusicAccountException(MusicAccountProblem.EXPIRED)
            else -> invalidResponse()
        }
    }

    private suspend fun request(
        provider: MusicAccountProvider,
        endpoint: HttpUrl,
        path: String,
        parameters: Map<String, String> = emptyMap(),
        credential: String? = null,
    ): JSONObject {
        val url = endpoint.newBuilder().addPathSegments(path).apply {
            parameters.forEach { (key, value) -> addQueryParameter(key, value) }
            addQueryParameter("timestamp", System.currentTimeMillis().toString())
        }.build()
        val request = Request.Builder().url(url)
            .header("Accept", "application/json")
            .header("Cache-Control", "no-store")
            .apply {
                if (credential != null) header(if (provider == MusicAccountProvider.QQ) "X-QQ-Session" else "Cookie", credential)
            }.build()
        return suspendCancellableCoroutine { continuation ->
            val call = http.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    // Do not keep exceptions that may contain a request URL with a QR key.
                    continuation.resumeWithException(IOException())
                }

                override fun onResponse(call: Call, response: Response) {
                    val payload = try {
                        response.use {
                            when (it.code) {
                                401, 403 -> throw MusicAccountException(
                                    if (credential == null) MusicAccountProblem.INVALID_SERVICE else MusicAccountProblem.EXPIRED,
                                )
                                404, 501 -> throw MusicAccountException(MusicAccountProblem.INVALID_SERVICE)
                                in 200..299 -> Unit
                                else -> invalidResponse()
                            }
                            val source = it.body?.source() ?: invalidResponse()
                            if (source.request(2_097_153)) invalidResponse()
                            JSONObject(source.readUtf8())
                        }
                    } catch (error: Exception) {
                        continuation.resumeWithException(error as? MusicAccountException ?: MusicAccountException(MusicAccountProblem.INVALID_RESPONSE))
                        return
                    }
                    continuation.resume(payload)
                }
            })
        }
    }

    private fun JSONObject.data(): JSONObject = optJSONObject("data") ?: invalidResponse()

    private fun invalidResponse(): Nothing = throw MusicAccountException(MusicAccountProblem.INVALID_RESPONSE)

    private fun cookieValue(header: String, name: String): String? = header.split(';').firstNotNullOfOrNull { entry ->
        entry.trim().takeIf { it.substringBefore('=') == name }?.substringAfter('=', "")
            ?.takeIf { it.length in 1..8192 && it.all { c -> c in '!'..'~' && c != '"' && c != ',' && c != '\\' } }
    }

    private fun JSONObject.firstString(vararg fields: String): String = fields.firstNotNullOfOrNull { field ->
        optString(field).takeIf { has(field) && !isNull(field) && it.isNotBlank() }
    }.orEmpty()
}
