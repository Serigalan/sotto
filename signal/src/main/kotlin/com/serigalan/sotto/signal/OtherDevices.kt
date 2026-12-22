// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.AddStep
import com.serigalan.sotto.core.Choice
import com.serigalan.sotto.core.Clock
import com.serigalan.sotto.core.ContactsCopy
import com.serigalan.sotto.core.Devices
import com.serigalan.sotto.core.MainResult
import com.serigalan.sotto.core.MediaFiles
import com.serigalan.sotto.core.OtherDevice
import com.serigalan.sotto.core.Outcome
import com.serigalan.sotto.core.Post
import com.serigalan.sotto.core.Power
import com.serigalan.sotto.core.Sent
import com.serigalan.sotto.core.get
import com.serigalan.sotto.store.Store
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.Base64
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okio.ByteString.Companion.toByteString
import org.signal.libsignal.messagebackup.BackupKey
import org.signal.libsignal.messagebackup.MessageBackupKey
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.InvalidKeyException
import org.signal.libsignal.protocol.ServiceId
import org.signal.libsignal.provisioning.v1.Provisioning as Encryption
import org.signal.libsignal.provisioning.v1.ProvisioningPublicKey
import org.whispersystems.signalservice.internal.push.ContactDetails
import org.whispersystems.signalservice.internal.push.ProvisionMessage
import org.whispersystems.signalservice.internal.push.ProvisioningVersion

/** What the main device does for the others: it lets them in, hands them what they need, and shows them out. */
internal class OtherDevices(
    private val service: Service, private val main: suspend (Int?) -> MainResult, private val archiver: Archiver, private val loader: Loader, private val post: Post,
    private val store: Store, private val media: MediaFiles, private val clock: Clock, private val power: Power, private val work: File,
    /** There may be one more device now, or one less. */
    private val changed: () -> Unit,
) : Devices {

    override suspend fun becomeMain(code: Int?): MainResult = main(code)

    override suspend fun others(): List<OtherDevice>? {
        val (own, keys) = store.read { this[Account.DEVICE]!!.toInt() to IdentityKeyPair(this[Account.ACI_KEYS]!!.array) }
        val devices = service.devices().orNull() ?: return null
        return devices.filter { it.id != own }.map { OtherDevice(it.id, it.name?.let { name -> DeviceNames.decrypt(name, keys) }?.ifBlank { null }, it.seenAt) }
    }

    override suspend fun remove(device: Int): Boolean {
        val gone = service.ask("DELETE", "/v1/devices/$device") is Reply.Ok
        if (gone) changed()
        return gone
    }

    /** What stands in the code of a new device: where it waits, the key it wants to be answered with, and what it can do. */
    private class Code(val address: String, val key: ByteArray, val abilities: Set<String>)

    private fun read(url: String): Code? = try {
        val address = URI(url.trim())
        val parts = address.rawQuery.orEmpty().split('&').filter { '=' in it }.associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
        val key = Base64.getDecoder().decode(parts["pub_key"].orEmpty().replace('-', '+').replace('_', '/'))
        val place = parts["uuid"]
        if (address.scheme != "sgnl" || address.host != "linkdevice" || place.isNullOrEmpty() || key.isEmpty()) null else Code(place, key, parts["capabilities"].orEmpty().split(',').toSet())
    } catch (_: URISyntaxException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    @Serializable
    private class Ticket(val verificationCode: String, val tokenIdentifier: String)

    @Serializable
    private class Linked(val id: Int, val registrationId: Int)

    @Serializable
    private class Envelope(val body: String)

    @Serializable
    private class Place(val cdn: Int? = null, val key: String? = null, val error: String? = null)

    @Serializable
    private class Transfer(val destinationDeviceId: Int, val destinationDeviceRegistrationId: Int, val transferArchive: Place)

    override fun add(url: String, history: Boolean): Flow<AddStep> = flow {
        val code = read(url) ?: return@flow emit(AddStep.Failed.NO_CODE)
        val key = try {
            ProvisioningPublicKey(code.key).also { Encryption.encryptProvisionMessage(it, ByteArray(1)) }
        } catch (_: InvalidKeyException) {
            return@flow emit(AddStep.Failed.NO_CODE)
        }
        emit(AddStep.Linking)
        val ticket = when (val reply = service.ask("GET", "/v1/devices/provisioning/code")) {
            is Reply.Ok -> JSON.decodeFromString(Ticket.serializer(), reply.value.text)
            is Reply.Later -> return@flow emit(AddStep.Failed.OFFLINE)
            is Reply.No -> return@flow emit(if (reply.status == 411) AddStep.Failed.TOO_MANY_DEVICES else AddStep.Failed.OTHER)
        }
        val secret = if (history && TAKES_HISTORY in code.abilities) ByteArray(32).also(SecureRandom()::nextBytes) else null
        val message = store.read {
            fun pair(keys: ByteArray) = IdentityKeyPair(keys).run { publicKey.serialize().toByteString() to privateKey.serialize().toByteString() }
            val aci = this[Account.ACI]!!
            val pni = this[Account.PNI]
            val own = pair(this[Account.ACI_KEYS]!!.array)
            val number = this[Account.PNI_KEYS]?.let { pair(it.array) }
            if (number == null && WITHOUT_NUMBER !in code.abilities) return@read null
            ProvisionMessage(
                aciIdentityKeyPublic = own.first, aciIdentityKeyPrivate = own.second, pniIdentityKeyPublic = number?.first, pniIdentityKeyPrivate = number?.second,
                aci = aci, aciBinary = aciBytes(aci), pni = pni, pniBinary = pni?.let(::aciBytes), number = this[Account.NUMBER], provisioningCode = ticket.verificationCode,
                profileKey = this[Account.PROFILE_KEY]?.wire(), readReceipts = this[Choice.READ_RECEIPTS] ?: true, provisioningVersion = ProvisioningVersion.CURRENT.value,
                accountEntropyPool = this[Account.POOL], mediaRootBackupKey = this[Account.MEDIA_KEY]?.wire(), authCredentialSalt = this[Account.SALT]?.wire(), ephemeralBackupKey = secret?.toByteString(),
            )
        } ?: return@flow emit(AddStep.Failed.OUTDATED)
        val body = Json.encodeToString(Envelope.serializer(), Envelope(Base64.getEncoder().encodeToString(Encryption.encryptProvisionMessage(key, message.encode()))))
        when (val reply = service.ask("PUT", "/v1/provisioning/${URLEncoder.encode(code.address, "UTF-8")}", body)) {
            is Reply.Ok -> Unit
            is Reply.Later -> return@flow emit(AddStep.Failed.OFFLINE)
            is Reply.No -> return@flow emit(if (reply.status == 404) AddStep.Failed.EXPIRED else AddStep.Failed.OTHER)
        }
        val linked = await(ticket.tokenIdentifier) ?: return@flow emit(AddStep.Failed.EXPIRED)
        changed()
        if (secret != null) {
            emit(AddStep.Copying)
            if (!copy(linked, secret)) return@flow emit(AddStep.Failed.WITHOUT_HISTORY)
        }
        emit(AddStep.Done)
    }

    /** Waits until the new device has registered with what it was sent. */
    private suspend fun await(token: String): Linked? {
        val since = clock.now()
        while (clock.now() - since < PATIENCE) {
            val reply = service.ask("GET", "/v1/devices/wait_for_linked_device/${URLEncoder.encode(token, "UTF-8")}?timeout=$WAIT", timeout = (WAIT + 10) * 1000)
            when {
                reply is Reply.Ok && reply.value.status == 200 -> return JSON.decodeFromString(Linked.serializer(), reply.value.text)
                reply is Reply.No -> return null
                reply is Reply.Later -> delay(reply.millis ?: 2_000)
            }
        }
        return null
    }

    /** Hands the new device all that was written so far, in a file that only it can open. */
    private suspend fun copy(to: Linked, secret: ByteArray): Boolean {
        val file = File(work.apply { mkdirs() }, "for-device")
        val place = try {
            val key = BackupKey(secret).let { MessageBackupKey(it, it.deriveBackupId(ServiceId.Aci.parseFromString(store.read { this[Account.ACI]!! }))) }
            archiver.write(file.outputStream().buffered(), key, ArchiveFor.DEVICE, clock.now())
            power.awake { loader.bring(file) }
        } catch (_: IOException) {
            null
        } finally {
            file.delete()
        }
        // The other device waits for a word, also for one that nothing is to come.
        val said = if (place != null) Place(place.cdn, place.key) else Place(error = "CONTINUE_WITHOUT_UPLOAD")
        val told = service.ask("PUT", "/v1/devices/transfer_archive", JSON.encodeToString(Transfer.serializer(), Transfer(to.id, to.registrationId, said)))
        return place != null && told is Reply.Ok
    }

    /** Sends the other devices the list of all contacts, as they ask for it after they were linked. */
    suspend fun tellContacts(at: Long): Outcome {
        val list = ByteArrayOutputStream()
        store.read {
            for (id in personQueries.familiar().executeAsList()) {
                val person = personQueries.byId(id).executeAsOne()
                val aci = person.aci ?: continue
                val chat = chatQueries.byPerson(id).executeAsOneOrNull()
                val entry = ContactDetails(
                    number = person.number, aci = aci, aciBinary = aciBytes(aci), name = personQueries.nameOf(id).executeAsOne().ifEmpty { null },
                    expireTimer = chat?.timer?.toInt(), expireTimerVersion = chat?.timer_version?.toInt(),
                ).encode()
                list.write(LocalBackups.size(entry.size))
                list.write(entry)
            }
        }
        val kept = media.keep(list.toByteArray().inputStream())
        try {
            val pointer = loader.bring(kept, "application/octet-stream") ?: return Outcome.Again()
            val sent = post.toOwnDevices(ContactsCopy(pointer.encode().toByteString().kept()), at)
            return if (sent is Sent.Later) Outcome.Again(sent.wait) else Outcome.Done
        } finally {
            media.file(kept.name).delete()
        }
    }

    private companion object {
        val JSON = Json { ignoreUnknownKeys = true; explicitNulls = false }

        /** What a new device says it can do: take over a history, and be one of an account without a phone number. */
        const val TAKES_HISTORY = "backup5"
        const val WITHOUT_NUMBER = "nopni"

        /** Seconds the server may take to answer. */
        const val WAIT = 30
        const val PATIENCE = 2 * 60_000L
    }
}
