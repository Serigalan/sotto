// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.Bytes
import com.serigalan.sotto.core.Clock
import com.serigalan.sotto.core.Letter
import com.serigalan.sotto.core.Opened
import com.serigalan.sotto.core.Opener
import com.serigalan.sotto.core.PNI
import com.serigalan.sotto.core.Receipt
import com.serigalan.sotto.core.Sender
import com.serigalan.sotto.core.get
import com.serigalan.sotto.core.person
import com.serigalan.sotto.model.Owner
import com.serigalan.sotto.store.SottoDb
import java.io.IOException
import org.signal.libsignal.metadata.InvalidMetadataMessageException
import org.signal.libsignal.metadata.InvalidMetadataVersionException
import org.signal.libsignal.metadata.ProtocolDuplicateMessageException
import org.signal.libsignal.metadata.ProtocolException
import org.signal.libsignal.metadata.SealedSessionCipher
import org.signal.libsignal.metadata.SelfSendException
import org.signal.libsignal.metadata.certificate.CertificateValidator
import org.signal.libsignal.metadata.protocol.UnidentifiedSenderMessageContent
import org.signal.libsignal.protocol.DuplicateMessageException
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.InvalidMessageException
import org.signal.libsignal.protocol.InvalidVersionException
import org.signal.libsignal.protocol.LegacyMessageException
import org.signal.libsignal.protocol.SessionCipher
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.groups.GroupSessionBuilder
import org.signal.libsignal.protocol.message.CiphertextMessage
import org.signal.libsignal.protocol.message.DecryptionErrorMessage
import org.signal.libsignal.protocol.message.PlaintextContent
import org.signal.libsignal.protocol.message.PreKeySignalMessage
import org.signal.libsignal.protocol.message.SenderKeyDistributionMessage
import org.signal.libsignal.protocol.message.SignalMessage
import org.whispersystems.signalservice.internal.push.Content
import org.whispersystems.signalservice.internal.push.Envelope
import org.whispersystems.signalservice.internal.push.PniSignatureMessage

/** Opens what Signal delivered, with the keys of whichever identity it is addressed to. */
internal class EnvelopeOpener(private val clock: Clock, private val validator: CertificateValidator) : Opener {

    /** What was in an envelope, still in the wire format. */
    private class Plain(val sender: Sender, val padded: ByteArray, val sealed: Boolean)

    override fun open(db: SottoDb, envelope: ByteArray, serverAt: Long): Opened {
        val wire = try {
            Envelope.ADAPTER.decode(envelope)
        } catch (_: IOException) {
            return Opened.Skip
        }
        val owner = owner(db, wire) ?: return Opened.Skip
        val sentAt = wire.clientTimestamp ?: return Opened.Skip
        val source = aciOf(wire.sourceServiceIdBinary, wire.sourceServiceId)
        val device = wire.sourceDeviceId ?: 0
        if (wire.type == Envelope.Type.SERVER_DELIVERY_RECEIPT) {
            // Here it is whoever the message was addressed to, which may have been a phone number.
            val from = addressOf(wire.sourceServiceIdBinary, wire.sourceServiceId) ?: return Opened.Skip
            return Opened.Read(Letter(Sender(from, device), sentAt, serverAt, Receipt(Receipt.Kind.DELIVERED, listOf(sentAt)), sealed = false))
        }
        val bytes = wire.content?.toByteArray() ?: return Opened.Skip
        val ring = Keyring(db, owner, clock.now())
        val plain = try {
            if (wire.type == Envelope.Type.UNIDENTIFIED_SENDER) unseal(db, ring, bytes, serverAt)
            else openly(ring, wire.type, Sender(source ?: return Opened.Skip, device), bytes)
        } catch (e: Exception) {
            return failed(ring, e, wire.type, source?.let { Sender(it, device) }, bytes, sentAt)
        }
        return read(db, ring, plain, sentAt, serverAt, waited = wire.serverTimestamp?.let { serverAt - it } ?: 0)
    }

    /** Which identity is meant; null when it is none of ours. */
    private fun owner(db: SottoDb, wire: Envelope): Owner? {
        val to = serviceId(wire.destinationServiceIdBinary, wire.destinationServiceId)?.toServiceIdString() ?: return Owner.ACI
        return when (to) {
            db[Account.ACI] -> Owner.ACI
            db[Account.PNI]?.let { "PNI:$it" } -> Owner.PNI
            else -> null
        }
    }

    private fun unseal(db: SottoDb, ring: Keyring, bytes: ByteArray, serverAt: Long): Plain {
        val cipher = SealedSessionCipher(ring, java.util.UUID.fromString(db[Account.ACI]), db[Account.NUMBER], db[Account.DEVICE]!!.toInt())
        val result = cipher.decrypt(validator, bytes, serverAt)
        return Plain(Sender(result.senderUuid, result.deviceId, result.senderE164.orElse(null)), result.paddedMessage, sealed = true)
    }

    private fun openly(ring: Keyring, type: Envelope.Type?, sender: Sender, bytes: ByteArray): Plain {
        if (type == Envelope.Type.PLAINTEXT_CONTENT) return Plain(sender, PlaintextContent(bytes).body, sealed = false)
        val cipher = SessionCipher(ring, SignalProtocolAddress(ring.id, ring.device), SignalProtocolAddress(sender.aci, sender.device))
        val padded = when (type) {
            Envelope.Type.DOUBLE_RATCHET -> cipher.decrypt(SignalMessage(bytes))
            Envelope.Type.PREKEY_MESSAGE -> cipher.decrypt(PreKeySignalMessage(bytes))
            else -> throw InvalidVersionException("unknown envelope")
        }
        return Plain(sender, padded, sealed = false)
    }

    private fun read(db: SottoDb, ring: Keyring, plain: Plain, sentAt: Long, serverAt: Long, waited: Long): Opened {
        val wire = try {
            Content.ADAPTER.decode(Padding.strip(plain.padded))
        } catch (_: IOException) {
            return Opened.Skip
        }
        if (ring.owner == Owner.PNI) db.personQueries.setWantsProof(true, db.person(plain.sender.aci))
        wire.pniSignatureMessage?.let { db.believe(it, plain.sender.aci) }
        wire.senderKeyDistributionMessage?.let { key ->
            try {
                GroupSessionBuilder(ring).process(SignalProtocolAddress(plain.sender.aci, plain.sender.device), SenderKeyDistributionMessage(key.toByteArray()))
            } catch (_: Exception) {
                // Without the key a later message of the group cannot be opened, and is asked for again then.
            }
        }
        val data = wire.dataMessage ?: wire.editMessage?.dataMessage
        // The time outside of the encryption has to be the one inside.
        if (data?.timestamp != null && data.timestamp != sentAt) return Opened.Skip
        val content = FromWire.read(wire) ?: return Opened.Skip
        return Opened.Read(Letter(plain.sender, sentAt, serverAt, content, plain.sealed, waited, data?.profileKey?.kept()))
    }

    /** Someone we know by the phone number only answers with the account. What the number's key signed is the proof. */
    private fun SottoDb.believe(proof: PniSignatureMessage, aci: String) {
        val pni = proof.pni?.takeIf { it.size == 16 }?.let { aciOf(it, null) } ?: return
        val ofNumber = keysQueries.identityOf(Owner.ACI, PNI + pni).executeAsOneOrNull() ?: return
        val ofAccount = keysQueries.identityOf(Owner.ACI, aci).executeAsOneOrNull() ?: return
        val signature = proof.signature?.toByteArray() ?: return
        if (IdentityKey(ofNumber.key).verifyAlternateIdentity(IdentityKey(ofAccount.key), signature)) person(aci, pni)
    }

    private fun failed(ring: Keyring, e: Exception, type: Envelope.Type?, source: Sender?, bytes: ByteArray, sentAt: Long): Opened = when (e) {
        is ProtocolDuplicateMessageException, is DuplicateMessageException, is SelfSendException -> Opened.Skip
        // Not sealed by anyone Signal vouches for, or too old to understand: there is nobody to ask.
        is InvalidMetadataMessageException, is InvalidMetadataVersionException, is LegacyMessageException, is InvalidVersionException -> Opened.Skip
        is ProtocolException -> {
            val inner = e.unidentifiedSenderMessageContent.orElse(null)
            val sender = Sender(e.sender, e.senderDevice)
            if (inner == null) Opened.Skip
            else unreadable(ring, sender, sentAt, inner.type, inner.content, e.groupId.orElse(null), e.contentHint)
        }
        else -> {
            val kind = if (type == Envelope.Type.PREKEY_MESSAGE) CiphertextMessage.PREKEY_TYPE else CiphertextMessage.WHISPER_TYPE
            if (source == null || type == Envelope.Type.PLAINTEXT_CONTENT) Opened.Skip
            else unreadable(ring, source, sentAt, kind, bytes, null, UnidentifiedSenderMessageContent.CONTENT_HINT_DEFAULT)
        }
    }

    private fun unreadable(ring: Keyring, sender: Sender, sentAt: Long, type: Int, bytes: ByteArray, group: ByteArray?, hint: Int): Opened {
        // The session with one device is of no use any more; a group's key says nothing about it.
        if (type != CiphertextMessage.SENDERKEY_TYPE) ring.archive(sender.aci, sender.device)
        // Typing and the like is not worth asking for again.
        if (hint == UnidentifiedSenderMessageContent.CONTENT_HINT_IMPLICIT) return Opened.Skip
        val error = try {
            DecryptionErrorMessage.forOriginalMessage(bytes, type, sentAt, sender.device).serialize()
        } catch (_: InvalidMessageException) {
            null
        }
        return Opened.Unreadable(sender, sentAt, group?.let { Bytes(it).base64() }, error?.let(::Bytes))
    }
}
