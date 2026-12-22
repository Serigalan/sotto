// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import java.io.IOException
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import okio.ByteString.Companion.toByteString
import org.signal.core.util.crypto.DeviceName
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.InvalidKeyException
import org.signal.libsignal.protocol.ecc.ECKeyPair
import org.signal.libsignal.protocol.ecc.ECPublicKey

internal fun hmac(key: ByteArray, data: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
    init(SecretKeySpec(key, "HmacSHA256"))
    doFinal(data)
}

internal fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

/** Names of devices, which only the devices of the account can read. */
internal object DeviceNames {
    private const val IV = 16

    fun encrypt(name: String, identity: IdentityKey): ByteArray {
        val plain = name.encodeToByteArray()
        val once = ECKeyPair.generate()
        val secret = once.privateKey.calculateAgreement(identity.publicKey)
        val iv = hmac(hmac(secret, "auth".encodeToByteArray()), plain).copyOf(IV)
        return DeviceName(once.publicKey.serialize().toByteString(), iv.toByteString(), crypt(secret, iv, plain).toByteString()).encode()
    }

    fun decrypt(encrypted: ByteArray, identity: IdentityKeyPair): String? {
        try {
            val name = DeviceName.ADAPTER.decode(encrypted)
            val key = name.ephemeralPublic ?: return null
            val iv = name.syntheticIv?.toByteArray() ?: return null
            val secret = identity.privateKey.calculateAgreement(ECPublicKey(key.toByteArray()))
            val plain = crypt(secret, iv, name.ciphertext?.toByteArray() ?: return null)
            val expected = hmac(hmac(secret, "auth".encodeToByteArray()), plain).copyOf(IV)
            return if (MessageDigest.isEqual(expected, iv)) plain.decodeToString() else null
        } catch (_: IOException) {
            return null
        } catch (_: InvalidKeyException) {
            return null
        }
    }

    private fun crypt(secret: ByteArray, iv: ByteArray, data: ByteArray): ByteArray {
        val key = hmac(hmac(secret, "cipher".encodeToByteArray()), iv)
        return Cipher.getInstance("AES/CTR/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(ByteArray(IV)))
            doFinal(data)
        }
    }
}
