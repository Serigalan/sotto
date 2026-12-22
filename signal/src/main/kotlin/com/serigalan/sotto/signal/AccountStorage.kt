// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.Bytes
import com.serigalan.sotto.core.Clock
import com.serigalan.sotto.core.Key
import com.serigalan.sotto.core.KnownLink
import com.serigalan.sotto.core.News
import com.serigalan.sotto.core.ReadAgain
import com.serigalan.sotto.core.Shared
import com.serigalan.sotto.core.Work
import com.serigalan.sotto.core.adopt
import com.serigalan.sotto.core.get
import com.serigalan.sotto.core.set
import com.serigalan.sotto.core.todo
import com.serigalan.sotto.store.SottoDb
import com.serigalan.sotto.store.Store
import com.serigalan.sotto.store.Unsaved
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.SecureRandom
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.whispersystems.signalservice.internal.storage.protos.ContactRecord
import org.whispersystems.signalservice.internal.storage.protos.GroupV2Record
import org.whispersystems.signalservice.internal.storage.protos.ManifestRecord
import org.whispersystems.signalservice.internal.storage.protos.ReadOperation
import org.whispersystems.signalservice.internal.storage.protos.StorageItem
import org.whispersystems.signalservice.internal.storage.protos.StorageItems
import org.whispersystems.signalservice.internal.storage.protos.StorageManifest
import org.whispersystems.signalservice.internal.storage.protos.StorageRecord
import org.whispersystems.signalservice.internal.storage.protos.WriteOperation

/** Contacts, groups, pins and settings, which an account keeps encrypted on the server for all its devices. */
internal class AccountStorage(private val service: Service, private val http: Http, private val store: Store, private val clock: Clock, private val base: String = Servers.STORAGE) {

    @Serializable
    private class Login(val username: String, val password: String)

    /** Everything that stands there; [records] hold what this app understands of it, each under the name it has there. */
    private class All(val manifest: ManifestRecord, val records: Map<ManifestRecord.Identifier, StorageRecord>)

    /** Reads what changed since the last time and takes it over. */
    suspend fun read(): Reply<Unit> = guarded { keys, login ->
        val all = load(keys, login, store.read { this[VERSION] } ?: 0).or { return it } ?: return Reply.Ok(Unit)
        take(all)
        Reply.Ok(Unit)
    }

    /** Writes what was changed here. The latest is read first, and if someone else writes in between, all of it is done again. */
    suspend fun write(): Reply<Unit> = guarded { keys, login ->
        repeat(TRIES) {
            val changes = store.read { unsavedQueries.all().executeAsList() }
            if (changes.isEmpty()) return Reply.Ok(Unit)
            val all = load(keys, login, 0).or { return it } ?: return Reply.Later()
            take(all)
            val new = store.write { changed(all, changes.map { it.what }) }
            if (new.isEmpty()) {
                // It says the same there already.
                store.write { saved(changes, all.manifest.version) }
                return Reply.Ok(Unit)
            }
            val old = new.mapNotNull { it.old }
            val manifest = all.manifest.copy(
                version = all.manifest.version + 1, sourceDevice = store.read { this[Account.DEVICE] ?: 0 }.toInt(),
                identifiers = all.manifest.identifiers.filter { it !in old } + new.map { it.name },
            )
            val operation = WriteOperation(
                manifest = StorageManifest(manifest.version, Gcm.encrypt(keys.manifest(manifest.version), manifest.encode()).toByteString()),
                insertItem = new.map { StorageItem(it.name.raw, Gcm.encrypt(keys.item(it.name.raw, manifest.recordIkm), it.record.encode()).toByteString()) },
                deleteKey = old.map { it.raw },
            )
            val request = Request.Builder().url("$base/v1/storage?sendRemoteManifestOnConflict=false").header("Authorization", login).put(operation.encode().toRequestBody(PROTOBUF)).build()
            when (val reply = http.call(request).reply { }) {
                is Reply.Ok -> {
                    store.write {
                        saved(changes, manifest.version)
                        todo(Work.Tell(News.Changed(ReadAgain.What.STORAGE)), clock.now())
                    }
                    return reply
                }
                is Reply.Later -> return reply
                is Reply.No -> if (reply.status != CONFLICT) return reply
            }
        }
        Reply.Later()
    }

    private fun SottoDb.saved(changes: List<Unsaved>, version: Long) {
        for (change in changes) unsavedQueries.saved(change.what, change.count)
        this[VERSION] = version
    }

    private suspend inline fun guarded(block: (StorageKeys, String) -> Reply<Unit>): Reply<Unit> {
        val pool = store.read { this[Account.POOL] } ?: return Reply.No(0, "no recovery key")
        val login = service.ask("GET", "/v1/storage/auth").or { return it }.let { JSON.decodeFromString(Login.serializer(), it.text) }
        return try {
            block(StorageKeys(pool), Credentials.basic(login.username, login.password))
        } catch (_: GeneralSecurityException) {
            Reply.No(0, "storage cannot be opened")
        } catch (_: IOException) {
            Reply.Later()
        }
    }

    /** Null when it is still the [known] version. */
    private suspend fun load(keys: StorageKeys, login: String, known: Long): Reply<All?> {
        val path = if (known > 0) "/v1/storage/manifest/version/$known" else "/v1/storage/manifest"
        val response = http.call(Request.Builder().url(base + path).header("Authorization", login).build())
        if (response.code == 204) return response.use { Reply.Ok(null) }
        val encrypted = response.reply { StorageManifest.ADAPTER.decode(it.body.bytes()) }.or { return it }
        val manifest = ManifestRecord.ADAPTER.decode(Gcm.decrypt(keys.manifest(encrypted.version), encrypted.value_.toByteArray()))
        val wanted = manifest.identifiers.filter { it.type in WANTED }.associateBy { it.raw }
        val records = LinkedHashMap<ManifestRecord.Identifier, StorageRecord>()
        for (part in wanted.keys.chunked(AT_ONCE)) {
            val body = ReadOperation(readKey = part).encode().toRequestBody(PROTOBUF)
            val request = Request.Builder().url("$base/v1/storage/read").header("Authorization", login).put(body).build()
            val items = http.call(request).reply { StorageItems.ADAPTER.decode(it.body.bytes()) }.or { return it }
            for (item in items.items) decode(keys, item.key, item.value_, manifest.recordIkm)?.let { records[wanted[item.key] ?: return@let] = it }
        }
        return Reply.Ok(All(manifest, records))
    }

    private suspend fun take(all: All) = store.write {
        val now = clock.now()
        for (record in all.records.values) record.contact?.let { adopt(StorageRecords.contact(it)) }
        for (record in all.records.values) record.groupV2?.let(StorageRecords::group)?.let { adopt(it, now) }
        for (record in all.records.values) record.callLink?.takeIf { it.rootKey.size > 0 }?.let { adopt(KnownLink(it.rootKey.kept(), it.adminPasskey.takeIf { key -> key.size > 0 }?.kept(), it.deletedAtTimestampMs), now) }
        all.records.values.firstNotNullOfOrNull { it.account }?.let {
            adopt(StorageRecords.account(it))
            this[RECORD] = Bytes(it.encode())
        }
        this[VERSION] = all.manifest.version
    }

    /** A record to be written; every version of one has a name of its own, and [old] is the one it replaces. */
    private class New(type: ManifestRecord.Identifier.Type, val record: StorageRecord, val old: ManifestRecord.Identifier?) {
        val name = ManifestRecord.Identifier(ByteArray(16).also(SecureRandom()::nextBytes).toByteString(), type)
    }

    /** The records that look different after what was changed here, and those of people and groups that had none. */
    private fun SottoDb.changed(all: All, changes: List<String>): List<New> = with(StorageRecords) {
        val left = changes.toMutableSet()
        buildList {
            for ((name, record) in all.records) {
                val contact = record.contact
                val group = record.groupV2
                val account = record.account
                val link = record.callLink
                val new = when {
                    contact != null -> rowOf(contact)?.takeIf { left.remove(Shared.person(it.id)) }?.let { StorageRecord(contact = changed(contact, it.id)) }
                    group != null -> groupId(group.masterKey.toByteArray())?.takeIf { left.remove(Shared.group(it)) }?.let { StorageRecord(groupV2 = changed(group, it)) }
                    account != null && left.remove(Shared.ACCOUNT) -> StorageRecord(account = changed(account))
                    link != null -> callLinkQueries.linkByKey(link.rootKey.base64()).executeAsOneOrNull()?.takeIf { left.remove(Shared.link(it.key)) }?.let { StorageRecord(callLink = changed(it)) }
                    else -> null
                }
                if (new != null && new != record) add(New(name.type, new, name))
            }
            for (what in left) {
                val person = Shared.personIn(what)?.let { personQueries.byId(it).executeAsOneOrNull() }?.takeIf { it.aci != null || it.pni != null }
                val group = Shared.groupIn(what)?.let { grpQueries.byId(it).executeAsOneOrNull() }
                if (person != null) add(New(ManifestRecord.Identifier.Type.CONTACT, StorageRecord(contact = changed(ContactRecord(), person.id)), null))
                val link = Shared.linkIn(what)?.let { callLinkQueries.linkByKey(it).executeAsOneOrNull() }
                if (link != null) add(New(ManifestRecord.Identifier.Type.CALL_LINK, StorageRecord(callLink = changed(link)), null))
                if (group != null) add(New(ManifestRecord.Identifier.Type.GROUPV2, StorageRecord(groupV2 = changed(GroupV2Record(masterKey = group.master_key.toByteString()), group.id)), null))
            }
        }
    }

    /** A record that cannot be read is left out rather than losing all the others. */
    private fun decode(keys: StorageKeys, id: ByteString, value: ByteString, secret: ByteString): StorageRecord? = try {
        StorageRecord.ADAPTER.decode(Gcm.decrypt(keys.item(id, secret), value.toByteArray()))
    } catch (_: GeneralSecurityException) {
        null
    } catch (_: IOException) {
        null
    }

    companion object {
        val VERSION = Key.number("signal.storage.version")

        /** What the account last said about itself, with all that only other apps have a use for; a backup is to hold it as well. */
        val RECORD = Key.bytes("signal.storage.account")
        val PROTOBUF = "application/x-protobuf".toMediaType()
        private val JSON = Json { ignoreUnknownKeys = true }
        private const val AT_ONCE = 1000
        private const val TRIES = 4
        private const val CONFLICT = 409
        private val WANTED = setOf(ManifestRecord.Identifier.Type.CONTACT, ManifestRecord.Identifier.Type.GROUPV2, ManifestRecord.Identifier.Type.ACCOUNT, ManifestRecord.Identifier.Type.CALL_LINK)
    }
}
