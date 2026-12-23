// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.Ask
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
import com.serigalan.sotto.store.SottoDb
import com.serigalan.sotto.store.Store
import java.io.IOException
import java.net.URLEncoder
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
    /** Does something while the phone is not connected as the device it was so far. */
    private val away: suspend (suspend () -> LinkStep) -> LinkStep = { it() },
    /** Takes a device off its account, as itself. */
    private val leave: suspend (device: Long, authorization: String) -> Unit = { _, _ -> },
) : Linking {

    override fun link(name: String): Flow<LinkStep> = flow {
        val message = receive() ?: return@flow emit(LinkStep.Failed(LinkStep.Why.OFFLINE))
        emit(LinkStep.Registering)
        val before = store.read { former() }
        val step = away { register(message, name) }
        // The device this phone was until now would stay in the list, and nobody would be behind it any more.
        if (step == LinkStep.Linked && before != null) leave(before.device, basic("${before.aci}.${before.device}", before.password))
        emit(step)
    }

    private class Former(val aci: String, val device: Long, val password: String)

    /** The device of an account that this phone is already; null if it is none, or Signal has forgotten it. */
    private fun SottoDb.former(): Former? {
        if (this[Account.SIGNED_OUT] == true) return null
        return Former(this[Account.ACI] ?: return null, this[Account.DEVICE] ?: return null, this[Account.PASSWORD] ?: return null)
    }

    private fun basic(user: String, password: String) = "Basic " + Base64.getEncoder().encodeToString("$user:$password".encodeToByteArray())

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
        val new = NewDevice.make(aci, pni.takeIf { pniKeys != null }, message.number?.ifEmpty { null }, aciKeys, pniKeys, clock.now())
        // Whoever has no number is named by the account itself.
        val reply = ask(PATH, Json.encodeToString(LinkRequest.serializer(), new.request(code, name)), basic(new.number ?: aci, new.password))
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

    /** Starts over with the keys, and keeps chats that are already here, unless they are those of another account. */
    private fun SottoDb.keep(new: NewDevice, device: Int, message: ProvisionMessage) {
        val before = this[Account.ACI]
        if (before != null && before != new.aci) forgetEverything()
        keysQueries.clearIdentities()
        startOver(new, device, clock.now())
        this[Account.PROFILE_KEY] = message.profileKey?.kept()
        this[Account.POOL] = message.accountEntropyPool
        this[Account.MEDIA_KEY] = message.mediaRootBackupKey?.kept()
        this[Account.SALT] = message.authCredentialSalt?.kept()
        this[Account.HISTORY_KEY] = message.ephemeralBackupKey?.takeIf { it.size == 32 }?.kept()
        this[Account.SELF] = person(new.aci, new.pni, new.number)
        personQueries.setKnown(true, self)
        message.profileKey?.let { learnProfileKey(self, it.kept()) }
        val now = clock.now()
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
