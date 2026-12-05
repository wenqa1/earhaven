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
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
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
    val playlistName: String? = null,
) {
    val root get() = webDavRoot(address, BuildConfig.DEBUG)
    val authorization get() = webDavAuthorization(username, password)
    val playlist get() = WebDavPlaylist(id, playlistName)
}

internal data class WebDavPlaylist(val connectionId: String, val name: String?)
internal data class WebDavConnectionInfo(val address: String, val username: String, val playlist: WebDavPlaylist)

internal data class WebDavFolder(val playlist: WebDavPlaylist, val url: HttpUrl, val entries: List<WebDavEntry>) {
    fun playbackUrl(entry: WebDavEntry): String = "$WEBDAV_SCHEME://${playlist.connectionId}${entry.url.encodedPath}"
}

@Singleton
class WebDavRepository @Inject constructor(@ApplicationContext context: Context) {
    private val store = AtomicFile(File(context.noBackupFilesDir, "webdav_connection"))
    private val client = WebDavClient()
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

    internal suspend fun savedConnection(): WebDavConnectionInfo? = withContext(Dispatchers.IO) {
        load()?.let { WebDavConnectionInfo(it.address, it.username, it.playlist) }
    }

    internal suspend fun connect(address: String, user: String, password: String): WebDavFolder = connectionChanges.withLock {
        val root = webDavRoot(address, BuildConfig.DEBUG)
        val username = user.trim()
        val previous = withContext(Dispatchers.IO) { load() }
        val matching = previous?.takeIf { it.root == root && it.username == username }
        val current = SavedWebDav(
            matching?.id ?: UUID.randomUUID().toString(), root.toString(), username,
            password.ifEmpty { matching?.password.orEmpty() },
            matching?.playlistName,
        )
        val entries = client.list(root, root, current.authorization)
        saveConnection(current)
        WebDavFolder(current.playlist, root, entries)
    }

    internal suspend fun renamePlaylist(connectionId: String, name: String): WebDavPlaylist = connectionChanges.withLock {
        val saved = withContext(Dispatchers.IO) { load() }
            ?.takeIf { it.id == connectionId } ?: throw WebDavException(WebDavProblem.STORAGE)
        val updated = SavedWebDav(saved.id, saved.address, saved.username, saved.password, name.trim())
        saveConnection(updated)
        updated.playlist
    }

    internal suspend fun browse(folder: HttpUrl? = null): WebDavFolder? {
        val saved = withContext(Dispatchers.IO) { load() } ?: return null
        val root = saved.root
        val target = folder ?: root
        return WebDavFolder(saved.playlist, target, client.list(root, target, saved.authorization))
    }

    internal suspend fun clear() = connectionChanges.withLock {
        withContext(Dispatchers.IO) {
            synchronized(this@WebDavRepository) {
                storageOperation {
                    store.delete()
                    keyStore().deleteEntry(KEY_ALIAS)
                    if (store.baseFile.exists()) throw WebDavException(WebDavProblem.STORAGE)
                }
            }
            savedPlaylist.value = null
        }
    }

    private suspend fun saveConnection(connection: SavedWebDav) = withContext(Dispatchers.IO) {
        save(connection)
        savedPlaylist.value = connection.playlist
    }

    @OptIn(UnstableApi::class)
    internal fun mediaDataSourceFactory(): DataSource.Factory = ResolvingDataSource.Factory(
        OkHttpDataSource.Factory(client.mediaCalls),
        object : ResolvingDataSource.Resolver {
            override fun resolveDataSpec(dataSpec: DataSpec): DataSpec {
                val reference = dataSpec.uri
                val saved = load() ?: throw WebDavException(WebDavProblem.PLAYBACK)
                val target = resolveWebDavMedia(saved.root, saved.id, reference)
                val headers = saved.authorization?.let { mapOf("Authorization" to it) }.orEmpty()
                return dataSpec.buildUpon().setUri(target.toString()).setHttpRequestHeaders(headers).build()
            }

            override fun resolveReportedUri(uri: Uri): Uri = Uri.parse("$WEBDAV_SCHEME://stream")
        },
    )

    @Synchronized
    private fun load(): SavedWebDav? = storageOperation {
        val encrypted = try {
            store.openRead().use { it.readBytes() }
        } catch (e: FileNotFoundException) {
            if (store.baseFile.exists()) throw e
            return@storageOperation null
        }
        if (encrypted.size < IV_BYTES + TAG_BYTES) throw WebDavException(WebDavProblem.STORAGE)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        val key = keyStore().getKey(KEY_ALIAS, null) as? SecretKey ?: throw WebDavException(WebDavProblem.STORAGE)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BYTES * Byte.SIZE_BITS, encrypted.copyOfRange(0, IV_BYTES)))
        Json.decodeFromString<SavedWebDav>(cipher.doFinal(encrypted, IV_BYTES, encrypted.size - IV_BYTES).decodeToString())
    }

    @Synchronized
    private fun save(saved: SavedWebDav) = storageOperation {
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
        val encrypted = cipher.iv + cipher.doFinal(Json.encodeToString(saved).encodeToByteArray())
        val stream = store.startWrite()
        try {
            stream.write(encrypted)
            stream.fd.sync()
        } catch (e: IOException) {
            store.failWrite(stream)
            throw e
        }
        store.finishWrite(stream)
        if (!store.readFully().contentEquals(encrypted)) throw WebDavException(WebDavProblem.STORAGE)
    }

    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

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
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BYTES = 16
    }
}

internal fun resolveWebDavMedia(root: HttpUrl, connectionId: String, reference: Uri): HttpUrl {
    if (reference.scheme != WEBDAV_SCHEME || reference.encodedAuthority != connectionId ||
        reference.encodedQuery != null || reference.encodedFragment != null
    ) throw WebDavException(WebDavProblem.PLAYBACK)
    val path = reference.encodedPath?.takeIf { it.startsWith('/') && !it.endsWith('/') }
        ?: throw WebDavException(WebDavProblem.PLAYBACK)
    val target = root.newBuilder().encodedPath(path).build()
    if (!target.isWithinWebDav(root) || !LocalAudioFormats.isSupported(target.pathSegments.last())) {
        throw WebDavException(WebDavProblem.PLAYBACK)
    }
    return target
}
