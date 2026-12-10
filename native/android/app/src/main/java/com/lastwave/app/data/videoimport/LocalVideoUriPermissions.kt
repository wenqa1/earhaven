package com.lastwave.app.data.videoimport

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.lastwave.app.playback.PlayableTrack
import com.lastwave.app.playback.isLocalVideo
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

@Singleton
class LocalVideoUriPermissions @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val resolver = context.contentResolver
    private val store = LocalVideoUriGrantStore(File(context.noBackupFilesDir, "local-video-uri-grants"))
    private val releaseScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val owned = store.load()
    private var activeQueue = emptySet<String>()
    private var savedQueue = emptySet<String>()
    private var conversionSource: String? = null

    internal fun take(uri: Uri): Boolean = synchronized(lock) {
        check(uri.scheme == ContentResolver.SCHEME_CONTENT) { "Expected a document video URI" }
        val key = uri.toString()
        if (key in owned && hasPersistedRead(uri)) return@synchronized false
        if (hasPersistedRead(uri)) return@synchronized false
        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        owned += key
        try {
            store.save(owned)
        } catch (error: Exception) {
            owned -= key
            runCatching { resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            throw error
        }
        true
    }

    internal fun release(uri: Uri, ownedByLegacyTask: Boolean = false) {
        synchronized(lock) {
            val key = uri.toString()
            if (ownedByLegacyTask && hasPersistedRead(uri)) owned += key
            releaseIfUnused(key)
        }
    }

    internal fun adoptLegacyOwnership(uri: Uri) {
        synchronized(lock) {
            if (hasPersistedRead(uri)) {
                owned += uri.toString()
                store.save(owned)
            }
        }
    }

    internal fun setConversionSource(uri: Uri?) {
        synchronized(lock) {
            conversionSource = uri?.toString()
            releaseUnreferenced()
        }
    }

    internal fun updateActiveQueue(queue: List<PlayableTrack>) {
        synchronized(lock) {
            val next = queue.asSequence().filter(PlayableTrack::isLocalVideo).mapNotNull { it.playbackUrl }.toSet()
            if (activeQueue == next) return
            activeQueue = next
            releaseScope.launch { synchronized(lock) { releaseUnreferenced() } }
        }
    }

    internal fun updateSavedQueue(queue: List<PlayableTrack>) {
        synchronized(lock) {
            val next = queue.asSequence().filter(PlayableTrack::isLocalVideo).mapNotNull { it.playbackUrl }.toSet()
            if (savedQueue == next) return
            savedQueue = next
            releaseScope.launch { synchronized(lock) { releaseUnreferenced() } }
        }
    }

    internal fun clearQueues() {
        updateActiveQueue(emptyList())
        updateSavedQueue(emptyList())
    }

    internal suspend fun releaseUnusedImmediately() = kotlinx.coroutines.withContext(Dispatchers.IO) {
        synchronized(lock) { releaseUnreferenced() }
    }

    private fun releaseUnreferenced() {
        val inUse = activeQueue + savedQueue + listOfNotNull(conversionSource)
        owned.filterNot(inUse::contains).toList().forEach(::releaseIfUnused)
    }

    private fun releaseIfUnused(uriString: String) {
        if (uriString in activeQueue || uriString in savedQueue || uriString == conversionSource || uriString !in owned) {
            return
        }
        val uri = Uri.parse(uriString)
        try {
            resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
        }
        owned -= uriString
        store.save(owned)
    }

    private fun hasPersistedRead(uri: Uri): Boolean =
        resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
}

internal class LocalVideoUriGrantStore(private val file: File) {
    fun load(): MutableSet<String> = try {
        file.readLines().filter(String::isNotBlank).mapTo(mutableSetOf()) {
            URLDecoder.decode(it, StandardCharsets.UTF_8.name())
        }
    } catch (_: Exception) {
        mutableSetOf()
    }

    fun save(values: Set<String>) {
        if (values.isEmpty()) {
            if (!file.delete() && file.exists()) throw java.io.IOException("Could not clear local video permissions")
            return
        }
        file.parentFile?.let { parent ->
            if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) {
                throw java.io.IOException("Could not create local video permissions")
            }
        }
        val pending = File(file.parentFile, "${file.name}.new")
        try {
            FileOutputStream(pending).use { output ->
                output.write(values.sorted().joinToString("\n") {
                    URLEncoder.encode(it, StandardCharsets.UTF_8.name())
                }.toByteArray(StandardCharsets.UTF_8))
                output.fd.sync()
            }
            Files.move(pending.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            pending.delete()
        }
    }
}
