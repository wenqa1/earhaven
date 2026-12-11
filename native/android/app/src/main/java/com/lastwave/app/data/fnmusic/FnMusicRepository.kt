package com.lastwave.app.data.fnmusic

import android.net.Uri
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.okhttp.OkHttpDataSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

internal const val FN_MUSIC_SCHEME = "earhaven-fnmusic"
internal const val FN_MUSIC_PAGE_SIZE = 50

internal enum class FnMusicProblem { ADDRESS, AUTH, NETWORK, SERVER, STORAGE }

internal class FnMusicException(val problem: FnMusicProblem) : IOException()

internal data class FnMusicConnection(val id: String, val address: String, val displayName: String) {
    fun reference(trackId: String): String {
        if (!isFnMusicId(id) || !isFnMusicId(trackId)) throw FnMusicException(FnMusicProblem.ADDRESS)
        return "$FN_MUSIC_SCHEME://$id/$trackId"
    }
}

internal data class FnMusicPlaylist(val id: String, val name: String)
internal data class FnMusicTrack(
    val id: String,
    val title: String,
    val artist: String,
    val album: String?,
    val durationMs: Long?,
)
internal data class FnMusicPage(val tracks: List<FnMusicTrack>, val total: Int)

@Singleton
class FnMusicRepository @Inject internal constructor(
    private val storage: FnMusicStorage,
    private val client: FnMusicClient,
) {
    private val connectionChanges = Mutex()
    private val storageMonitor = Any()

    internal suspend fun connection(): FnMusicConnection? = withContext(Dispatchers.IO) {
        readSession()?.connection
    }

    internal suspend fun connect(address: String, username: String, password: String): FnMusicConnection =
        connectionChanges.withLock {
            val origin = fnMusicOrigin(address)
            val account = username.trim()
            if (account.isEmpty() || account.length > 256 || password.isEmpty() || password.length > 4096) {
                throw FnMusicException(FnMusicProblem.AUTH)
            }
            client.verifyServer(origin)
            val deviceId = withContext(Dispatchers.IO) { synchronized(storageMonitor) { storage.deviceId() } }
            val token = client.signIn(origin, account, password, deviceId)
            val displayName = client.accountName(origin, token) ?: account
            val connection = FnMusicConnection(UUID.randomUUID().toString(), origin.toString().removeSuffix("/"), displayName)
            withContext(Dispatchers.IO) {
                synchronized(storageMonitor) { storage.save(FnMusicSession(connection, token)) }
            }
            connection
        }

    internal suspend fun playlists(): List<FnMusicPlaylist> =
        client.playlists(requireSession())

    internal suspend fun tracks(playlistId: String?, page: Int): FnMusicPage =
        client.tracks(requireSession(), playlistId, page)

    internal suspend fun disconnect() = connectionChanges.withLock {
        val session = withContext(Dispatchers.IO + NonCancellable) {
            synchronized(storageMonitor) {
                val saved = try {
                    storage.load()
                } catch (_: FnMusicException) {
                    null
                }
                storage.clear(resetDeviceId = false)
                saved
            }
        }
        try {
            if (session != null) client.signOut(session)
        } catch (_: FnMusicException) {
        }
    }

    internal suspend fun clear() = connectionChanges.withLock {
        withContext(Dispatchers.IO + NonCancellable) {
            synchronized(storageMonitor) { storage.clear(resetDeviceId = true) }
        }
    }

    /** Raw encrypted queue record. Playback owns the JSON schema. */
    internal fun loadPlaybackQueue(): String? =
        synchronized(storageMonitor) { storage.loadQueue() }

    internal fun savePlaybackQueue(encoded: String) =
        synchronized(storageMonitor) { storage.saveQueue(encoded) }

    internal fun clearPlaybackQueue() =
        synchronized(storageMonitor) { storage.clearQueue() }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    internal fun mediaDataSourceFactory(): DataSource.Factory = DataSource.Factory {
        FnMusicDataSource(::readSession, client)
    }

    private suspend fun requireSession(): FnMusicSession =
        withContext(Dispatchers.IO) { readSession() ?: throw FnMusicException(FnMusicProblem.AUTH) }

    private fun readSession(): FnMusicSession? = synchronized(storageMonitor) { storage.load() }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private class FnMusicDataSource(
    private val session: () -> FnMusicSession?,
    private val client: FnMusicClient,
) : BaseDataSource(true) {
    private var delegate: DataSource? = null
    private var reference: Uri? = null

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        val uri = dataSpec.uri
        val saved = session() ?: throw FnMusicException(FnMusicProblem.AUTH)
        val trackId = uri.encodedPath?.removePrefix("/")?.takeIf(::isFnMusicId)
        if (uri.scheme != FN_MUSIC_SCHEME || uri.encodedAuthority != saved.connection.id ||
            uri.encodedQuery != null || uri.encodedFragment != null || trackId == null ||
            dataSpec.httpMethod != DataSpec.HTTP_METHOD_GET || dataSpec.httpBody != null
        ) throw FnMusicException(FnMusicProblem.ADDRESS)

        val url = client.streamUrl(saved, trackId)
        val upstream = OkHttpDataSource.Factory(client.mediaCalls(url, saved.token)).createDataSource()
        val length = try {
            upstream.open(dataSpec.buildUpon().setUri(url.toString()).setHttpRequestHeaders(emptyMap()).build())
        } catch (error: IOException) {
            runCatching { upstream.close() }
            throw error.toFnMusicFailure()
        }
        delegate = upstream
        reference = uri
        transferStarted(dataSpec)
        return length
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val count = try {
            checkNotNull(delegate).read(buffer, offset, length)
        } catch (error: IOException) {
            throw error.toFnMusicFailure()
        }
        if (count > 0) bytesTransferred(count)
        return count
    }

    override fun getUri(): Uri? = reference

    override fun close() {
        val upstream = delegate ?: return
        delegate = null
        reference = null
        try {
            upstream.close()
        } catch (error: IOException) {
            throw error.toFnMusicFailure()
        } finally {
            transferEnded()
        }
    }

    private fun IOException.toFnMusicFailure(): FnMusicException =
        (this as? FnMusicException) ?: (cause as? FnMusicException) ?: FnMusicException(FnMusicProblem.NETWORK)
}
