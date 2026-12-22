// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.Clock
import com.serigalan.sotto.core.Key
import com.serigalan.sotto.core.KnownAccount
import com.serigalan.sotto.core.KnownContact
import com.serigalan.sotto.core.KnownGroup
import com.serigalan.sotto.core.adopt
import com.serigalan.sotto.core.get
import com.serigalan.sotto.core.set
import com.serigalan.sotto.store.Store
import java.io.IOException
import java.security.GeneralSecurityException
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.ByteString
import org.signal.libsignal.messagebackup.AccountEntropyPool
import org.signal.libsignal.net.SvrKey
import org.signal.libsignal.protocol.kdf.HKDF
import org.whispersystems.signalservice.internal.storage.protos.AccountRecord
import org.whispersystems.signalservice.internal.storage.protos.ContactRecord
import org.whispersystems.signalservice.internal.storage.protos.GroupV2Record
import org.whispersystems.signalservice.internal.storage.protos.ManifestRecord
import org.whispersystems.signalservice.internal.storage.protos.ReadOperation
import org.whispersystems.signalservice.internal.storage.protos.StorageItems
import org.whispersystems.signalservice.internal.storage.protos.StorageManifest
import org.whispersystems.signalservice.internal.storage.protos.StorageRecord

/** The keys of the account's storage; all of them follow from the recovery key. */
internal class StorageKeys(pool: String) {
    private val key = SvrKey(AccountEntropyPool.deriveSvrKey(pool)).deriveStorageServiceKey()

    fun manifest(version: Long): ByteArray = hmac(key, "Manifest_$version".encodeToByteArray())

    /** Records follow the manifest's own secret; those of older clients the key of the storage. */
    fun item(id: ByteString, secret: ByteString): ByteArray =
        if (secret.size > 0) HKDF.deriveSecrets(secret.toByteArray(), "20240801_SIGNAL_STORAGE_SERVICE_ITEM_".encodeToByteArray() + id.toByteArray(), 32)
        else hmac(key, "Item_${id.base64()}".encodeToByteArray())
}

/** AES-GCM with the nonce in front, as Signal uses it for storage and profiles. */
internal object Gcm {
    private const val NONCE = 12

    fun decrypt(key: ByteArray, data: ByteArray): ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run {
        init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, data, 0, NONCE))
        doFinal(data, NONCE, data.size - NONCE)
    }

    fun encrypt(key: ByteArray, data: ByteArray): ByteArray {
        val nonce = ByteArray(NONCE).also(java.security.SecureRandom()::nextBytes)
        return nonce + Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            doFinal(data)
        }
    }
}

/** Contacts, groups, pins and settings, which an account keeps encrypted on the server for all its devices. */
internal class AccountStorage(private val service: Service, private val http: Http, private val store: Store, private val clock: Clock, private val base: String = Servers.STORAGE) {

    @Serializable
    private class Login(val username: String, val password: String)

    /** Reads what changed since the last time and takes it over. */
    suspend fun read(): Reply<Unit> {
        val pool = store.read { this[Account.POOL] } ?: return Reply.No(0, "no recovery key")
        val keys = StorageKeys(pool)
        val login = when (val reply = service.ask("GET", "/v1/storage/auth")) {
            is Reply.Ok -> JSON.decodeFromString(Login.serializer(), reply.value.text).let { Credentials.basic(it.username, it.password) }
            is Reply.Later -> return reply
            is Reply.No -> return reply
        }
        return try {
            val known = store.read { this[VERSION] } ?: 0
            val manifest = when (val reply = manifest(login, known)) {
                is Reply.Ok -> reply.value ?: return Reply.Ok(Unit)
                is Reply.Later -> return reply
                is Reply.No -> return reply
            }
            val record = ManifestRecord.ADAPTER.decode(Gcm.decrypt(keys.manifest(manifest.version), manifest.value_.toByteArray()))
            val wanted = record.identifiers.filter { it.type in WANTED }.map { it.raw }
            val records = ArrayList<StorageRecord>()
            for (part in wanted.chunked(AT_ONCE)) when (val reply = items(login, part)) {
                is Reply.Ok -> for (item in reply.value.items) decode(keys, item.key, item.value_, record.recordIkm)?.let(records::add)
                is Reply.Later -> return reply
                is Reply.No -> return reply
            }
            store.write {
                val now = clock.now()
                for (contact in records) contact.contact?.let { adopt(contact(it)) }
                for (group in records) group.groupV2?.let(::group)?.let { adopt(it, now) }
                records.firstNotNullOfOrNull { it.account }?.let { adopt(account(it)) }
                this[VERSION] = manifest.version
            }
            Reply.Ok(Unit)
        } catch (_: GeneralSecurityException) {
            Reply.No(0, "storage cannot be opened")
        } catch (_: IOException) {
            Reply.Later()
        }
    }

    /** The manifest, or null when it is still the [known] one. */
    private suspend fun manifest(login: String, known: Long): Reply<StorageManifest?> {
        val path = if (known > 0) "/v1/storage/manifest/version/$known" else "/v1/storage/manifest"
        val response = http.call(Request.Builder().url(base + path).header("Authorization", login).build())
        if (response.code == 204) return response.use { Reply.Ok(null) }
        return response.reply { StorageManifest.ADAPTER.decode(it.body.bytes()) }
    }

    private suspend fun items(login: String, ids: List<ByteString>): Reply<StorageItems> {
        val body = ReadOperation(readKey = ids).encode().toRequestBody(PROTOBUF)
        return http.call(Request.Builder().url("$base/v1/storage/read").header("Authorization", login).put(body).build()).reply { StorageItems.ADAPTER.decode(it.body.bytes()) }
    }

    /** A record that cannot be read is left out rather than losing all the others. */
    private fun decode(keys: StorageKeys, id: ByteString, value: ByteString, secret: ByteString): StorageRecord? = try {
        StorageRecord.ADAPTER.decode(Gcm.decrypt(keys.item(id, secret), value.toByteArray()))
    } catch (_: GeneralSecurityException) {
        null
    } catch (_: IOException) {
        null
    }

    private fun name(vararg parts: String?) = parts.filter { !it.isNullOrBlank() }.joinToString(" ").ifEmpty { null }

    private fun contact(record: ContactRecord) = KnownContact(
        aci = aciOf(record.aciBinary, record.aci), pni = record.pniBinary.takeIf { it.size == 16 }?.let { aciOf(it, null) } ?: record.pni.removePrefix("PNI:").ifEmpty { null },
        number = record.e164.ifEmpty { null }, name = name(record.systemGivenName, record.systemFamilyName),
        nickname = name(record.nickname?.given, record.nickname?.family), profileName = name(record.givenName, record.familyName),
        username = record.username.ifEmpty { null }, profileKey = record.profileKey.takeIf { it.size == 32 }?.kept(),
        accepted = record.whitelisted, hidden = record.hidden, blocked = record.blocked, verified = record.identityState == ContactRecord.IdentityState.VERIFIED,
        archived = record.archived, markedUnread = record.markedUnread, mutedUntil = record.mutedUntilTimestamp, gone = record.unregisteredAtTimestamp > 0,
    )

    private fun group(record: GroupV2Record): KnownGroup? = groupRef(record.masterKey, 0)?.let {
        KnownGroup(it, record.blocked, record.archived, record.markedUnread, record.mutedUntilTimestamp)
    }

    private fun account(record: AccountRecord) = KnownAccount(
        givenName = record.givenName, familyName = record.familyName, username = record.username, profileKey = record.profileKey.takeIf { it.size == 32 }?.kept(),
        readReceipts = record.readReceipts, typing = record.typingIndicators, notesArchived = record.noteToSelfArchived, notesMarkedUnread = record.noteToSelfMarkedUnread,
        pins = record.pinnedConversations.mapNotNull { pin ->
            val group = pin.groupMasterKey
            if (group != null) groupId(group.toByteArray())?.let(KnownAccount.Pin::Group)
            else pin.contact?.let { aciOf(it.serviceIdBinary, it.serviceId) }?.let(KnownAccount.Pin::Person)
        },
    )

    companion object {
        val VERSION = Key.number("signal.storage.version")
        val PROTOBUF = "application/x-protobuf".toMediaType()
        private val JSON = Json { ignoreUnknownKeys = true }
        private const val AT_ONCE = 1000
        private val WANTED = setOf(ManifestRecord.Identifier.Type.CONTACT, ManifestRecord.Identifier.Type.GROUPV2, ManifestRecord.Identifier.Type.ACCOUNT)
        internal fun base64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)
    }
}
