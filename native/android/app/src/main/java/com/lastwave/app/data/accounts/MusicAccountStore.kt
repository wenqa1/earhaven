package com.lastwave.app.data.accounts

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class MusicAccountStore(context: Context) {
    private val directory = context.applicationContext.noBackupFilesDir

    suspend fun load(provider: MusicAccountProvider): MusicAccountSession? = access {
        val file = fileFor(provider)
        val encrypted = try {
            file.readFully()
        } catch (error: FileNotFoundException) {
            if (file.baseFile.exists()) throw error
            return@access null
        }
        if (encrypted.size !in 29..32_768) throw IOException("Invalid account storage")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val key = keyStore().getKey(KEY, null) as? SecretKey ?: throw IOException("Account key is unavailable")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, encrypted.copyOfRange(0, 12)))
        cipher.updateAAD(provider.name.encodeToByteArray())
        val data = JSONObject(cipher.doFinal(encrypted, 12, encrypted.size - 12).decodeToString())
        val endpoint = musicAccountEndpoint(data.getString("endpoint")) ?: throw IOException("Invalid account address")
        MusicAccountSession(endpoint, data.getString("credential"))
    }

    suspend fun save(provider: MusicAccountProvider, session: MusicAccountSession) = access {
        val key = keyStore().getKey(KEY, null) as? SecretKey ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build())
            generateKey()
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        check(cipher.iv.size == 12)
        cipher.updateAAD(provider.name.encodeToByteArray())
        val data = JSONObject().put("endpoint", session.endpoint.toString()).put("credential", session.credential)
        val encrypted = cipher.iv + cipher.doFinal(data.toString().encodeToByteArray())
        val file = fileFor(provider)
        val stream = file.startWrite()
        try {
            stream.write(encrypted)
            stream.fd.sync()
            file.finishWrite(stream)
        } catch (error: Exception) {
            file.failWrite(stream)
            throw error
        }
        if (!file.readFully().contentEquals(encrypted)) throw IOException("Account storage could not be verified")
    }

    suspend fun clear(provider: MusicAccountProvider) = access { delete(provider) }

    suspend fun clearAll() = access { MusicAccountProvider.entries.forEach(::delete) }

    private fun delete(provider: MusicAccountProvider) {
        val file = fileFor(provider)
        file.delete()
        if (sequenceOf("", ".bak", ".new").any { File(file.baseFile.path + it).exists() }) {
            throw IOException("Account storage could not be cleared")
        }
    }

    private fun fileFor(provider: MusicAccountProvider) = AtomicFile(File(directory, "music-account-${provider.ordinal}"))

    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private suspend fun <T> access(block: () -> T): T = withContext(Dispatchers.IO) { synchronized(storeLock, block) }

    private companion object {
        const val KEY = "earhaven.music.account"
        val storeLock = Any()
    }
}
