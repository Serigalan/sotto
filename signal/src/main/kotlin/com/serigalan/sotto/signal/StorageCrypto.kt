// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import okio.ByteString
import org.signal.libsignal.messagebackup.AccountEntropyPool
import org.signal.libsignal.net.SvrKey
import org.signal.libsignal.protocol.kdf.HKDF

/** The keys of the account's storage; all of them follow from the recovery key. */
internal class StorageKeys(pool: String) {
    private val key = SvrKey(AccountEntropyPool.deriveSvrKey(pool)).deriveStorageServiceKey()

    fun manifest(version: Long): ByteArray = hmac(key, "Manifest_$version".encodeToByteArray())

    /** Records follow the manifest's own secret; those of older clients the key of the storage. */
    fun item(id: ByteString, secret: ByteString): ByteArray =
        if (secret.size > 0) HKDF.deriveSecrets(secret.toByteArray(), "20240801_SIGNAL_STORAGE_SERVICE_ITEM_".encodeToByteArray() + id.toByteArray(), 32)
        else hmac(key, "Item_${id.base64()}".encodeToByteArray())
}

/** AES-GCM with the nonce in front, as Signal uses it for storage and profiles. */
internal object Gcm {
    private const val NONCE = 12

    fun decrypt(key: ByteArray, data: ByteArray): ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run {
        init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, data, 0, NONCE))
        doFinal(data, NONCE, data.size - NONCE)
    }

    fun encrypt(key: ByteArray, data: ByteArray): ByteArray {
        val nonce = ByteArray(NONCE).also(java.security.SecureRandom()::nextBytes)
        return nonce + Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            doFinal(data)
        }
    }
}
