// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Bytes
import com.serigalan.sotto.core.Clock
import com.serigalan.sotto.core.How
import java.util.Optional
import java.util.UUID
import okio.ByteString.Companion.toByteString
import org.signal.libsignal.metadata.certificate.CertificateValidator
import org.signal.libsignal.metadata.certificate.SenderCertificate
import org.signal.libsignal.metadata.certificate.ServerCertificate
import org.signal.libsignal.net.Profile
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.ServiceId
import org.signal.libsignal.protocol.ecc.ECKeyPair
import org.signal.libsignal.protocol.message.CiphertextMessage
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.PreKeyBundle
import org.signal.libsignal.protocol.state.PreKeyRecord
import org.signal.libsignal.protocol.state.SignedPreKeyRecord
import org.signal.libsignal.usernames.Username
import org.signal.libsignal.zkgroup.groupsend.GroupSendFullToken
import org.signal.libsignal.zkgroup.ServerPublicParams
import org.signal.libsignal.zkgroup.profiles.ExpiringProfileKeyCredential
import org.signal.libsignal.zkgroup.profiles.ProfileKey
import org.whispersystems.signalservice.internal.push.Envelope

/**
 * A chat server for tests. It knows accounts, their devices and the keys these left, is as strict as the real one
 * about the devices a message is for, and passes on envelopes it cannot open.
 */
internal class FakeSignal(private val clock: Clock) {
    private val root = ECKeyPair.generate()
    private val signer = ECKeyPair.generate()
    private val server = ServerCertificate(root.privateKey, 1, signer.publicKey)
    val validator = CertificateValidator(root.publicKey)

    /** What a device left for one of the two identities of its account. */
    class Keys {
        val plain = ArrayDeque<PreKeyRecord>()
        val quantum = ArrayDeque<KyberPreKeyRecord>()
        var signed: SignedPreKeyRecord? = null
        var lastResort: KyberPreKeyRecord? = null
    }

    class Device(val number: Int, val registration: Int, private val receive: suspend (ByteArray, Long) -> Unit) {
        val keys = ServiceId.Kind.entries.associateWith { Keys() }

        /** Without a connection; what comes meanwhile waits for it. */
        var away = false
        private val waiting = ArrayDeque<Pair<ByteArray, Long>>()

        suspend fun deliver(envelope: ByteArray, at: Long) = if (away) waiting += envelope to at else receive(envelope, at)

        suspend fun comeBack() {
            away = false
            while (waiting.isNotEmpty()) waiting.removeFirst().let { (envelope, at) -> receive(envelope, at) }
        }

        /** As it was given when it was linked; only the account can read it. */
        var name: ByteArray? = null

        /** Those of the account itself. */
        val own get() = keys.getValue(ServiceId.Kind.ACI)
    }

    class Account(var identity: IdentityKeyPair, val profileKey: ByteArray) {
        val devices = LinkedHashMap<Int, Device>()
        var profile = Profile("", "", "", "", null, null, null, emptyList())
        var hasProfile = true
        var recovery: ByteArray? = null

        /** Signal keeps a username for a while for whoever comes back, and with it the link. */
        var formerly: Pair<Username, UUID>? = null
        var username: Username? = null
        var usernameLink: Pair<UUID, ByteArray>? = null
        var reserved: Username? = null

        /** What stands for the phone number, with keys of its own. */
        val pni = aci()
        val pniIdentity: IdentityKeyPair = IdentityKeyPair.generate()
        var number: String? = null
    }

    val accounts = HashMap<String, Account>()

    /** Its file servers; they are only started where files are sent. */
    val files by lazy { FakeFiles() }
    val groups by lazy { FakeGroups(clock) }
    val backups by lazy { FakeBackups(clock, files) }
    val linking = FakeLinking()
    val rooms = ToyRooms()
    fun now(): java.time.Instant = java.time.Instant.ofEpochMilli(clock.now())

    /** How many messages were handed over sealed and openly. */
    var sealed = 0
    var open = 0

    /** Whether phones send to groups at once, and how many messages came that way. */
    var crowds = false
    var crowded = 0

    /** Everything is refused with this until it is taken away. */
    var trouble: Handed? = null

    private fun account(id: ServiceId) = if (id is ServiceId.Pni) accounts.values.find { "PNI:${it.pni}" == id.toServiceIdString() } else accounts[id.toServiceIdString()]

    private fun <T> mismatch(to: ServiceId, account: Account, messages: List<ForDevice<T>>, without: Int? = null): Handed.Devices? {
        val real = account.devices.filterKeys { it != without }
        val named = messages.associateBy { it.device }
        val missing = real.keys - named.keys
        val extra = named.keys - real.keys
        val stale = named.values.filter { it.device in real && real.getValue(it.device).registration != it.registration }.map { it.device }
        if (missing.isEmpty() && extra.isEmpty() && stale.isEmpty()) return null
        return Handed.Devices(listOf(Handed.Devices.Change(to, missing.toList(), extra.toList(), stale)))
    }

    private suspend fun deliver(to: ServiceId, device: Device, type: Envelope.Type, bytes: ByteArray, sentAt: Long, from: Pair<String, Int>?) {
        val envelope = Envelope(
            type = type, destinationServiceId = to.toServiceIdString(), clientTimestamp = sentAt, serverTimestamp = clock.now(),
            content = bytes.toByteString(), sourceServiceId = from?.first, sourceDeviceId = from?.second,
        )
        device.deliver(envelope.encode(), clock.now())
    }

    private fun type(message: CiphertextMessage) = when (message.type) {
        CiphertextMessage.PREKEY_TYPE -> Envelope.Type.PREKEY_MESSAGE
        CiphertextMessage.PLAINTEXT_CONTENT_TYPE -> Envelope.Type.PLAINTEXT_CONTENT
        else -> Envelope.Type.DOUBLE_RATCHET
    }

    /** The server as one device sees it. */
    fun seenBy(aci: String, which: () -> Int) = object : Service {
        private val number get() = which()
        private val own get() = accounts.getValue(aci)

        override suspend fun bundles(of: ServiceId, device: Int?, access: Access?): Reply<Bundles> {
            val account = account(of) ?: return Reply.No(404)
            val devices = account.devices.values.filter { device == null || it.number == device }.ifEmpty { return Reply.No(404) }
            val identity = (if (of is ServiceId.Pni) account.pniIdentity else account.identity).publicKey
            return Reply.Ok(Bundles(identity, devices.map { bundle(identity, it, it.keys.getValue(of.kind)) }))
        }

        private fun bundle(identity: IdentityKey, device: Device, keys: Keys): PreKeyBundle {
            val once = keys.plain.removeFirstOrNull()
            val kyber = keys.quantum.removeFirstOrNull() ?: keys.lastResort!!
            val signed = keys.signed!!
            return PreKeyBundle(
                device.registration, device.number, once?.id ?: PreKeyBundle.NULL_PRE_KEY_ID, once?.keyPair?.publicKey,
                signed.id, signed.keyPair.publicKey, signed.signature, identity, kyber.id, kyber.keyPair.publicKey, kyber.signature,
            )
        }

        override suspend fun sealed(to: ServiceId, sentAt: Long, messages: List<ForDevice<ByteArray>>, access: Access, how: How): Handed {
            trouble?.let { return it }
            val account = account(to) ?: return Handed.Gone
            if (access is Access.Key && !access.bytes.contentEquals(ProfileKey(account.profileKey).deriveAccessKey())) return Handed.NoAccess
            if (access is Access.Group) groups.check(access.token, listOf(to))
            mismatch(to, account, messages)?.let { return it }
            sealed++
            for (message in messages) deliver(to, account.devices.getValue(message.device), Envelope.Type.UNIDENTIFIED_SENDER, message.message, sentAt, null)
            return Handed.Ok
        }

        override suspend fun openly(to: ServiceId, sentAt: Long, messages: List<ForDevice<CiphertextMessage>>, how: How): Handed {
            trouble?.let { return it }
            val account = account(to) ?: return Handed.Gone
            mismatch(to, account, messages)?.let { return it }
            open++
            for (m in messages) deliver(to, account.devices.getValue(m.device), type(m.message), m.message.serialize(), sentAt, aci to number)
            // The server knows who sent it, so it is the one to say that it arrived.
            if (messages.any { it.message.type != CiphertextMessage.PLAINTEXT_CONTENT_TYPE }) {
                val receipt = Envelope(type = Envelope.Type.SERVER_DELIVERY_RECEIPT, destinationServiceId = aci, clientTimestamp = sentAt, sourceServiceId = to.toServiceIdString(), sourceDeviceId = 1)
                for (device in own.devices.values) device.deliver(receipt.encode(), clock.now())
            }
            return Handed.Ok
        }

        override suspend fun toOwnDevices(sentAt: Long, messages: List<ForDevice<CiphertextMessage>>): Handed {
            trouble?.let { return it }
            val id = ServiceId.parseFromString(aci)
            mismatch(id, own, messages, without = number)?.let { return it }
            for (m in messages) deliver(id, own.devices.getValue(m.device), type(m.message), m.message.serialize(), sentAt, aci to number)
            return Handed.Ok
        }

        override suspend fun toMany(message: ByteArray, sentAt: Long, token: GroupSendFullToken, how: How): Pair<Handed, List<ServiceId>> {
            trouble?.let { return it to emptyList() }
            val many = ToMany.parse(message)
            groups.check(token, many.recipients.keys)
            val changes = many.recipients.mapNotNull { (id, devices) -> account(id)?.let { mismatch(id, it, devices.map { (device, registration) -> ForDevice(device, registration, Unit) }) } }.flatMap { it.changes }
            if (changes.isNotEmpty()) return Handed.Devices(changes) to emptyList()
            crowded++
            for ((id, devices) in many.recipients) for ((device, _) in devices) {
                deliver(id, account(id)!!.devices.getValue(device), Envelope.Type.UNIDENTIFIED_SENDER, many.messageFor(id), sentAt, null)
            }
            return Handed.Ok to emptyList()
        }

        override suspend fun certificate(): Reply<SenderCertificate> =
            Reply.Ok(server.issue(signer.privateKey, aci, Optional.empty(), number, own.identity.publicKey.publicKey, clock.now() + 7 * 24 * 3_600_000L))

        private fun keys(kind: ServiceId.Kind) = own.devices.getValue(number).keys.getValue(kind)

        override suspend fun keyCounts(kind: ServiceId.Kind): Reply<KeyCounts> = keys(kind).let { Reply.Ok(KeyCounts(it.plain.size, it.quantum.size)) }

        override suspend fun leaveKeys(kind: ServiceId.Kind, plain: List<PreKeyRecord>, quantum: List<KyberPreKeyRecord>): Reply<Unit> {
            if (plain.isNotEmpty()) keys(kind).plain.apply { clear(); addAll(plain) }
            if (quantum.isNotEmpty()) keys(kind).quantum.apply { clear(); addAll(quantum) }
            return Reply.Ok(Unit)
        }

        override suspend fun leaveRecovery(key: org.signal.libsignal.net.SvrKey): Reply<Unit> {
            own.recovery = key.deriveRegistrationRecoveryPassword()
            return Reply.Ok(Unit)
        }

        override suspend fun leaveLastingKeys(kind: ServiceId.Kind, signed: SignedPreKeyRecord, lastResort: KyberPreKeyRecord): Reply<Unit> {
            keys(kind).signed = signed
            keys(kind).lastResort = lastResort
            return Reply.Ok(Unit)
        }

        override suspend fun profile(of: ServiceId.Aci, key: ProfileKey, access: Access?): Reply<Told> {
            val account = account(of) ?: return Reply.No(404)
            if (!key.serialize().contentEquals(account.profileKey)) return Reply.No(404)
            return Reply.Ok(account.profile.run { Told(givenName, familyName, about, account.identity.publicKey) })
        }

        override suspend fun byNumber(number: String, known: Map<ServiceId.Aci, ProfileKey>): Reply<Pair<ServiceId.Aci?, ServiceId.Pni?>> {
            val (aci, account) = accounts.entries.find { it.value.number == number } ?: return Reply.Ok(null to null)
            val id = ServiceId.Aci.parseFromString(aci)
            return Reply.Ok(id.takeIf { known[it]?.serialize().contentEquals(account.profileKey) } to ServiceId.Pni.parseFromString("PNI:${account.pni}"))
        }

        override suspend fun byUsername(name: Username): Reply<ServiceId.Aci?> =
            Reply.Ok(accounts.entries.find { it.value.username?.hash == name.hash }?.key?.let { ServiceId.Aci.parseFromString(it) })

        override suspend fun byUsernameLink(handle: UUID, entropy: ByteArray): Reply<Username?> {
            val link = accounts.values.firstNotNullOfOrNull { it.usernameLink?.takeIf { link -> link.first == handle } } ?: return Reply.Ok(null)
            return Reply.Ok(Username.fromLink(Username.UsernameLink(entropy, link.second)))
        }

        override suspend fun changeProfile(key: ProfileKey, edit: (Profile) -> Profile): Reply<Profile> {
            if (!key.serialize().contentEquals(own.profileKey)) return Reply.No(409)
            own.profile = edit(own.profile)
            return Reply.Ok(own.profile)
        }

        override suspend fun reserveUsername(names: List<Username>): Reply<Username> =
            names.find { name -> accounts.values.none { it !== own && it.username?.hash == name.hash } }?.let { own.reserved = it; Reply.Ok(it) } ?: Reply.No(409)

        override suspend fun takeUsername(name: Username, link: ByteArray): Reply<UUID> {
            val formerly = own.formerly?.takeIf { it.first.hash == name.hash }
            if (own.reserved?.hash != name.hash && formerly == null) return Reply.No(409)
            own.username = name
            own.usernameLink = (if (own.reserved == null && formerly != null) formerly.second else UUID.randomUUID()) to link
            own.reserved = null
            return Reply.Ok(own.usernameLink!!.first)
        }

        override suspend fun dropUsername(): Reply<Unit> {
            own.username = null
            own.usernameLink = null
            return Reply.Ok(Unit)
        }

        override suspend fun uploadPlace(size: Long): Reply<UploadPlace> = Reply.Ok(files.place())

        override suspend fun devices(): Reply<List<Known>> = Reply.Ok(own.devices.values.map { Known(it.number, it.name, clock.now()) })
        override suspend fun wholeProfile(key: ProfileKey): Reply<Profile?> = Reply.Ok(own.profile.takeIf { own.hasProfile })
        override suspend fun ownDevices(): Reply<List<Int>> = Reply.Ok(own.devices.keys.filter { it != number })
        override suspend fun ask(method: String, path: String, json: String?, asOurselves: Boolean, headers: Map<String, String>, timeout: Int): Reply<Raw> =
            when {
                path.startsWith("/v1/certificate/auth/group?") -> Reply.Ok(Raw(200, groups.passes(aci, own.pni).encodeToByteArray(), emptyMap()))
                path.startsWith("/v1/archives/") -> backups.answer(aci, number, method, path, json)
                path.startsWith("/v1/devices/") || path.startsWith("/v1/provisioning/") -> linking.answer(own, method, path, json)
                path == "/v2/calling/relays" -> Reply.Ok(Raw(200, """{"relays":[{"username":"u","password":"p","ttl":60,"urls":["turn:turn.test"],"urlsWithIps":["turn:192.0.2.1"],"hostname":"turn.test"}]}""".encodeToByteArray(), emptyMap()))
                path == "/v1/call-link/create-auth" -> Reply.Ok(Raw(200, groups.linkTicket(json!!.substringAfter(":\"").substringBefore('"'), aci).encodeToByteArray(), emptyMap()))
                else -> Reply.No(404)
            }

        override suspend fun credential(of: ServiceId.Aci, key: ProfileKey, parameters: ServerPublicParams): Reply<ExpiringProfileKeyCredential> =
            if (account(of)?.profileKey?.contentEquals(key.serialize()) == true) Reply.Ok(groups.credential(of, key)) else Reply.No(401)
    }

    companion object {
        fun aci(): String = UUID.randomUUID().toString()
        fun key(): Bytes = Bytes(kotlin.random.Random.nextBytes(32))
    }
}
