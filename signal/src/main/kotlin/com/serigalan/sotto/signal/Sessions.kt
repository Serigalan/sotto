// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Clock
import com.serigalan.sotto.core.Sent
import com.serigalan.sotto.model.Owner
import com.serigalan.sotto.store.Store
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.signal.libsignal.protocol.InvalidKeyException
import org.signal.libsignal.protocol.ServiceId
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.state.IdentityKeyStore.Direction
import org.signal.libsignal.zkgroup.profiles.ProfileKey

/** The devices of other people, and what was agreed on with them to encrypt for them. */
internal class Sessions(private val service: Service, private val store: Store, private val clock: Clock) {
    private val turns = ConcurrentHashMap<String, Mutex>()

    /** People who do not let us write without the server knowing us, as far as this run of the app found out. */
    private val closed = ConcurrentHashMap.newKeySet<String>()

    /** Two messages to the same person are never encrypted in between each other. */
    suspend fun <T> turn(aci: String, block: suspend () -> T): T = turns.computeIfAbsent(aci) { Mutex() }.withLock { block() }

    suspend fun accessTo(aci: String): Access? {
        if (aci in closed) return null
        val key = store.read { personQueries.byAci(aci).executeAsOneOrNull()?.profile_key } ?: return null
        return Access.Key(ProfileKey(key).deriveAccessKey())
    }

    fun close(aci: String) {
        closed += aci
    }

    suspend fun devices(aci: String): List<Int> = store.read { Keyring(this, Owner.ACI, clock.now()).devices(aci) }

    /** Whether sessions with someone's devices could be agreed on. */
    sealed interface Met {
        class With(val devices: List<Int>) : Met
        class Not(val sent: Sent) : Met
    }

    /** Fetches keys and agrees on sessions. */
    suspend fun meet(id: ServiceId, device: Int?, access: Access?): Met {
        val bundles = when (val reply = service.bundles(id, device, access)) {
            is Reply.Ok -> reply.value
            is Reply.Later -> return Met.Not(Sent.Later(reply.millis))
            is Reply.No -> return Met.Not(if (reply.status == 404) Sent.Gone else Sent.Refused("keys ${reply.status}"))
        }
        val name = id.toServiceIdString()
        return store.write {
            val ring = Keyring(this, Owner.ACI, clock.now())
            val address = SignalProtocolAddress(name, bundles.devices.first().deviceId)
            // Someone with a new phone has a new key. It is noted first, so that it is known what is accepted.
            ring.saveIdentity(address, bundles.identity)
            if (!ring.isTrustedIdentity(address, bundles.identity, Direction.SENDING)) return@write Met.Not(Sent.NewKey)
            val sealing = Sealing(ring)
            try {
                for (bundle in bundles.devices) sealing.meet(name, bundle)
                Met.With(bundles.devices.map { it.deviceId })
            } catch (_: InvalidKeyException) {
                Met.Not(Sent.Refused("bad key"))
            }
        }
    }

    /** Follows the server's view of someone's devices; null when it can be tried again. */
    suspend fun settle(handed: Handed.Devices, access: suspend (ServiceId) -> Access?): Sent? {
        for (change in handed.changes) {
            val name = change.id.toServiceIdString()
            store.write {
                val ring = Keyring(this, Owner.ACI, clock.now())
                for (device in change.extra) ring.deleteSession(SignalProtocolAddress(name, device))
                for (device in change.extra + change.stale) {
                    ring.archive(name, device)
                    // Whoever is there now does not have our keys for groups.
                    keysQueries.unshareDevice(name, device.toLong())
                }
            }
            for (device in change.missing + change.stale) {
                val met = meet(change.id, device, access(change.id))
                // A device that went away in the meantime is of no interest.
                if (met is Met.Not && met.sent != Sent.Gone) return met.sent
            }
        }
        return null
    }
}
