// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.Bytes
import com.serigalan.sotto.core.Work
import com.serigalan.sotto.core.set
import com.serigalan.sotto.core.todo
import com.serigalan.sotto.model.KeyKind
import com.serigalan.sotto.model.Owner
import com.serigalan.sotto.store.SottoDb
import java.security.SecureRandom
import java.util.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.SignedPreKeyRecord

/** What a device is made of that is about to become one of an account. */
internal class NewDevice(
    val aci: String, val pni: String?, val number: String?, val password: String, val aciKeys: IdentityKeyPair, val pniKeys: IdentityKeyPair?,
    val registration: Int, val pniRegistration: Int, val signed: SignedPreKeyRecord, val lastResort: KyberPreKeyRecord,
    val pniSigned: SignedPreKeyRecord?, val pniLastResort: KyberPreKeyRecord?,
) {
    fun request(code: String, name: String) = LinkRequest(
        verificationCode = code,
        accountAttributes = DeviceAttributes(
            fetchesMessages = true, registrationId = registration, pniRegistrationId = pniRegistration.takeIf { pniKeys != null },
            name = Base64.getEncoder().encodeToString(DeviceNames.encrypt(name, aciKeys.publicKey)), capabilities = Capabilities.OURS,
        ),
        aciSignedPreKey = SignedKey.of(signed), pniSignedPreKey = pniSigned?.let(SignedKey::of),
        aciPqLastResortPreKey = SignedKey.of(lastResort), pniPqLastResortPreKey = pniLastResort?.let(SignedKey::of),
    )

    /** As it is kept until the server has answered: its own part only, since the keys of the account are known. */
    @Serializable
    private class Kept(
        val password: String, val registration: Int, val pniRegistration: Int, val signed: ByteArray, val lastResort: ByteArray, val pniSigned: ByteArray? = null, val pniLastResort: ByteArray? = null,
    )

    fun toJson(): String = Json.encodeToString(Kept.serializer(), Kept(password, registration, pniRegistration, signed.serialize(), lastResort.serialize(), pniSigned?.serialize(), pniLastResort?.serialize()))

    companion object {
        /** With new keys to write to it first, all of them signed with those of the account. */
        fun make(aci: String, pni: String?, number: String?, aciKeys: IdentityKeyPair, pniKeys: IdentityKeyPair?, now: Long): NewDevice {
            val random = SecureRandom()
            val ids = List(4) { KeyMaker.firstNumber() }
            // Between 1 and 16380, as the server demands.
            fun registration() = 1 + random.nextInt(16_380)
            return NewDevice(
                aci, pni, number, Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(18).also(random::nextBytes)), aciKeys, pniKeys,
                registration = registration(), pniRegistration = registration(),
                signed = KeyMaker.signed(ids[0], aciKeys, now), lastResort = KeyMaker.quantum(ids[1], aciKeys, now),
                pniSigned = pniKeys?.let { KeyMaker.signed(ids[2], it, now) }, pniLastResort = pniKeys?.let { KeyMaker.quantum(ids[3], it, now) },
            )
        }

        fun of(json: String, aci: String, pni: String?, number: String?, aciKeys: IdentityKeyPair, pniKeys: IdentityKeyPair?): NewDevice = Json.decodeFromString(Kept.serializer(), json).run {
            NewDevice(
                aci, pni, number, password, aciKeys, pniKeys, registration, pniRegistration, SignedPreKeyRecord(signed), KyberPreKeyRecord(lastResort),
                pniSigned?.let(::SignedPreKeyRecord), pniLastResort?.let(::KyberPreKeyRecord),
            )
        }
    }
}

/** Starts over as a device that was just registered. What was agreed on with others as the one before is of no use to it. */
internal fun SottoDb.startOver(new: NewDevice, device: Int, now: Long) {
    with(keysQueries) {
        clearSessions()
        clearPrekeys()
        clearUsed()
        clearSenderKeys()
        clearShared()
    }
    this[Account.ACI] = new.aci
    this[Account.PNI] = new.pni
    this[Account.NUMBER] = new.number
    this[Account.DEVICE] = device.toLong()
    this[Account.PASSWORD] = new.password
    this[Account.ACI_KEYS] = Bytes(new.aciKeys.serialize())
    this[Account.PNI_KEYS] = new.pniKeys?.let { Bytes(it.serialize()) }
    this[Account.ACI_REGISTRATION] = new.registration.toLong()
    this[Account.PNI_REGISTRATION] = new.pniRegistration.toLong()
    this[Account.SIGNED_OUT] = null
    for ((owner, signed, last) in listOf(Triple(Owner.ACI, new.signed, new.lastResort), Triple(Owner.PNI, new.pniSigned, new.pniLastResort))) {
        if (signed == null || last == null) continue
        keysQueries.putPrekey(owner, KeyKind.SIGNED, signed.id.toLong(), signed.serialize(), now)
        keysQueries.putPrekey(owner, KeyKind.LAST_RESORT, last.id.toLong(), last.serialize(), now)
        this[KeyKeeper.NEXT_SIGNED.getValue(owner)] = KeyMaker.next(signed.id).toLong()
        this[KeyKeeper.NEXT_QUANTUM.getValue(owner)] = KeyMaker.next(last.id).toLong()
    }
    todo(Work.KeepKeys, now, once = true)
}

@Serializable
internal class LinkRequest(
    val verificationCode: String, val accountAttributes: DeviceAttributes,
    val aciSignedPreKey: SignedKey, val pniSignedPreKey: SignedKey? = null, val aciPqLastResortPreKey: SignedKey, val pniPqLastResortPreKey: SignedKey? = null,
)

@Serializable
internal class DeviceAttributes(
    val fetchesMessages: Boolean, val registrationId: Int, val pniRegistrationId: Int? = null, val name: String, val capabilities: Map<String, Boolean>,
)

@Serializable
internal class SignedKey(val keyId: Int, val publicKey: String, val signature: String) {
    companion object {
        private fun text(bytes: ByteArray) = Base64.getEncoder().encodeToString(bytes)
        fun of(key: SignedPreKeyRecord) = SignedKey(key.id, text(key.keyPair.publicKey.serialize()), text(key.signature))
        fun of(key: KyberPreKeyRecord) = SignedKey(key.id, text(key.keyPair.publicKey.serialize()), text(key.signature))
    }
}

/**
 * What this device can do. An account only has some of these abilities while all its devices do, so leaving one out
 * would take it away from the other devices as well.
 */
internal object Capabilities {
    val OURS = mapOf(
        "storage" to true, "usernameChangeSyncMessage" to true, "optionalPhoneNumber" to true,
        "replyPrivately" to true, "contactDelete" to true, "adminRemoveAndDelete" to true, "attachmentBackfill" to false,
    )
}
