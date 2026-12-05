package com.lastwave.app.data.webdav

import android.content.Context
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.lastwave.app.BuildConfig
import com.lastwave.app.data.generate.LocalAudioFormats
import com.lastwave.app.data.videoimport.VideoAudioSnapshot
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
private class SavedWebDav(
    val id: String,
    val address: String,
    val username: String,
    val password: String,
) {
    val root get() = webDavRoot(address, BuildConfig.DEBUG)
    val authorization get() = webDavAuthorization(username, password)
}

private class LoadedWebDav(val connection: SavedWebDav, val previewPlaylist: WebDavPlaylist?)

@Serializable
internal data class WebDavPlaylist(val connectionId: String, val name: String?)
internal data class WebDavConnectionInfo(val address: String, val username: String, val playlist: WebDavPlaylist)

internal data class WebDavFolder(val playlist: WebDavPlaylist, val url: HttpUrl, val entries: List<WebDavEntry>) {
    fun reference(entry: WebDavEntry): String = "$WEBDAV_SCHEME://${playlist.connectionId}${entry.url.encodedPath}"
}

@Singleton
class WebDavRepository internal constructor(
    directory: File,
    private val keyStore: () -> KeyStore,
    private val client: WebDavClient = WebDavClient(),
) {
    @Inject constructor(@ApplicationContext context: Context) : this(
        context.noBackupFilesDir,
        { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } },
    )

    private val store = AtomicFile(File(directory, "webdav_connection"))
    private val playlistStore = AtomicFile(File(directory, "webdav_playlist"))
    private val videoPreviewDirectory by lazy {
        File(directory, "webdav-video-preview").apply {
            // A previous process can leave previews behind. Durable conversions own a separate snapshot.
            clearVideoPreviews(this)
        }
    }
    private val videoDownloads = mutableSetOf<Job>()
    private val connectionChanges = Mutex()
    private val savedPlaylist = MutableStateFlow<WebDavPlaylist?>(null)
    internal val playlist = savedPlaylist.onStart {
        connectionChanges.withLock {
            savedPlaylist.value = try {
                savedConnection()?.playlist
            } catch (_: WebDavException) {
                // The WebDAV screen handles storage errors and lets the user remove the connection.
                null
            }
        }
    }

    internal suspend fun savedConnection(): WebDavConnectionInfo? = withContext(Dispatchers.IO) { loadConnectionInfo() }

    internal suspend fun cleanInterruptedVideoPreviews() {
        withContext(Dispatchers.IO) { videoPreviewDirectory }
    }

    internal suspend fun connect(address: String, user: String, password: String): WebDavFolder = connectionChanges.withLock {
        val root = webDavRoot(address, BuildConfig.DEBUG)
        val username = user.trim()
        val previous = withContext(Dispatchers.IO) { load() }
        val matching = previous?.takeIf { it.connection.root == root && it.connection.username == username }
        val current = SavedWebDav(
            matching?.connection?.id ?: UUID.randomUUID().toString(), root.toString(), username,
            password.ifEmpty { matching?.connection?.password.orEmpty() },
        )
        val entries = client.list(root, root, current.authorization)
        val playlist = withContext(Dispatchers.IO) { saveConnection(current, matching) }
        WebDavFolder(playlist, root, entries)
    }

    internal suspend fun renamePlaylist(connectionId: String, name: String): WebDavPlaylist = connectionChanges.withLock {
        withContext(Dispatchers.IO) {
            synchronized(this@WebDavRepository) {
                val saved = load()?.takeIf { it.connection.id == connectionId }
                    ?: throw WebDavException(WebDavProblem.STORAGE)
                if (saved.previewPlaylist != null) migratePreviewConnection(saved)
                val updated = WebDavPlaylist(connectionId, name.trim())
                writeEncrypted(playlistStore, Json.encodeToString(updated))
                savedPlaylist.value = updated
                updated
            }
        }
    }

    internal suspend fun browse(folder: HttpUrl? = null): WebDavFolder? {
        val (saved, playlist) = withContext(Dispatchers.IO) {
            synchronized(this@WebDavRepository) {
                load()?.let { it.connection to playlistFor(it) }
            }
        } ?: return null
        val root = saved.root
        val target = folder ?: root
        return WebDavFolder(playlist, target, client.list(root, target, saved.authorization))
    }

    internal suspend fun downloadVideo(reference: Uri, onProgress: (Int) -> Unit): VideoAudioSnapshot {
        var delivered: VideoAudioSnapshot? = null
        try {
            return supervisorScope {
                val download = connectionChanges.withLock {
                    val (saved, previews) = withContext(Dispatchers.IO) {
                        val connection = load()?.connection ?: throw WebDavException(WebDavProblem.VIDEO_DOWNLOAD)
                        connection to videoPreviewDirectory
                    }
                    async(start = CoroutineStart.LAZY) {
                        val root = saved.root
                        val target = resolveWebDavFile(root, saved.id, reference, WebDavProblem.VIDEO_DOWNLOAD)
                        client.downloadVideo(root, target, saved.authorization, previews, onProgress).also { delivered = it }
                    }.also { synchronized(videoDownloads) { videoDownloads.add(it) } }
                }
                try {
                    download.await()
                } finally {
                    withContext(NonCancellable) {
                        download.join()
                        synchronized(videoDownloads) { videoDownloads.remove(download) }
                    }
                }
            }
        } catch (error: Exception) {
            delivered?.let { withContext(NonCancellable + Dispatchers.IO) { it.file.delete() } }
            throw error
        }
    }

    internal suspend fun clear() = clearConnection(clearPreviews = false)

    internal suspend fun clearAllSavedData() = clearConnection(clearPreviews = true)

    private suspend fun clearConnection(clearPreviews: Boolean) = connectionChanges.withLock {
        val downloads = synchronized(videoDownloads) { videoDownloads.toList() }
        downloads.forEach { it.cancel() }
        downloads.joinAll()
        withContext(Dispatchers.IO) {
            synchronized(this@WebDavRepository) {
                storageOperation {
                    // Closing a connection can race service startup. Submitted previews belong to the converter.
                    if (clearPreviews) clearVideoPreviews(videoPreviewDirectory)
                    deleteFile(playlistStore)
                    deleteFile(store)
                    keyStore().deleteEntry(KEY_ALIAS)
                }
            }
            savedPlaylist.value = null
        }
    }

    @Synchronized
    private fun loadConnectionInfo(): WebDavConnectionInfo? {
        val saved = load() ?: return null
        val connection = saved.connection
        val playlist = if (saved.previewPlaylist == null) playlistFor(saved) else {
            try {
                migratePreviewConnection(saved)
            } catch (_: WebDavException) {
                playlistFor(saved)
            }
        }
        return WebDavConnectionInfo(connection.address, connection.username, playlist)
    }

    private fun migratePreviewConnection(saved: LoadedWebDav): WebDavPlaylist {
        val playlist = playlistFor(saved, preservePreviewName = true)
        writeConnection(saved.connection)
        return playlist
    }

    @Synchronized
    private fun saveConnection(connection: SavedWebDav, matching: LoadedWebDav?): WebDavPlaylist {
        val playlist = matching?.let { playlistFor(it, preservePreviewName = true) }
            ?: WebDavPlaylist(connection.id, null)
        writeConnection(connection)
        if (matching == null) playlistStore.delete()
        savedPlaylist.value = playlist
        return playlist
    }

    private fun playlistFor(saved: LoadedWebDav, preservePreviewName: Boolean = false): WebDavPlaylist {
        val connectionId = saved.connection.id
        val stored = try {
            storageOperation {
                readEncrypted(playlistStore)?.let { Json.decodeFromString<WebDavPlaylist>(it) }
                    ?.takeIf { it.connectionId == connectionId }
            }
        } catch (_: WebDavException) {
            null
        }
        val preview = saved.previewPlaylist?.takeIf { it.name != null }
            ?: return stored ?: WebDavPlaylist(connectionId, null)
        // The first preview wrote renames to the connection, so a separate name can be older.
        if (preservePreviewName && preview != stored) writeEncrypted(playlistStore, Json.encodeToString(preview))
        return preview
    }

    @OptIn(UnstableApi::class)
    internal fun mediaDataSourceFactory(): DataSource.Factory = ResolvingDataSource.Factory(
        OkHttpDataSource.Factory(client.mediaCalls),
        object : ResolvingDataSource.Resolver {
            override fun resolveDataSpec(dataSpec: DataSpec): DataSpec {
                val reference = dataSpec.uri
                val saved = load()?.connection ?: throw WebDavException(WebDavProblem.PLAYBACK)
                val target = resolveWebDavMedia(saved.root, saved.id, reference)
                val headers = saved.authorization?.let { mapOf("Authorization" to it) }.orEmpty()
                return dataSpec.buildUpon().setUri(target.toString()).setHttpRequestHeaders(headers).build()
            }

            override fun resolveReportedUri(uri: Uri): Uri = Uri.parse("$WEBDAV_SCHEME://stream")
        },
    )

    @Synchronized
    private fun load(): LoadedWebDav? = storageOperation {
        val contents = readEncrypted(store) ?: return@storageOperation null
        val fields = Json.parseToJsonElement(contents).jsonObject
        val previewName = fields[PREVIEW_PLAYLIST_NAME]
        val connection = Json.decodeFromJsonElement<SavedWebDav>(
            if (previewName == null) fields else JsonObject(fields - PREVIEW_PLAYLIST_NAME),
        )
        val previewPlaylist = previewName?.let {
            val name = (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.content
                ?.takeIf { value -> value.isNotBlank() }
            WebDavPlaylist(connection.id, name)
        }
        LoadedWebDav(connection, previewPlaylist)
    }

    private fun writeConnection(connection: SavedWebDav) = writeEncrypted(store, Json.encodeToString(connection))

    private fun clearVideoPreviews(directory: File) {
        directory.listFiles().orEmpty().filter { it.name.startsWith("video-") && it.name.endsWith(".part") }.forEach {
            if (!it.delete() && it.exists()) throw WebDavException(WebDavProblem.VIDEO_STORAGE)
        }
    }

    private fun deleteFile(file: AtomicFile) {
        file.delete()
        val baseFile = file.baseFile
        if (baseFile.exists() || File("${baseFile.path}.new").exists() || File("${baseFile.path}.bak").exists()) {
            throw WebDavException(WebDavProblem.STORAGE)
        }
    }

    private fun readEncrypted(file: AtomicFile): String? {
        val encrypted = try {
            file.openRead().use { it.readBytes() }
        } catch (e: FileNotFoundException) {
            if (file.baseFile.exists()) throw e
            return null
        }
        if (encrypted.size < IV_BYTES + TAG_BYTES) throw WebDavException(WebDavProblem.STORAGE)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        val key = keyStore().getKey(KEY_ALIAS, null) as? SecretKey ?: throw WebDavException(WebDavProblem.STORAGE)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BYTES * Byte.SIZE_BITS, encrypted.copyOfRange(0, IV_BYTES)))
        return cipher.doFinal(encrypted, IV_BYTES, encrypted.size - IV_BYTES).decodeToString()
    }

    private fun writeEncrypted(file: AtomicFile, contents: String) = storageOperation {
        val key = keyStore().getKey(KEY_ALIAS, null) as? SecretKey
            ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build())
                generateKey()
            }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        check(cipher.iv.size == IV_BYTES)
        val encrypted = cipher.iv + cipher.doFinal(contents.encodeToByteArray())
        val stream = file.startWrite()
        try {
            stream.write(encrypted)
            stream.fd.sync()
        } catch (e: IOException) {
            file.failWrite(stream)
            throw e
        }
        file.finishWrite(stream)
        if (!file.readFully().contentEquals(encrypted)) throw WebDavException(WebDavProblem.STORAGE)
    }

    private inline fun <T> storageOperation(block: () -> T): T = try {
        block()
    } catch (_: ProviderException) {
        throw WebDavException(WebDavProblem.STORAGE)
    } catch (_: GeneralSecurityException) {
        throw WebDavException(WebDavProblem.STORAGE)
    } catch (_: IllegalArgumentException) {
        throw WebDavException(WebDavProblem.STORAGE)
    } catch (_: IOException) {
        throw WebDavException(WebDavProblem.STORAGE)
    }

    private companion object {
        const val KEY_ALIAS = "earhaven.webdav.connection"
        const val PREVIEW_PLAYLIST_NAME = "playlistName"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BYTES = 16
    }
}

internal fun resolveWebDavMedia(root: HttpUrl, connectionId: String, reference: Uri): HttpUrl {
    val target = resolveWebDavFile(root, connectionId, reference, WebDavProblem.PLAYBACK)
    if (!LocalAudioFormats.isSupported(target.pathSegments.last())) throw WebDavException(WebDavProblem.PLAYBACK)
    return target
}

private fun resolveWebDavFile(root: HttpUrl, connectionId: String, reference: Uri, problem: WebDavProblem): HttpUrl {
    if (reference.scheme != WEBDAV_SCHEME || reference.encodedAuthority != connectionId ||
        reference.encodedQuery != null || reference.encodedFragment != null
    ) throw WebDavException(problem)
    val path = reference.encodedPath?.takeIf { it.startsWith('/') && !it.endsWith('/') }
        ?: throw WebDavException(problem)
    val target = root.newBuilder().encodedPath(path).build()
    if (!target.isWithinWebDav(root)) throw WebDavException(problem)
    return target
}
