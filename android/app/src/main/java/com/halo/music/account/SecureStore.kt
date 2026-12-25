package com.halo.music.account

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Sessions and keys, encrypted with a key that never leaves this phone's Keystore, in a folder
 * Android does not back up. If the Keystore cannot be used nothing is stored: never in the clear.
 */
class SecureStore(context: Context) {
    private val folder = File(context.noBackupFilesDir, "accounts").apply { mkdirs() }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build(),
            )
        }.generateKey()
    }

    fun put(name: String, value: String?) {
        val file = File(folder, name)
        if (value == null) { file.delete(); return }
        runCatching {
            val cipher = Cipher.getInstance(MODE).apply { init(Cipher.ENCRYPT_MODE, key()) }
            file.writeBytes(cipher.iv + cipher.doFinal(value.encodeToByteArray()))
        }.onFailure { file.delete() }
    }

    fun get(name: String): String? = runCatching {
        val bytes = File(folder, name).readBytes()
        val cipher = Cipher.getInstance(MODE).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12)) }
        cipher.doFinal(bytes, 12, bytes.size - 12).decodeToString()
    }.getOrNull()

    private companion object {
        const val ALIAS = "appy-accounts"
        const val MODE = "AES/GCM/NoPadding"
    }
}
