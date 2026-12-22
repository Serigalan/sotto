// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.Bytes
import com.serigalan.sotto.core.Clock
import com.serigalan.sotto.core.Key
import com.serigalan.sotto.core.get
import com.serigalan.sotto.core.set
import com.serigalan.sotto.store.Store
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.signal.libsignal.metadata.certificate.SenderCertificate
import org.signal.libsignal.protocol.SignalProtocolAddress

/** The certificate by which recipients know who sealed a message. Signal issues it for a few days. */
internal class Certificate(private val service: Service, private val store: Store, private val clock: Clock) {
    private val lock = Mutex()
    private var current: SenderCertificate? = null

    suspend fun get(): SenderCertificate? = lock.withLock {
        val (own, last) = store.read { SignalProtocolAddress(this[Account.ACI]!!, this[Account.DEVICE]!!.toInt()) to this[KEPT] }
        // It names the device. Linked anew, or once it is the main one, the phone is another device of the account.
        val kept = (current ?: last?.let { SenderCertificate(it.array) })?.takeIf { it.senderUuid == own.name && it.senderDeviceId == own.deviceId }
        if (kept != null && kept.expiration > clock.now() + AHEAD) return@withLock kept.also { current = it }
        val new = service.certificate().orNull() ?: return@withLock kept?.takeIf { it.expiration > clock.now() }
        store.write { this[KEPT] = Bytes(new.serialized) }
        new.also { current = it }
    }

    private companion object {
        val KEPT = Key.bytes("signal.certificate")
        const val AHEAD = 24 * 3_600_000L
    }
}
