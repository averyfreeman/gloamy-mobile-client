package com.owly.mobile

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal interface SessionStore {
    fun read(): SavedSession?
    fun save(session: SavedSession)
    fun clear()
}

internal class KeystoreSessionStore(context: Context) : SessionStore {
    private val file = AtomicFile(File(context.noBackupFilesDir, "gateway-session"))
    private val keys get() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    override fun read(): SavedSession? {
        val bytes = try {
            file.readFully()
        } catch (_: FileNotFoundException) {
            return null
        }
        if (bytes.isEmpty()) return null
        require(bytes.size > IV_BYTES)
        val key = keys.getKey(ALIAS, null) as? SecretKey ?: error("Session key unavailable")
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes.copyOf(IV_BYTES)))
        return wire.decodeFromString(cipher.doFinal(bytes.copyOfRange(IV_BYTES, bytes.size)).decodeToString())
    }

    override fun save(session: SavedSession) {
        val key = keys.getKey(ALIAS, null) as? SecretKey ?: KeyGenerator
            .getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply {
                init(
                    KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build(),
                )
            }.generateKey()
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        check(cipher.iv.size == IV_BYTES)
        val bytes = cipher.iv + cipher.doFinal(wire.encodeToString(session).encodeToByteArray())
        replace(bytes)
    }

    private fun replace(bytes: ByteArray) {
        val output = file.startWrite()
        try {
            output.write(bytes)
            file.finishWrite(output)
        } catch (e: Exception) {
            file.failWrite(output)
            throw e
        }
    }

    override fun clear() {
        try {
            // Replace atomically so a failed key deletion cannot restore the old session.
            replace(ByteArray(0))
        } finally {
            keys.deleteEntry(ALIAS)
        }
        file.delete()
    }

    private companion object {
        const val ALIAS = "owly.gateway.session"
        const val CIPHER = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
    }
}
