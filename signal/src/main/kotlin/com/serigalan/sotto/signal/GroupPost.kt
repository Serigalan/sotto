// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.Clock
import com.serigalan.sotto.core.GroupRef
import com.serigalan.sotto.core.How
import com.serigalan.sotto.core.Sent
import com.serigalan.sotto.core.get
import com.serigalan.sotto.model.Owner
import com.serigalan.sotto.store.SottoDb
import com.serigalan.sotto.store.Store
import java.util.Base64
import java.util.Optional
import java.util.UUID
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import okio.ByteString.Companion.toByteString
import org.signal.libsignal.metadata.protocol.UnidentifiedSenderMessageContent
import org.signal.libsignal.protocol.NoSessionException
import org.signal.libsignal.protocol.ServiceId
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.UntrustedIdentityException
import org.signal.libsignal.protocol.groups.GroupCipher
import org.signal.libsignal.protocol.groups.GroupSessionBuilder
import org.whispersystems.signalservice.internal.push.Content as WireContent

/**
 * Sends a message to a group once instead of once for each member. All of them get a key of ours for that group; then
 * the message is encrypted a single time, and the server hands it to everyone. That we may write to them it learns from
 * its own word that we are in a group together, not from who we are.
 */
internal class GroupPost(
    private val service: Service, private val store: Store, private val certificate: Certificate, private val clock: Clock,
    private val sessions: Sessions, private val groups: GroupServer,
    /** Sends something to one person, for handing out the key. */
    private val single: suspend (aci: String, bytes: ByteArray) -> Sent,
) {
    /** Tells how it went for those it was tried with. Everyone else is to be written to one by one. */
    suspend fun send(group: GroupRef, acis: List<String>, bytes: ByteArray, sentAt: Long, how: How, hint: Hint): Map<String, Sent> {
        if (acis.size < FEWEST) return emptyMap()
        val seal = certificate.get() ?: return emptyMap()
        val secret = groups.secretOf(group.id) ?: return emptyMap()
        val word = groups.endorsements(group.id) ?: return emptyMap()
        var to = acis.filter { ServiceId.Aci.parseFromString(it) in word }
        val key = distribution(group.id)
        repeat(TRIES) {
            to = to.filter { sessions.devices(it).isNotEmpty() || sessions.meet(ServiceId.Aci.parseFromString(it), null, sessions.accessTo(it)) is Sessions.Met.With }
            to = share(key, to)
            if (to.size < FEWEST) return emptyMap()
            val token = word.token(to.map(ServiceId.Aci::parseFromString), secret) ?: return emptyMap()
            val message = try {
                store.write {
                    val ring = Keyring(this, Owner.ACI, clock.now())
                    val one = GroupCipher(ring, local()).encrypt(key, Padding.add(bytes))
                    val content = UnidentifiedSenderMessageContent(one, seal, hint.value, Optional.of(Base64.getDecoder().decode(group.id)))
                    Sealing(ring).cipher(seal).multiRecipientEncrypt(to.flatMap { aci -> ring.devices(aci).map { SignalProtocolAddress(aci, it) } }, content)
                }
            } catch (_: NoSessionException) {
                return emptyMap()
            } catch (_: UntrustedIdentityException) {
                // Someone's safety number has to be accepted first; one by one it turns out whose.
                return emptyMap()
            }
            val (handed, gone) = service.toMany(message, sentAt, token, how)
            when (handed) {
                Handed.Ok -> {
                    if (hint == Hint.RESENDABLE) remember(to, sentAt, bytes, group.id)
                    val left = gone.map { it.toServiceIdString() }
                    return to.associateWith { if (it in left) Sent.Gone else Sent.Done(sealed = true) }
                }
                is Handed.Devices -> if (sessions.settle(handed) { sessions.accessTo(it.toServiceIdString()) } != null) return emptyMap()
                is Handed.Later -> return to.associateWith { Sent.Later(handed.millis) }
                Handed.NoAccess -> {
                    groups.forgetEndorsements(group.id)
                    return emptyMap()
                }
                Handed.Gone, is Handed.No -> return emptyMap()
            }
        }
        return emptyMap()
    }

    private fun SottoDb.local() = SignalProtocolAddress(this[Account.ACI]!!, this[Account.DEVICE]!!.toInt())

    /** Our key for the group; a new one now and then, and whenever someone has left (see `adopt`). */
    private suspend fun distribution(group: String): UUID = store.write {
        val row = grpQueries.byId(group).executeAsOne()
        val old = row.distribution
        if (old != null && clock.now() - row.distribution_at < LASTS) UUID.fromString(old)
        else UUID.randomUUID().also { grpQueries.setDistribution(it.toString(), clock.now(), group) }
    }

    /** Hands our key to every device that does not have it. Tells who has it now. */
    private suspend fun share(key: UUID, to: List<String>): List<String> = coroutineScope {
        val has = store.read { keysQueries.sharedWith(key.toString()).executeAsList().mapTo(HashSet()) { it.address to it.device.toInt() } }
        val lack = to.filter { aci -> sessions.devices(aci).any { aci to it !in has } }
        if (lack.isEmpty()) return@coroutineScope to
        val message = store.write { GroupSessionBuilder(Keyring(this, Owner.ACI, clock.now())).create(local(), key).serialize() }
        val bytes = WireContent(senderKeyDistributionMessage = message.toByteString()).encode()
        val got = lack.map { aci -> async { aci.takeIf { single(aci, bytes) is Sent.Done } } }.awaitAll().filterNotNull()
        store.write {
            val ring = Keyring(this, Owner.ACI, clock.now())
            for (aci in got) for (device in ring.devices(aci)) keysQueries.share(key.toString(), aci, device.toLong())
        }
        to.filter { it !in lack || it in got }
    }

    private suspend fun remember(to: List<String>, sentAt: Long, bytes: ByteArray, group: String) = store.write {
        for (aci in to) personQueries.byAci(aci).executeAsOneOrNull()?.let { wireQueries.logSent(it.id, sentAt, bytes, group, clock.now()) }
    }

    private companion object {
        /** With fewer than this it is no more work to write to each. */
        const val FEWEST = 2
        const val TRIES = 4
        const val LASTS = 14 * 24 * 3_600_000L
    }
}
