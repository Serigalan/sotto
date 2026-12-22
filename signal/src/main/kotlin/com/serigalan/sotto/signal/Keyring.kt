// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.get
import com.serigalan.sotto.core.noteNewKey
import com.serigalan.sotto.model.KeyKind
import com.serigalan.sotto.model.Owner
import com.serigalan.sotto.store.SottoDb
import java.util.UUID
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.InvalidKeyIdException
import org.signal.libsignal.protocol.NoSessionException
import org.signal.libsignal.protocol.ReusedBaseKeyException
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.ecc.ECPublicKey
import org.signal.libsignal.protocol.groups.state.SenderKeyRecord
import org.signal.libsignal.protocol.state.IdentityKeyStore.Direction
import org.signal.libsignal.protocol.state.IdentityKeyStore.IdentityChange
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.PreKeyRecord
import org.signal.libsignal.protocol.state.SessionRecord
import org.signal.libsignal.protocol.state.SignalProtocolStore
import org.signal.libsignal.protocol.state.SignedPreKeyRecord

/**
 * The keys of one of the account's two identities, as libsignal wants to see them. It reads and writes the
 * database directly and is only used inside a transaction, so that the state of the encryption and what was
 * encrypted with it are kept together.
 */
internal class Keyring(private val db: SottoDb, val owner: Owner, private val now: Long) : SignalProtocolStore {
    private val keys = db.keysQueries

    /** The service id of this identity. */
    val id: String = checkNotNull(if (owner == Owner.ACI) db[Account.ACI] else db[Account.PNI]?.let { "PNI:$it" }) { "not linked" }

    /** The number of this device. */
    val device: Int = checkNotNull(db[Account.DEVICE]) { "not linked" }.toInt()

    override fun getIdentityKeyPair(): IdentityKeyPair =
        IdentityKeyPair(checkNotNull(db[if (owner == Owner.ACI) Account.ACI_KEYS else Account.PNI_KEYS]) { "no keys" }.array)

    override fun getLocalRegistrationId(): Int =
        checkNotNull(db[if (owner == Owner.ACI) Account.ACI_REGISTRATION else Account.PNI_REGISTRATION]) { "not registered" }.toInt()

    override fun getIdentity(address: SignalProtocolAddress): IdentityKey? =
        keys.identityOf(owner, address.name).executeAsOneOrNull()?.let { IdentityKey(it.key) }

    /** A new key is taken as it is, as in Signal's apps, unless the user had compared the old one with the other person. */
    override fun saveIdentity(address: SignalProtocolAddress, identityKey: IdentityKey): IdentityChange {
        val name = address.name
        val new = identityKey.serialize()
        val old = keys.identityOf(owner, name).executeAsOneOrNull()
        if (old != null && old.key.contentEquals(new)) return IdentityChange.NEW_OR_UNCHANGED
        val careful = old != null && db.noteNewKey(name, now)
        keys.putIdentity(owner, name, new, now, approved = !careful)
        if (old == null) return IdentityChange.NEW_OR_UNCHANGED
        for (device in keys.devices(owner, name).executeAsList()) if (device != address.deviceId.toLong()) archive(name, device.toInt())
        keys.unshareAddress(name)
        return IdentityChange.REPLACED_EXISTING
    }

    override fun isTrustedIdentity(address: SignalProtocolAddress, identityKey: IdentityKey, direction: Direction): Boolean {
        if (address.name == db[Account.ACI]) return identityKey == IdentityKeyPair(db[Account.ACI_KEYS]!!.array).publicKey
        if (direction == Direction.RECEIVING) return true
        val known = keys.identityOf(owner, address.name).executeAsOneOrNull() ?: return true
        return known.approved && known.key.contentEquals(identityKey.serialize())
    }

    override fun loadSession(address: SignalProtocolAddress): SessionRecord = sessionOf(address) ?: SessionRecord()

    override fun loadExistingSessions(addresses: List<SignalProtocolAddress>): List<SessionRecord> =
        addresses.map { sessionOf(it) ?: throw NoSessionException(it, "no session") }

    override fun getSubDeviceSessions(name: String): List<Int> = devices(name).filter { it != 1 }

    override fun storeSession(address: SignalProtocolAddress, record: SessionRecord) =
        keys.putSession(owner, address.name, address.deviceId.toLong(), record.serialize()).ignore()

    override fun containsSession(address: SignalProtocolAddress): Boolean = sessionOf(address)?.hasSenderChain() == true

    override fun deleteSession(address: SignalProtocolAddress) = keys.dropSession(owner, address.name, address.deviceId.toLong()).ignore()

    override fun deleteAllSessions(name: String) = keys.dropSessions(owner, name).ignore()

    fun sessionOf(address: SignalProtocolAddress): SessionRecord? =
        keys.session(owner, address.name, address.deviceId.toLong()).executeAsOneOrNull()?.let(::SessionRecord)

    /** The devices something can be encrypted for right away. */
    fun devices(name: String): List<Int> =
        keys.devices(owner, name).executeAsList().map { it.toInt() }.filter { containsSession(SignalProtocolAddress(name, it)) }

    /** Ends a session, but keeps it for messages that are still under way. */
    fun archive(name: String, device: Int) {
        val address = SignalProtocolAddress(name, device)
        val session = sessionOf(address) ?: return
        session.archiveCurrentState()
        storeSession(address, session)
        keys.unshareDevice(name, device.toLong())
    }

    override fun loadPreKey(id: Int): PreKeyRecord = PreKeyRecord(record(KeyKind.ONE_TIME, id))
    override fun storePreKey(id: Int, record: PreKeyRecord) = put(KeyKind.ONE_TIME, id, record.serialize())
    override fun containsPreKey(id: Int): Boolean = has(KeyKind.ONE_TIME, id)
    override fun removePreKey(id: Int) = keys.dropPrekey(owner, KeyKind.ONE_TIME, id.toLong()).ignore()

    override fun loadSignedPreKey(id: Int): SignedPreKeyRecord = SignedPreKeyRecord(record(KeyKind.SIGNED, id))
    override fun loadSignedPreKeys(): List<SignedPreKeyRecord> = keys.prekeys(owner, KeyKind.SIGNED).executeAsList().map { SignedPreKeyRecord(it.record) }
    override fun storeSignedPreKey(id: Int, record: SignedPreKeyRecord) = put(KeyKind.SIGNED, id, record.serialize())
    override fun containsSignedPreKey(id: Int): Boolean = has(KeyKind.SIGNED, id)
    override fun removeSignedPreKey(id: Int) = keys.dropPrekey(owner, KeyKind.SIGNED, id.toLong()).ignore()

    // Post-quantum keys come in two kinds with common numbers: some are used once, one is there when they run out.
    override fun loadKyberPreKey(id: Int): KyberPreKeyRecord =
        KyberPreKeyRecord(record(if (has(KeyKind.KYBER, id)) KeyKind.KYBER else KeyKind.LAST_RESORT, id))

    override fun loadKyberPreKeys(): List<KyberPreKeyRecord> =
        listOf(KeyKind.KYBER, KeyKind.LAST_RESORT).flatMap { keys.prekeys(owner, it).executeAsList() }.map { KyberPreKeyRecord(it.record) }

    override fun storeKyberPreKey(id: Int, record: KyberPreKeyRecord) = put(KeyKind.KYBER, id, record.serialize())
    override fun containsKyberPreKey(id: Int): Boolean = has(KeyKind.KYBER, id) || has(KeyKind.LAST_RESORT, id)

    override fun markKyberPreKeyUsed(id: Int, signedId: Int, baseKey: ECPublicKey) {
        if (has(KeyKind.KYBER, id)) {
            keys.dropPrekey(owner, KeyKind.KYBER, id.toLong())
            return
        }
        // The last resort is used more than once, but never twice for the same first message.
        val base = baseKey.serialize()
        if (keys.wasUsed(owner, id.toLong(), signedId.toLong(), base).executeAsOne() > 0) throw ReusedBaseKeyException()
        keys.use(owner, id.toLong(), signedId.toLong(), base)
    }

    override fun storeSenderKey(sender: SignalProtocolAddress, distributionId: UUID, record: SenderKeyRecord) =
        keys.putSenderKey(sender.name, sender.deviceId.toLong(), distributionId.toString(), record.serialize()).ignore()

    override fun loadSenderKey(sender: SignalProtocolAddress, distributionId: UUID): SenderKeyRecord? =
        keys.senderKey(sender.name, sender.deviceId.toLong(), distributionId.toString()).executeAsOneOrNull()?.let(::SenderKeyRecord)

    fun put(kind: KeyKind, id: Int, record: ByteArray) = keys.putPrekey(owner, kind, id.toLong(), record, now).ignore()

    private fun has(kind: KeyKind, id: Int) = keys.prekey(owner, kind, id.toLong()).executeAsOneOrNull() != null

    private fun record(kind: KeyKind, id: Int): ByteArray =
        keys.prekey(owner, kind, id.toLong()).executeAsOneOrNull() ?: throw InvalidKeyIdException("no key $id")
}

/** The number of changed rows is of no interest where an interface expects nothing back. */
private fun Any.ignore() = Unit
