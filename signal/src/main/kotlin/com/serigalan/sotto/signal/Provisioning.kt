// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.Ask
import com.serigalan.sotto.core.Bytes
import com.serigalan.sotto.core.Clock
import com.serigalan.sotto.core.LinkStep
import com.serigalan.sotto.core.Linking
import com.serigalan.sotto.core.News
import com.serigalan.sotto.core.Work
import com.serigalan.sotto.core.forgetEverything
import com.serigalan.sotto.core.get
import com.serigalan.sotto.core.learnProfileKey
import com.serigalan.sotto.core.person
import com.serigalan.sotto.core.self
import com.serigalan.sotto.core.set
import com.serigalan.sotto.core.todo
import com.serigalan.sotto.model.KeyKind
import com.serigalan.sotto.model.Owner
import com.serigalan.sotto.store.SottoDb
import com.serigalan.sotto.store.Store
import java.io.IOException
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.Base64
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.signal.libsignal.net.ChatConnectionListener
import org.signal.libsignal.net.ChatServiceException
import org.signal.libsignal.net.ProvisioningConnection
import org.signal.libsignal.net.ProvisioningConnectionListener
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.InvalidMessageException
import org.signal.libsignal.protocol.ecc.ECPrivateKey
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.SignedPreKeyRecord
import org.signal.libsignal.provisioning.v1.RecvProvisionCiphertextState
import org.whispersystems.signalservice.internal.push.ProvisionMessage

/**
 * Links this phone to an account: the main device scans a code with a key of ours, sends what makes up the account
 * encrypted with it, and with that this phone registers as another device.
 */
internal class Provisioning(
    /** Opens and starts a connection on which the main device can answer. */
    private val connect: suspend (ProvisioningConnectionListener) -> ProvisioningConnection,
    private val ask: suspend (path: String, json: String, authorization: String) -> Reply<Raw>,
    private val store: Store,
    private val clock: Clock,
) : Linking {

    override fun link(name: String): Flow<LinkStep> = flow {
        val message = receive() ?: return@flow emit(LinkStep.Failed(LinkStep.Why.OFFLINE))
        emit(LinkStep.Registering)
        emit(register(message, name))
    }

    private sealed interface FromServer {
        class Address(val address: String) : FromServer
        class Envelope(val bytes: ByteArray) : FromServer
        data object Closed : FromServer
    }

    /** Shows codes until one of them is answered. Signal closes each after a while; then there is a new one. */
    private suspend fun FlowCollector<LinkStep>.receive(): ProvisionMessage? {
        var failures = 0
        repeat(MOST_CODES) {
            if (failures == 0) emit(LinkStep.Connecting)
            val news = Channel<FromServer>(Channel.UNLIMITED)
            val listener = object : ProvisioningConnectionListener {
                override fun onReceivedAddress(chat: ProvisioningConnection, address: String, ack: ChatConnectionListener.ServerMessageAck) {
                    news.trySend(FromServer.Address(address))
                    runCatching { ack.send() }
                }

                override fun onReceivedEnvelope(chat: ProvisioningConnection, envelope: ByteArray, ack: ChatConnectionListener.ServerMessageAck) {
                    news.trySend(FromServer.Envelope(envelope))
                    runCatching { ack.send() }
                }

                override fun onConnectionInterrupted(chat: ProvisioningConnection, disconnectReason: ChatServiceException?) {
                    news.trySend(FromServer.Closed)
                }
            }
            val keys = RecvProvisionCiphertextState.generate()
            val connection = try {
                withTimeout(CONNECT) { connect(listener) }
            } catch (_: TimeoutCancellationException) {
                null
            } catch (_: IOException) {
                null
            }
            if (connection == null) {
                if (++failures >= MOST_FAILURES) return null
                return@repeat
            }
            failures = 0
            try {
                while (true) when (val new = withTimeoutOrNull(CODE_LASTS) { news.receive() } ?: FromServer.Closed) {
                    is FromServer.Address -> emit(LinkStep.Code(url(new.address, keys.publicKey.serialize())))
                    is FromServer.Envelope -> {
                        try {
                            return ProvisionMessage.ADAPTER.decode(keys.decryptEnvelope(new.bytes))
                        } catch (_: InvalidMessageException) {
                            // Not meant for this code: go on waiting.
                        } catch (_: IOException) {
                            // Makes no sense: go on waiting.
                        }
                    }
                    FromServer.Closed -> break
                }
            } finally {
                runCatching { connection.disconnect() }
            }
        }
        return null
    }

    @Serializable
    private class LinkReply(val deviceId: Int)

    private suspend fun register(message: ProvisionMessage, name: String): LinkStep {
        val aci = aciOf(message.aciBinary, message.aci) ?: return failed(LinkStep.Why.OTHER)
        val aciKeys = pair(message.aciIdentityKeyPublic?.toByteArray(), message.aciIdentityKeyPrivate?.toByteArray()) ?: return failed(LinkStep.Why.OTHER)
        val pniKeys = pair(message.pniIdentityKeyPublic?.toByteArray(), message.pniIdentityKeyPrivate?.toByteArray())
        val pni = pniOf(message)
        val code = message.provisioningCode ?: return failed(LinkStep.Why.OTHER)
        val password = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(18).also(SecureRandom()::nextBytes))
        val now = clock.now()
        val ids = List(4) { KeyMaker.firstNumber() }
        val new = NewDevice(
            aci, pni.takeIf { pniKeys != null }, message.number?.ifEmpty { null }, password, aciKeys, pniKeys,
            registration = registration(), pniRegistration = registration(),
            signed = KeyMaker.signed(ids[0], aciKeys, now), lastResort = KeyMaker.quantum(ids[1], aciKeys, now),
            pniSigned = pniKeys?.let { KeyMaker.signed(ids[2], it, now) }, pniLastResort = pniKeys?.let { KeyMaker.quantum(ids[3], it, now) },
        )
        // Whoever has no number is named by the account itself.
        val login = "${new.number ?: aci}:$password"
        val reply = ask(PATH, Json.encodeToString(LinkRequest.serializer(), new.request(code, name)), "Basic " + Base64.getEncoder().encodeToString(login.encodeToByteArray()))
        return when (reply) {
            is Reply.Ok -> {
                val device = Json { ignoreUnknownKeys = true }.decodeFromString(LinkReply.serializer(), reply.value.text).deviceId
                store.write { keep(new, device, message) }
                LinkStep.Linked
            }
            is Reply.Later -> failed(LinkStep.Why.OFFLINE)
            is Reply.No -> failed(
                when (reply.status) {
                    403 -> LinkStep.Why.EXPIRED
                    409 -> LinkStep.Why.OUTDATED
                    411 -> LinkStep.Why.TOO_MANY_DEVICES
                    else -> LinkStep.Why.OTHER
                },
            )
        }
    }

    private fun failed(why: LinkStep.Why) = LinkStep.Failed(why)

    private fun pniOf(message: ProvisionMessage): String? = message.pniBinary?.takeIf { it.size == 16 }?.let { aciOf(it, null) } ?: message.pni?.removePrefix("PNI:")?.ifEmpty { null }

    private fun pair(public: ByteArray?, private: ByteArray?): IdentityKeyPair? = try {
        if (public == null || private == null || private.isEmpty()) null else IdentityKeyPair(IdentityKey(public), ECPrivateKey(private))
    } catch (_: org.signal.libsignal.protocol.InvalidKeyException) {
        null
    }

    /** Between 1 and 16380, as the server demands. */
    private fun registration() = 1 + SecureRandom().nextInt(16_380)

    /** Starts over with the keys, and keeps chats that are already here, unless they are those of another account. */
    private fun SottoDb.keep(new: NewDevice, device: Int, message: ProvisionMessage) {
        val before = this[Account.ACI]
        if (before != null && before != new.aci) forgetEverything()
        with(keysQueries) {
            clearIdentities()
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
        this[Account.PROFILE_KEY] = message.profileKey?.kept()
        this[Account.POOL] = message.accountEntropyPool
        this[Account.MEDIA_KEY] = message.mediaRootBackupKey?.kept()
        this[Account.SALT] = message.authCredentialSalt?.kept()
        this[Account.HISTORY_KEY] = message.ephemeralBackupKey?.takeIf { it.size == 32 }?.kept()
        this[Account.SIGNED_OUT] = null
        this[Account.SELF] = person(new.aci, new.pni, new.number)
        personQueries.setKnown(true, self)
        message.profileKey?.let { learnProfileKey(self, it.kept()) }
        val now = clock.now()
        for ((owner, signed, last) in listOf(Triple(Owner.ACI, new.signed, new.lastResort), Triple(Owner.PNI, new.pniSigned, new.pniLastResort))) {
            if (signed == null || last == null) continue
            keysQueries.putPrekey(owner, KeyKind.SIGNED, signed.id.toLong(), signed.serialize(), now)
            keysQueries.putPrekey(owner, KeyKind.LAST_RESORT, last.id.toLong(), last.serialize(), now)
            this[KeyKeeper.NEXT_SIGNED.getValue(owner)] = KeyMaker.next(signed.id).toLong()
            this[KeyKeeper.NEXT_QUANTUM.getValue(owner)] = KeyMaker.next(last.id).toLong()
        }
        todo(Work.KeepKeys, now, once = true)
        if (this[Account.HISTORY_KEY] != null) todo(Work.ReadHistory, now, once = true)
        todo(Work.ReadStorage, now, once = true)
        todo(Work.ReadProfile(self), now, once = true)
        for (what in listOf(Ask.What.CONFIGURATION, Ask.What.BLOCKED, Ask.What.CONTACTS, Ask.What.KEYS)) todo(Work.Tell(News.Wanted(what)), now)
    }

    private companion object {
        const val PATH = "/v1/devices/link"
        const val CONNECT = 30_000L

        /** Signal gives a code 90 seconds. */
        const val CODE_LASTS = 100_000L
        const val MOST_CODES = 20
        const val MOST_FAILURES = 3

        /** `backup5` offers to take over the messages of the main device; the others, to do without a phone number. */
        fun url(address: String, key: ByteArray): String {
            fun part(text: String) = URLEncoder.encode(text, "UTF-8")
            return "sgnl://linkdevice?uuid=${part(address)}&pub_key=${part(Base64.getEncoder().encodeToString(key))}&capabilities=backup5,nopni,nopni2"
        }
    }
}

/** What the new device is made of. */
private class NewDevice(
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
