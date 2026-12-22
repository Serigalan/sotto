// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.CallSignals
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
import com.serigalan.sotto.core.personAt
import com.serigalan.sotto.model.Owner
import com.serigalan.sotto.store.SottoDb
import com.serigalan.sotto.store.Store
import java.util.Base64
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import okio.ByteString.Companion.toByteString
import org.signal.libsignal.metadata.certificate.SenderCertificate
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.InvalidMessageException
import org.signal.libsignal.protocol.ServiceId
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.UntrustedIdentityException
import org.signal.libsignal.protocol.message.DecryptionErrorMessage
import org.whispersystems.signalservice.internal.push.PniSignatureMessage

/**
 * Encrypts messages for all devices of their recipients and hands them over. Where Signal knows of other devices
 * than we do, keys are fetched or sessions ended, and it is tried again. The state of the encryption is saved
 * before anything encrypted with it leaves the phone.
 */
internal class PostOffice(
    private val service: Service, private val store: Store, private val certificate: Certificate, private val clock: Clock,
    /** Without it, messages to groups go to each member. */
    groups: GroupServer?,
) : Post {
    private val sessions = Sessions(service, store, clock)
    private val crowd = groups?.let { server ->
        GroupPost(service, store, certificate, clock, sessions, server) { aci, bytes -> send(aci, bytes, clock.now(), How.QUIET, Hint.IMPLICIT, null) }
    }

    private suspend fun ToWire(): ToWire = ToWire(store.read { this[Account.PROFILE_KEY] }?.wire())

    override suspend fun toPerson(aci: String, content: Content, sentAt: Long, how: How): Sent = toPerson(aci, content, sentAt, how, null)

    /** With [given], access that does not come from the profile of the recipient. */
    suspend fun toPerson(aci: String, content: Content, sentAt: Long, how: How, given: Access?): Sent {
        if (content is Unopened) return complain(aci, content, sentAt)
        val proof = store.read { if (personQueries.byAci(aci).executeAsOneOrNull()?.wants_proof == true) numberProof() else null }
        val bytes = ToWire().write(content, sentAt).copy(pniSignatureMessage = proof).encode()
        val hint = if (content is Typing || content is Receipt || content is CallSignals) Hint.IMPLICIT else Hint.RESENDABLE
        return send(aci, bytes, sentAt, how, hint, null, given)
    }

    /** At once to all members this works for, and to the others one by one, side by side. */
    override suspend fun toGroup(group: GroupRef, acis: List<String>, content: Content, sentAt: Long, how: How): Map<String, Sent> = coroutineScope {
        val bytes = ToWire().write(content, sentAt).encode()
        val id = Base64.getDecoder().decode(group.id)
        val hint = if (content is Typing || content is CallSignals) Hint.IMPLICIT else Hint.RESENDABLE
        val done = crowd?.send(group, acis, bytes, sentAt, how, hint).orEmpty()
        // That someone is typing is not worth writing to each of many.
        if (content is Typing && acis.size >= GroupPost.FEWEST) return@coroutineScope done
        done + acis.filter { it !in done }.map { aci -> async { aci to send(aci, bytes, sentAt, how, hint, id) } }.awaitAll()
    }

    /** Shows someone who wrote to our phone number that it belongs to this account: the key of one signs that of the other. */
    private fun SottoDb.numberProof(): PniSignatureMessage? {
        val pni = this[Account.PNI] ?: return null
        val keys = this[Account.PNI_KEYS] ?: return null
        val signature = IdentityKeyPair(keys.array).signAlternateIdentity(IdentityKeyPair(this[Account.ACI_KEYS]!!.array).publicKey)
        return PniSignatureMessage(pni = aciBytes(pni), signature = signature.toByteString())
    }

    private suspend fun send(aci: String, bytes: ByteArray, sentAt: Long, how: How, hint: Hint, group: ByteArray?, given: Access? = null): Sent = sessions.turn(aci) {
        val to = ServiceId.parseFromString(aci)
        var access = given ?: sessions.accessTo(aci)
        repeat(TRIES) {
            val seal = if (access != null) certificate.get() else null
            val key = access
            val devices = store.read { Keyring(this, Owner.ACI, clock.now()).devices(aci) }.ifEmpty {
                when (val met = sessions.meet(to, null, access)) {
                    is Sessions.Met.With -> met.devices
                    is Sessions.Met.Not -> return@turn met.sent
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
                is Handed.Devices -> access.let { with -> sessions.settle(handed) { with } }?.let { return@turn it }
                Handed.NoAccess -> {
                    sessions.close(aci)
                    access = null
                }
                Handed.Gone -> return@turn Sent.Gone
                is Handed.Later -> return@turn Sent.Later(handed.millis)
                is Handed.No -> return@turn Sent.Refused(handed.why)
            }
        }
        Sent.Later()
    }

    /** A main device without others would ask for them with every message. */
    @Volatile private var aloneUntil = 0L

    /** There may be another device of ours by now. */
    fun notAlone() {
        aloneUntil = 0
    }

    override suspend fun toOwnDevices(content: SyncContent, sentAt: Long): Sent {
        if (clock.now() < aloneUntil) return Sent.Done(sealed = false)
        val aci = store.read { this[Account.ACI]!! }
        val bytes = ToWire().write(content, sentAt).encode()
        return sessions.turn(aci) {
            val id = ServiceId.Aci.parseFromString(aci)
            repeat(TRIES) {
                val known = store.read { Keyring(this, Owner.ACI, clock.now()).devices(aci) }.ifEmpty {
                    // Nobody met yet: perhaps there is no other device at all.
                    val others = when (val reply = service.ownDevices()) {
                        is Reply.Ok -> reply.value
                        is Reply.Later -> return@turn Sent.Later(reply.millis)
                        is Reply.No -> return@turn Sent.Refused("devices ${reply.status}")
                    }
                    if (others.isEmpty()) {
                        aloneUntil = clock.now() + ALONE
                        return@turn Sent.Done(sealed = false)
                    }
                    others.filter { sessions.meet(id, it, null) is Sessions.Met.With }
                }
                if (known.isEmpty()) return@turn Sent.Later()
                val messages = store.write { Sealing(Keyring(this, Owner.ACI, clock.now())).openly(aci, known, bytes) }
                when (val handed = service.toOwnDevices(sentAt, messages)) {
                    Handed.Ok -> return@turn Sent.Done(sealed = false)
                    is Handed.Devices -> sessions.settle(handed) { null }?.let { return@turn it }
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
        return sessions.turn(aci) {
            if (device !in store.read { Keyring(this, Owner.ACI, clock.now()).devices(aci) }) {
                val met = sessions.meet(id, device, sessions.accessTo(aci))
                if (met is Sessions.Met.Not) return@turn met.sent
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
                is Handed.Devices -> sessions.settle(handed) { null } ?: Sent.Later(1_000)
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
            wireQueries.sentTo(personAt(from.aci), error.timestamp).executeAsOneOrNull()
        }
        if (from.aci == store.read { this[Account.ACI] }) return Sent.Done(false)
        val group = kept?.grp?.let { Base64.getDecoder().decode(it) }
        // Nothing to repeat: an empty message at least makes the devices agree again.
        val bytes = kept?.content ?: ToWire().write(Nothing, clock.now()).encode()
        return send(from.aci, bytes, if (kept != null) error.timestamp else clock.now(), How.NORMAL, if (kept != null) Hint.RESENDABLE else Hint.IMPLICIT, group)
    }

    private suspend fun remember(aci: String, sentAt: Long, bytes: ByteArray, group: ByteArray?) = store.write {
        wireQueries.logSent(personAt(aci), sentAt, bytes, group?.let { Base64.getEncoder().encodeToString(it) }, clock.now())
        forgetOld()
    }

    private fun SottoDb.forgetOld() = wireQueries.forgetSent(clock.now() - KEEP_SENT)

    private companion object {
        const val TRIES = 4
        const val ALONE = 3_600_000L
        const val KEEP_SENT = 24 * 3_600_000L
    }
}
