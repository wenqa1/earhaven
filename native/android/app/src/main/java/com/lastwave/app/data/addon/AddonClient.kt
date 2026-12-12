package com.lastwave.app.data.addon

import android.util.Log
import com.lastwave.app.data.lossless.NativeSecrets
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/** A user-supplied addon base URL asked for cleartext HTTP, which addons never use. */
class AddonHttpsRequiredException : IllegalArgumentException("Addon URL must use https")

/**
 * Client for speaking to an Addon server over HTTPS.
 *
 * Implements the standard Addon HTTP protocol:
 *  - /manifest.json
 *  - /search?q=...&quality=...&atmos=...
 *  - /stream/{id}?quality=...&atmos=...
 *
 * Only the FnOS music module may use plain HTTP (see #109); every addon request
 * is rejected before it leaves the app when the base URL is `http://`.
 */
class AddonClient(
    rawBaseUrl: String,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build(),
    private val clientSecret: String? = null,
    private val nativeSecrets: NativeSecrets? = null,
) {
    val baseUrl: String = normalizeBase(rawBaseUrl)

    /** Cleartext addon traffic is refused; only the FnOS module keeps http. */
    private val usesCleartextBase: Boolean = baseUrl.startsWith("http://", ignoreCase = true)

    private fun cleartextFailure(): AddonHttpsRequiredException? =
        if (usesCleartextBase) AddonHttpsRequiredException() else null

    /**
     * Addon traffic never follows a cross-scheme redirect, so an https endpoint
     * cannot downgrade a signed request (token + signature) to cleartext HTTP.
     * The derived client shares the caller's pool, dispatcher and interceptors.
     */
    private val transport: OkHttpClient = client.newBuilder()
        .followSslRedirects(false)
        .build()

    /** A redirect OkHttp refused to follow is an https→http downgrade here. */
    private fun isRefusedRedirect(code: Int): Boolean =
        code == 301 || code == 302 || code == 303 || code == 307 || code == 308

    private val json = Json {
        isLenient = true
        ignoreUnknownKeys = true
        explicitNulls = false
        coerceInputValues = true
    }

    private fun signRequest(urlStr: String, method: String, reqBuilder: Request.Builder) {
        // 1. Try native in-memory signing first (never exposes secret to Java memory or strings)
        val nativeSigned = nativeSecrets?.signAddonRequest(urlStr, method)
        if (nativeSigned != null) {
            reqBuilder.header("X-LW-TS", nativeSigned.first)
            reqBuilder.header("X-LW-Sign", nativeSigned.second)
            return
        }
        Log.d(TAG, "Native addon signing unavailable; using fallback signer")

        // 2. Fallback to explicit caller-provided secret (tests/injection) only
        val secret = clientSecret?.takeIf { it.isNotBlank() } ?: return
        try {
            val uri = java.net.URI(urlStr)
            val path = uri.path ?: "/"
            val tokenMatch = Regex("""/a/([^/]+)""").find(path)
            val token = tokenMatch?.groupValues?.get(1) ?: return
            val ts = (System.currentTimeMillis() / 1000L).toString()
            val message = "$ts\n${method.uppercase()}\n$path\n$token"
            val mac = javax.crypto.Mac.getInstance("HmacSHA256")
            mac.init(javax.crypto.spec.SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
            val sign = mac.doFinal(message.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
            reqBuilder.header("X-LW-TS", ts)
            reqBuilder.header("X-LW-Sign", sign)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to sign addon request (${e.javaClass.simpleName})")
        }
    }

    suspend fun manifest(): Result<AddonManifest> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank()) return@withContext Result.failure(IllegalArgumentException("Empty addon URL"))
        cleartextFailure()?.let { return@withContext Result.failure(it) }
        val url = if (baseUrl.endsWith("/manifest.json")) baseUrl else "$baseUrl/manifest.json"
        try {
            val reqBuilder = Request.Builder().url(url).get()
            signRequest(url, "GET", reqBuilder)
            val req = reqBuilder.build()
            transport.newCall(req).awaitAddonResponse().let { res ->
                Log.i("EarHavenAddonHttp", "operation=manifest elapsedMs=${res.elapsedMs} cache=${res.cacheState ?: "UNKNOWN"} timings=${res.timingMs}")
                if (isRefusedRedirect(res.code)) {
                    Log.w(TAG, "Refusing addon manifest redirect (https required)")
                    return@withContext Result.failure(AddonHttpsRequiredException())
                }
                if (!res.isSuccessful) {
                    return@withContext Result.failure(Exception("Manifest request failed (HTTP ${res.code})"))
                }
                val body = res.body
                val manifest = json.decodeFromString<AddonManifest>(body)
                Result.success(manifest)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun probeSearch(): Result<Int> = withContext(Dispatchers.IO) {
        search("test", "lossless", false).map { it.size }
    }

    suspend fun search(
        query: String,
        quality: String,
        atmos: Boolean = false,
        warmTarget: String? = null,
    ): Result<List<AddonTrack>> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank()) return@withContext Result.failure(IllegalArgumentException("Empty addon URL"))
        cleartextFailure()?.let { return@withContext Result.failure(it) }
        val q = query.trim()
        if (q.isBlank()) return@withContext Result.success(emptyList())

        val encodedQ = URLEncoder.encode(q, "UTF-8")
        val atmosParam = if (atmos) "auto" else "none"
        val url = "$baseUrl/search?q=$encodedQ&quality=$quality&atmos=$atmosParam"

        try {
            val reqBuilder = Request.Builder().url(url).get()
            if (!warmTarget.isNullOrBlank()) reqBuilder.header("X-LW-Warm-Target", warmTarget)
            signRequest(url, "GET", reqBuilder)
            val req = reqBuilder.build()
            transport.newCall(req).awaitAddonResponse().let { res ->
                Log.i("EarHavenAddonHttp", "operation=search elapsedMs=${res.elapsedMs} cache=${res.cacheState ?: "UNKNOWN"} timings=${res.timingMs}")
                if (isRefusedRedirect(res.code)) {
                    Log.w(TAG, "Refusing addon search redirect (https required)")
                    return@withContext Result.failure(AddonHttpsRequiredException())
                }
                if (!res.isSuccessful) {
                    return@withContext Result.failure(Exception("Search failed (HTTP ${res.code})"))
                }
                val body = res.body
                val rootElement = runCatching { json.parseToJsonElement(body) }.getOrNull()
                val tracks = when (rootElement) {
                    is JsonArray -> decodeTracks(rootElement)
                    is JsonObject -> {
                        val tracksElement = rootElement["tracks"] ?: rootElement["data"] ?: rootElement["results"] ?: rootElement["items"]
                        if (tracksElement is JsonArray) decodeTracks(tracksElement) else null
                    }
                    else -> null
                } ?: json.decodeFromString<AddonSearchResponse>(body).tracks
                Result.success(tracks)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Search request failed (${e.javaClass.simpleName})")
            Result.failure(e)
        }
    }

    /** One malformed entry must not discard every other result. */
    private fun decodeTracks(items: JsonArray): List<AddonTrack> =
        items.mapNotNull { item ->
            runCatching { json.decodeFromJsonElement<AddonTrack>(item) }.getOrNull()
                ?.takeIf { it.id.isNotBlank() && it.title.isNotBlank() }
        }

    /**
     * Asks the addon to prepare (not return) the plan `/stream` would build for
     * this exact id/tier, so the real play request is a cache hit.
     *
     * ## Addon contract (optional route — for addon developers)
     *
     * `GET {base}/prewarm/{id}?quality={atmos|hi_res|lossless|high|low}&atmos={auto|none}`
     *
     * - `{id}` and the query use exactly the values the app will later send to
     *   `GET {base}/stream/{id}`; the app picks them with the same matcher it
     *   plays with, so implementers should prepare *that* id/tier, not their own
     *   top search hit.
     * - Signed like `/stream` (`X-LW-TS` / `X-LW-Sign`) when client auth is on.
     * - Must return immediately and do the work in the background:
     *   `202 {"state":"started"|"duplicate"}` — queued, or already preparing/cached;
     *   `503 {"state":"busy"}` — background capacity full, nothing queued;
     *   `429 {"state":"quota"}` — the token cannot play today, nothing queued;
     *   `400` invalid id, `403` client auth failed, `404` route not supported.
     * - Must be FREE: never consume play quota and never return the plan, key
     *   or media URLs. The later `/stream` call is what charges, and should
     *   join an in-flight preparation (single-flight) or read the cached plan.
     * - Should cap concurrent background preparations (reference addon: 4) and
     *   validate `{id}` before any upstream request.
     *
     * Every failure here is silent: the app treats anything but 202 as "not
     * warmed" and plays normally, so addons without the route lose nothing.
     * Reference implementation: amz-addon `src/addon/routes.ts` (`handlePrewarm`).
     *
     * @return true only when the addon accepted the warm-up (HTTP 202).
     */
    suspend fun prewarm(trackId: String, quality: String, atmos: Boolean): Boolean = withContext(Dispatchers.IO) {
        val cleanId = trackId.trim()
        if (usesCleartextBase) {
            Log.w(TAG, "Refusing cleartext addon prewarm (https required)")
            return@withContext false
        }
        if (baseUrl.isBlank() || cleanId.isBlank()) return@withContext false
        val url = "$baseUrl/prewarm/$cleanId?quality=$quality&atmos=${if (atmos) "auto" else "none"}"
        try {
            val reqBuilder = Request.Builder().url(url).get()
            signRequest(url, "GET", reqBuilder)
            transport.newCall(reqBuilder.build()).awaitAddonResponse().let { res ->
                Log.i("EarHavenAddonHttp", "operation=prewarm elapsedMs=${res.elapsedMs} status=${res.code}")
                res.code == 202
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    suspend fun stream(
        trackId: String,
        quality: String,
        atmos: Boolean = false,
        isDownload: Boolean = false,
    ): Result<AddonStream> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank()) return@withContext Result.failure(IllegalArgumentException("Empty addon URL"))
        cleartextFailure()?.let { return@withContext Result.failure(it) }
        val cleanId = trackId.trim()
        if (cleanId.isBlank()) return@withContext Result.failure(IllegalArgumentException("Empty track id"))

        val atmosParam = if (atmos) "auto" else "none"
        val url = "$baseUrl/stream/$cleanId?quality=$quality&atmos=$atmosParam"

        try {
            val reqBuilder = Request.Builder().url(url).get()
            val useStreamIntent = !isDownload || atmos || quality.equals("atmos", ignoreCase = true)
            if (useStreamIntent) {
                reqBuilder.header("X-LW-Intent", "stream")
                reqBuilder.header("User-Agent", "EarHaven-Player/1.0")
            } else {
                reqBuilder.header("X-LW-Intent", "download")
                reqBuilder.header("User-Agent", "EarHaven-Downloader/1.0")
            }
            signRequest(url, "GET", reqBuilder)
            val req = reqBuilder.build()
            transport.newCall(req).awaitAddonResponse().let { res ->
                Log.i("EarHavenAddonHttp", "operation=stream elapsedMs=${res.elapsedMs} cache=${res.cacheState ?: "UNKNOWN"} timings=${res.timingMs}")
                if (isRefusedRedirect(res.code)) {
                    Log.w(TAG, "Refusing addon stream redirect (https required)")
                    return@withContext Result.failure(AddonHttpsRequiredException())
                }
                if (!res.isSuccessful) {
                    return@withContext Result.failure(Exception("Stream failed (HTTP ${res.code})"))
                }
                val body = res.body
                val rootJson = runCatching { json.parseToJsonElement(body) }.getOrNull()
                val streamElement = (rootJson as? JsonObject)?.let { obj ->
                    obj["stream"] ?: obj["data"] ?: obj
                } ?: rootJson
                val parsed = if (streamElement != null && streamElement != rootJson) {
                    runCatching { json.decodeFromJsonElement<AddonStream>(streamElement) }
                        .getOrElse { json.decodeFromString<AddonStream>(body) }
                } else {
                    json.decodeFromString<AddonStream>(body)
                }
                val fallbackDepth = parsed.bitDepth
                    ?: extractBitDepthFromElement(streamElement)
                    ?: extractBitDepthFromElement(rootJson)
                val fallbackRate = extractSampleRateFromElement(streamElement)
                    ?: extractSampleRateFromElement(rootJson)
                    ?: parsed.sampleRate
                val finalStream = parsed.copy(
                    rawBitDepth = (fallbackDepth ?: parsed.bitDepth)?.let { JsonPrimitive(it) } ?: parsed.rawBitDepth,
                    rawSampleRate = (fallbackRate.takeIf { it > 0.0 } ?: parsed.sampleRate).let { JsonPrimitive(it) },
                )
                Result.success(finalStream)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Stream request failed (${e.javaClass.simpleName})")
            Result.failure(e)
        }
    }

    suspend fun health(): AddonHealth = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank()) return@withContext AddonHealth.Rejected("Addon URL cannot be empty")
        if (usesCleartextBase) {
            Log.w(TAG, "Refusing cleartext addon health check (https required)")
            return@withContext AddonHealth.Rejected(HTTPS_REQUIRED_REASON)
        }
        manifest().fold(
            onSuccess = { m ->
                val info = listOfNotNull(
                    m.displayName.takeIf { it.isNotBlank() },
                    m.version.takeIf { it.isNotBlank() }?.let { "v$it" }
                ).joinToString(" ").ifBlank { null }
                AddonHealth.Ok(info)
            },
            onFailure = { err ->
                if (probeSearch().isSuccess) {
                    AddonHealth.Ok("Connected (search active)")
                } else {
                    AddonHealth.Unreachable(err.message ?: "Could not connect to addon")
                }
            }
        )
    }

    companion object {
        private const val TAG = "AddonClient"
        internal const val HTTPS_REQUIRED_REASON = "HTTPS required"

        /** True when [rawBaseUrl] resolves to cleartext HTTP, which addons must not use. */
        fun requiresHttps(rawBaseUrl: String): Boolean =
            normalizeBase(rawBaseUrl).startsWith("http://", ignoreCase = true)

        fun normalizeBase(raw: String): String {
            if (raw.isBlank()) return ""
            // 1. Strip all ASCII whitespace, Unicode invisible / zero-width characters and BOM
            val sanitized = raw
                .replace(Regex("""[\u200B-\u200D\uFEFF\u00A0\u200E\u200F\u0000-\u001F]"""), "")
                .trim()
                .trimEnd('/')

            if (sanitized.isBlank()) return ""

            // 2. Ensure scheme is present (default to https:// if omitted by user)
            val withScheme = if (!sanitized.startsWith("http://", ignoreCase = true) &&
                !sanitized.startsWith("https://", ignoreCase = true)
            ) {
                "https://$sanitized"
            } else {
                sanitized
            }

            // 3. Strip query parameters and hash fragments
            val withoutQuery = withScheme.substringBefore('?').substringBefore('#').trimEnd('/')

            // 4. Strip known trailing endpoints (e.g. /manifest.json, /manifest, /search, /stream)
            val knownSuffixes = listOf(
                "/manifest.json",
                "/manifest",
                "/search",
                "/stream",
            )
            var cleanUrl = withoutQuery
            for (suffix in knownSuffixes) {
                if (cleanUrl.endsWith(suffix, ignoreCase = true)) {
                    cleanUrl = cleanUrl.substring(0, cleanUrl.length - suffix.length).trimEnd('/')
                    break
                }
            }

            return cleanUrl
        }
    }
}
