package com.lastwave.app.data.fnmusic

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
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

internal class FnMusicSession(val connection: FnMusicConnection, val token: String) {
    val origin = fnMusicOrigin(connection.address)
}

private const val KEY_ALIAS = "earhaven_fn_music_session"
private const val TRANSFORMATION = "AES/GCM/NoPadding"
private const val IV_BYTES = 12
private const val TAG_BITS = 128
private const val MAX_RECORD_BYTES = 32 * 1024
/** The queue keeps up to 200 tracks with their metadata; the session itself stays tiny. */
private const val MAX_QUEUE_RECORD_BYTES = 4 * 1024 * 1024
private val DEVICE_ID = Regex("[0-9a-f]{32}")

@Singleton
internal class FnMusicStorage(
    directory: File,
    private val keyStore: () -> KeyStore,
    private val keyPassword: CharArray? = null,
    private val createKey: () -> SecretKey = {
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generateKey()
        }
    },
) {
    @Inject constructor(@ApplicationContext context: Context) : this(
        context.noBackupFilesDir,
        { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } },
    )

    private val sessionFile = AtomicFile(File(directory, "fn_music_session"))
    private val deviceFile = AtomicFile(File(directory, "fn_music_device_id"))
    /** The [directory] is the no-backup root, so this never reaches backup or device transfer. */
    private val queueFile = AtomicFile(File(directory, "fn_music_queue"))

    fun load(): FnMusicSession? = storage {
        val encrypted = read(sessionFile) ?: return@storage null
        val fields = Json.parseToJsonElement(decrypt(encrypted).decodeToString()) as? JsonObject
            ?: throw FnMusicException(FnMusicProblem.STORAGE)
        val id = fields.string("id").takeIf(::isFnMusicId) ?: throw FnMusicException(FnMusicProblem.STORAGE)
        val connection = FnMusicConnection(id, fields.string("address"), fields.string("displayName"))
        val token = fields.string("token").takeIf(::isFnMusicToken) ?: throw FnMusicException(FnMusicProblem.STORAGE)
        try {
            FnMusicSession(connection, token)
        } catch (_: FnMusicException) {
            throw FnMusicException(FnMusicProblem.STORAGE)
        }
    }

    fun save(session: FnMusicSession) = storage {
        val fields = buildJsonObject {
            put("id", session.connection.id)
            put("address", session.connection.address)
            put("displayName", session.connection.displayName)
            put("token", session.token)
        }
        val plaintext = fields.toString().encodeToByteArray()
        val encrypted = try {
            encrypt(plaintext, MAX_RECORD_BYTES)
        } finally {
            plaintext.fill(0)
        }
        write(sessionFile, encrypted, MAX_RECORD_BYTES)
    }

    fun loadQueue(): String? = storage {
        val encrypted = read(queueFile, MAX_QUEUE_RECORD_BYTES) ?: return@storage null
        decrypt(encrypted).decodeToString()
    }

    fun saveQueue(contents: String) = storage {
        val plaintext = contents.encodeToByteArray()
        val encrypted = try {
            encrypt(plaintext, MAX_QUEUE_RECORD_BYTES)
        } finally {
            plaintext.fill(0)
        }
        write(queueFile, encrypted, MAX_QUEUE_RECORD_BYTES)
    }

    fun clearQueue() = storage {
        delete(queueFile)
    }

    fun deviceId(): String = storage {
        val saved = read(deviceFile)?.decodeToString()
        if (saved != null) {
            if (!DEVICE_ID.matches(saved)) throw FnMusicException(FnMusicProblem.STORAGE)
            return@storage saved
        }
        UUID.randomUUID().toString().replace("-", "").also { write(deviceFile, it.encodeToByteArray()) }
    }

    fun clear(resetDeviceId: Boolean) = storage {
        try {
            delete(sessionFile)
        } finally {
            try {
                delete(queueFile)
            } finally {
                try {
                    keyStore().deleteEntry(KEY_ALIAS)
                } finally {
                    if (resetDeviceId) delete(deviceFile)
                }
            }
        }
    }

    private fun encrypt(plaintext: ByteArray, limit: Int): ByteArray {
        if (plaintext.size > limit) throw FnMusicException(FnMusicProblem.STORAGE)
        val secret = existingKey() ?: createKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secret)
        check(cipher.iv.size == IV_BYTES)
        val encrypted = cipher.iv + cipher.doFinal(plaintext)
        if (encrypted.size > limit) throw FnMusicException(FnMusicProblem.STORAGE)
        return encrypted
    }

    private fun decrypt(encrypted: ByteArray): ByteArray {
        if (encrypted.size < IV_BYTES + TAG_BITS / Byte.SIZE_BITS) throw FnMusicException(FnMusicProblem.STORAGE)
        val secret = existingKey() ?: throw FnMusicException(FnMusicProblem.STORAGE)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secret, GCMParameterSpec(TAG_BITS, encrypted.copyOfRange(0, IV_BYTES)))
        return cipher.doFinal(encrypted, IV_BYTES, encrypted.size - IV_BYTES)
    }

    private fun read(file: AtomicFile, limit: Int = MAX_RECORD_BYTES): ByteArray? {
        val present = exists(file)
        return try {
            file.openRead().use {
                if (it.channel.size() > limit) throw FnMusicException(FnMusicProblem.STORAGE)
                it.readBytes()
            }
        } catch (_: FileNotFoundException) {
            if (present) throw FnMusicException(FnMusicProblem.STORAGE)
            null
        }
    }

    private fun write(file: AtomicFile, contents: ByteArray, limit: Int = MAX_RECORD_BYTES) {
        val stream = file.startWrite()
        try {
            stream.write(contents)
            stream.fd.sync()
            file.finishWrite(stream)
        } catch (error: IOException) {
            file.failWrite(stream)
            throw error
        }
        if (read(file, limit)?.contentEquals(contents) != true) throw FnMusicException(FnMusicProblem.STORAGE)
    }

    private fun delete(file: AtomicFile) {
        file.delete()
        if (exists(file)) throw FnMusicException(FnMusicProblem.STORAGE)
    }

    private fun exists(file: AtomicFile): Boolean = file.baseFile.exists() ||
        File("${file.baseFile.path}.new").exists() || File("${file.baseFile.path}.bak").exists()

    private fun existingKey(): SecretKey? = keyStore().getKey(KEY_ALIAS, keyPassword) as? SecretKey

    private fun JsonObject.string(name: String): String = (this[name] as? JsonPrimitive)
        ?.takeIf(JsonPrimitive::isString)?.content ?: throw FnMusicException(FnMusicProblem.STORAGE)

    private inline fun <T> storage(action: () -> T): T = try {
        action()
    } catch (_: IOException) {
        throw FnMusicException(FnMusicProblem.STORAGE)
    } catch (_: GeneralSecurityException) {
        throw FnMusicException(FnMusicProblem.STORAGE)
    } catch (_: ProviderException) {
        throw FnMusicException(FnMusicProblem.STORAGE)
    } catch (_: IllegalArgumentException) {
        throw FnMusicException(FnMusicProblem.STORAGE)
    } catch (_: SecurityException) {
        throw FnMusicException(FnMusicProblem.STORAGE)
    } catch (_: IllegalStateException) {
        throw FnMusicException(FnMusicProblem.STORAGE)
    }
}
