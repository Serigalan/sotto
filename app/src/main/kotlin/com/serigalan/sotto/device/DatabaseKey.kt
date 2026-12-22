// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.device

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The key of the database. It is random and lies in [file] only encrypted, with a key that never leaves the phone's
 * Keystore: a copy of the app's files is of no use elsewhere.
 */
class DatabaseKey(private val file: File) {

    /** The key, made on first use. Throws when there is one that the Keystore no longer opens. */
    @Throws(GeneralSecurityException::class, IOException::class)
    fun load(): ByteArray = if (file.exists()) open(file.readBytes()) else make()

    private fun make(): ByteArray {
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        val cipher = Cipher.getInstance(WAY).apply { init(Cipher.ENCRYPT_MODE, guard() ?: newGuard()) }
        // Written aside first, so that there is never half a key.
        val aside = File(file.path + ".new")
        FileOutputStream(aside).use {
            it.write(cipher.iv + cipher.doFinal(key))
            it.fd.sync()
        }
        if (!aside.renameTo(file)) throw IOException("cannot keep the key")
        return key
    }

    private fun open(kept: ByteArray): ByteArray {
        val guard = guard() ?: throw GeneralSecurityException("the Keystore lost its key")
        return Cipher.getInstance(WAY).run {
            init(Cipher.DECRYPT_MODE, guard, GCMParameterSpec(128, kept, 0, NONCE))
            doFinal(kept, NONCE, kept.size - NONCE)
        }
    }

    private fun guard(): SecretKey? = KeyStore.getInstance(KEYSTORE).run {
        load(null)
        getKey(NAME, null) as SecretKey?
    }

    private fun newGuard(): SecretKey = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).run {
        init(
            KeyGenParameterSpec.Builder(NAME, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build(),
        )
        generateKey()
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val NAME = "sotto.database"
        const val WAY = "AES/GCM/NoPadding"
        const val NONCE = 12
    }
}
