// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.Clock
import com.serigalan.sotto.core.Content
import com.serigalan.sotto.core.GroupRef
import com.serigalan.sotto.core.How
import com.serigalan.sotto.core.Nothing
import com.serigalan.sotto.core.Post
import com.serigalan.sotto.core.Receipt
import com.serigalan.sotto.core.Sender
import com.serigalan.sotto.core.Sent
import com.serigalan.sotto.core.SyncContent
import com.serigalan.sotto.core.Typing
import com.serigalan.sotto.core.Unopened
import com.serigalan.sotto.core.get
import com.serigalan.sotto.core.person
import com.serigalan.sotto.model.Owner
import com.serigalan.sotto.store.SottoDb
import com.serigalan.sotto.store.Store
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.signal.libsignal.metadata.certificate.SenderCertificate
import org.signal.libsignal.protocol.InvalidKeyException
import org.signal.libsignal.protocol.InvalidMessageException
import org.signal.libsignal.protocol.ServiceId
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.UntrustedIdentityException
import org.signal.libsignal.protocol.message.DecryptionErrorMessage
import org.signal.libsignal.protocol.state.IdentityKeyStore.Direction
import org.signal.libsignal.zkgroup.profiles.ProfileKey

/**
 * Encrypts messages for all devices of their recipients and hands them over. Where Signal knows of other devices
 * than we do, keys are fetched or sessions ended, and it is tried again. The state of the encryption is saved
 * before anything encrypted with it leaves the phone.
 */
internal class PostOffice(private val service: Service, private val store: Store, private val certificate: Certificate, private val clock: Clock) : Post {
    /** Two messages to the same person are never encrypted in between each other. */
    private val turns = ConcurrentHashMap<String, Mutex>()

    /** People who do not let us write without the server knowing us, as far as this run of the app found out. */
    private val closed = ConcurrentHashMap.newKeySet<String>()

    private suspend fun ToWire(): ToWire = ToWire(store.read { this[Account.PROFILE_KEY] }?.wire())

    override suspend fun toPerson(aci: String, content: Content, sentAt: Long, how: How): Sent {
        if (content is Unopened) return complain(aci, content, sentAt)
        val bytes = ToWire().write(content, sentAt).encode()
        val hint = if (content is Typing || content is Receipt) Hint.IMPLICIT else Hint.RESENDABLE
        return send(aci, bytes, sentAt, how, hint, null)
    }

    /** One after another for each, side by side for all. */
    override suspend fun toGroup(group: GroupRef, acis: List<String>, content: Content, sentAt: Long, how: How): Map<String, Sent> = coroutineScope {
        val bytes = ToWire().write(content, sentAt).encode()
        val id = Base64.getDecoder().decode(group.id)
        val hint = if (content is Typing) Hint.IMPLICIT else Hint.RESENDABLE
        acis.map { aci -> async { aci to send(aci, bytes, sentAt, how, hint, id) } }.awaitAll().toMap()
    }

    private suspend fun send(aci: String, bytes: ByteArray, sentAt: Long, how: How, hint: Hint, group: ByteArray?): Sent = turn(aci) {
        val to = ServiceId.Aci.parseFromString(aci)
        var access = accessTo(aci)
        repeat(TRIES) {
            val seal = if (access != null) certificate.get() else null
            val key = access
            val devices = store.read { Keyring(this, Owner.ACI, clock.now()).devices(aci) }.ifEmpty {
                when (val met = meet(to, null, access)) {
                    is Met.With -> met.devices
                    is Met.Not -> return@turn met.sent
                }
            }
            val handed = try {
                if (key != null && seal != null) {
                    val messages = store.write { Sealing(Keyring(this, Owner.ACI, clock.now())).sealed(aci, devices, bytes, seal, hint, group) }
                    service.sealed(to, sentAt, messages, key, how)
                } else {
                    val messages = store.write { Sealing(Keyring(this, Owner.ACI, clock.now())).openly(aci, devices, bytes) }
                    service.openly(to, sentAt, messages, how)
                }
            } catch (_: UntrustedIdentityException) {
                return@turn Sent.NewKey
            }
            when (handed) {
                Handed.Ok -> {
                    if (hint == Hint.RESENDABLE) remember(aci, sentAt, bytes, group)
                    return@turn Sent.Done(sealed = key != null && seal != null)
                }
                is Handed.Devices -> settle(handed, access)?.let { return@turn it }
                Handed.NoAccess -> {
                    closed += aci
                    access = null
                }
                Handed.Gone -> return@turn Sent.Gone
                is Handed.Later -> return@turn Sent.Later(handed.millis)
                is Handed.No -> return@turn Sent.Refused(handed.why)
            }
        }
        Sent.Later()
    }

    private suspend fun <T> turn(aci: String, block: suspend () -> T): T = turns.computeIfAbsent(aci) { Mutex() }.withLock { block() }

    private suspend fun accessTo(aci: String): Access? {
        if (aci in closed) return null
        val key = store.read { personQueries.byAci(aci).executeAsOneOrNull()?.profile_key } ?: return null
        return Access.Key(ProfileKey(key).deriveAccessKey())
    }

    /** Whether sessions with someone's devices could be agreed on. */
    private sealed interface Met {
        class With(val devices: List<Int>) : Met
        class Not(val sent: Sent) : Met
    }

    /** Fetches keys and agrees on sessions. */
    private suspend fun meet(id: ServiceId, device: Int?, access: Access?): Met {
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
    private suspend fun settle(handed: Handed.Devices, access: Access?): Sent? {
        for (change in handed.changes) {
            val name = change.id.toServiceIdString()
            store.write {
                val ring = Keyring(this, Owner.ACI, clock.now())
                for (device in change.extra) ring.deleteSession(SignalProtocolAddress(name, device))
                for (device in change.extra + change.stale) ring.archive(name, device)
            }
            for (device in change.missing + change.stale) {
                val met = meet(change.id, device, access)
                // A device that went away in the meantime is of no interest.
                if (met is Met.Not && met.sent != Sent.Gone) return met.sent
            }
        }
        return null
    }

    override suspend fun toOwnDevices(content: SyncContent, sentAt: Long): Sent {
        val aci = store.read { this[Account.ACI]!! }
        val bytes = ToWire().write(content, sentAt).encode()
        return turn(aci) {
            val id = ServiceId.Aci.parseFromString(aci)
            repeat(TRIES) {
                val known = store.read { Keyring(this, Owner.ACI, clock.now()).devices(aci) }.ifEmpty {
                    // Nobody met yet: perhaps there is no other device at all.
                    val others = when (val reply = service.ownDevices()) {
                        is Reply.Ok -> reply.value
                        is Reply.Later -> return@turn Sent.Later(reply.millis)
                        is Reply.No -> return@turn Sent.Refused("devices ${reply.status}")
                    }
                    if (others.isEmpty()) return@turn Sent.Done(sealed = false)
                    others.filter { meet(id, it, null) is Met.With }
                }
                if (known.isEmpty()) return@turn Sent.Later()
                val messages = store.write { Sealing(Keyring(this, Owner.ACI, clock.now())).openly(aci, known, bytes) }
                when (val handed = service.toOwnDevices(sentAt, messages)) {
                    Handed.Ok -> return@turn Sent.Done(sealed = false)
                    is Handed.Devices -> settle(handed, null)?.let { return@turn it }
                    is Handed.Later -> return@turn Sent.Later(handed.millis)
                    Handed.Gone, Handed.NoAccess -> return@turn Sent.Refused("own devices")
                    is Handed.No -> return@turn Sent.Refused(handed.why)
                }
            }
            Sent.Later()
        }
    }

    /** Tells a device that its message could not be opened, over a new session. */
    private suspend fun complain(aci: String, content: Unopened, sentAt: Long): Sent {
        val error = try {
            DecryptionErrorMessage(content.error.array)
        } catch (_: InvalidMessageException) {
            return Sent.Refused("bad complaint")
        }
        // It names the device the message came from.
        val device = error.deviceId
        val id = ServiceId.Aci.parseFromString(aci)
        return turn(aci) {
            if (device !in store.read { Keyring(this, Owner.ACI, clock.now()).devices(aci) }) {
                val met = meet(id, device, accessTo(aci))
                if (met is Met.Not) return@turn met.sent
            }
            val devices = store.read { Keyring(this, Owner.ACI, clock.now()).devices(aci) }
            // All devices have to be named; those that are not meant get nothing to do.
            val quiet = ToWire().write(Nothing, sentAt).encode()
            val messages = store.write {
                val sealing = Sealing(Keyring(this, Owner.ACI, clock.now()))
                listOfNotNull(sealing.complaint(aci, device, content.error.array)) + sealing.openly(aci, devices.filter { it != device }, quiet)
            }
            when (val handed = service.openly(id, sentAt, messages, How.QUIET)) {
                Handed.Ok -> Sent.Done(sealed = false)
                is Handed.Devices -> settle(handed, null) ?: Sent.Later(1_000)
                is Handed.Later -> Sent.Later(handed.millis)
                Handed.Gone, Handed.NoAccess -> Sent.Gone
                is Handed.No -> Sent.Refused(handed.why)
            }
        }
    }

    override suspend fun again(request: Unopened, from: Sender): Sent {
        val error = try {
            DecryptionErrorMessage(request.error.array)
        } catch (_: InvalidMessageException) {
            return Sent.Refused("bad complaint")
        }
        val kept = store.write {
            // Only if they mean the session we have; an older one was replaced already.
            val ring = Keyring(this, Owner.ACI, clock.now())
            val session = ring.sessionOf(SignalProtocolAddress(from.aci, from.device))
            if (error.ratchetKey.map { session?.currentRatchetKeyMatches(it) == true }.orElse(false)) ring.archive(from.aci, from.device)
            keysQueries.unshareDevice(from.aci, from.device.toLong())
            wireQueries.sentTo(person(from.aci), error.timestamp).executeAsOneOrNull()
        }
        if (from.aci == store.read { this[Account.ACI] }) return Sent.Done(false)
        val group = kept?.grp?.let { Base64.getDecoder().decode(it) }
        // Nothing to repeat: an empty message at least makes the devices agree again.
        val bytes = kept?.content ?: ToWire().write(Nothing, clock.now()).encode()
        return send(from.aci, bytes, if (kept != null) error.timestamp else clock.now(), How.NORMAL, if (kept != null) Hint.RESENDABLE else Hint.IMPLICIT, group)
    }

    private suspend fun remember(aci: String, sentAt: Long, bytes: ByteArray, group: ByteArray?) = store.write {
        wireQueries.logSent(person(aci), sentAt, bytes, group?.let { Base64.getEncoder().encodeToString(it) }, clock.now())
        forgetOld()
    }

    private fun SottoDb.forgetOld() = wireQueries.forgetSent(clock.now() - KEEP_SENT)

    private companion object {
        const val TRIES = 4
        const val KEEP_SENT = 24 * 3_600_000L
    }
}
