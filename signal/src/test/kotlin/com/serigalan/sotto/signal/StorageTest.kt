// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.GroupMember
import com.serigalan.sotto.core.GroupState
import com.serigalan.sotto.core.adopt
import com.serigalan.sotto.core.chatOf
import com.serigalan.sotto.core.person
import com.serigalan.sotto.core.set
import com.serigalan.sotto.model.Event
import com.serigalan.sotto.model.GroupNews
import com.serigalan.sotto.model.Role
import com.serigalan.sotto.model.Standing
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okio.Buffer
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.signal.libsignal.messagebackup.AccountEntropyPool
import org.signal.libsignal.protocol.ServiceId
import org.signal.libsignal.zkgroup.groups.ClientZkGroupCipher
import org.signal.libsignal.zkgroup.groups.GroupMasterKey
import org.signal.libsignal.zkgroup.groups.GroupSecretParams
import org.signal.storageservice.storage.protos.groups.AccessControl
import org.signal.storageservice.storage.protos.groups.Group
import org.signal.storageservice.storage.protos.groups.GroupAttributeBlob
import org.signal.storageservice.storage.protos.groups.Member
import org.whispersystems.signalservice.internal.storage.protos.AccountRecord
import org.whispersystems.signalservice.internal.storage.protos.ContactRecord
import org.whispersystems.signalservice.internal.storage.protos.GroupV2Record
import org.whispersystems.signalservice.internal.storage.protos.ManifestRecord
import org.whispersystems.signalservice.internal.storage.protos.ReadOperation
import org.whispersystems.signalservice.internal.storage.protos.StorageItem
import org.whispersystems.signalservice.internal.storage.protos.StorageItems
import org.whispersystems.signalservice.internal.storage.protos.StorageManifest
import org.whispersystems.signalservice.internal.storage.protos.StorageRecord

/** What an account keeps on the server, encrypted there and readable here. */
@OptIn(ExperimentalCoroutinesApi::class)
class StorageTest {
    private val pool = AccountEntropyPool.generate()
    private val masterKey = ByteArray(32) { 8 }
    private fun TestScope.server() = FakeSignal { TestPhone.START + currentTime }

    /** A storage server with one version of everything. */
    private fun storage(version: Long, secret: ByteString, vararg records: Pair<ManifestRecord.Identifier.Type, StorageRecord>): Dispatcher {
        val keys = StorageKeys(pool)
        val ids = records.map { ByteArray(16).also(kotlin.random.Random::nextBytes).toByteString() }
        val items = records.mapIndexed { i, (_, record) -> StorageItem(ids[i], Gcm.encrypt(keys.item(ids[i], secret), record.encode()).toByteString()) }
        val manifest = ManifestRecord(version = version, identifiers = records.mapIndexed { i, (type, _) -> ManifestRecord.Identifier(ids[i], type) }, recordIkm = secret)
        return object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = when (request.url.encodedPath) {
                    "/v1/storage/manifest" -> StorageManifest(version, Gcm.encrypt(keys.manifest(version), manifest.encode()).toByteString()).encode()
                    "/v1/storage/manifest/version/$version" -> return MockResponse(code = 204)
                    "/v1/storage/read" -> ReadOperation.ADAPTER.decode(request.body!!).readKey.let { asked -> StorageItems(items.filter { it.key in asked }).encode() }
                    else -> return MockResponse(code = 404)
                }
                return MockResponse.Builder().body(Buffer().write(body)).build()
            }
        }
    }

    private fun check(secret: ByteString) = runTest {
        val phone = TestPhone.account(this, server())
        val ben = FakeSignal.aci()
        val web = MockWebServer()
        web.dispatcher = storage(
            5, secret,
            ManifestRecord.Identifier.Type.CONTACT to StorageRecord(
                contact = ContactRecord(aci = ben, e164 = "+491510000001", systemGivenName = "Ben", systemFamilyName = "Bauer", whitelisted = true, profileKey = ByteArray(32) { 2 }.toByteString()),
            ),
            ManifestRecord.Identifier.Type.CONTACT to StorageRecord(contact = ContactRecord(aci = FakeSignal.aci(), givenName = "Eve", blocked = true)),
            ManifestRecord.Identifier.Type.GROUPV2 to StorageRecord(groupV2 = GroupV2Record(masterKey = masterKey.toByteString(), archived = true)),
            ManifestRecord.Identifier.Type.ACCOUNT to StorageRecord(
                account = AccountRecord(
                    givenName = "Ada", familyName = "Lovelace", readReceipts = true, typingIndicators = false,
                    pinnedConversations = listOf(AccountRecord.PinnedConversation(contact = AccountRecord.PinnedConversation.Contact(serviceId = ben))),
                ),
            ),
        )
        web.start()
        phone.store.write { this[Account.POOL] = pool }
        val service = object : Service by phone.service {
            override suspend fun ask(method: String, path: String, json: String?, asOurselves: Boolean, headers: Map<String, String>, timeout: Int): Reply<Raw> =
                Reply.Ok(Raw(200, """{"username":"u","password":"p"}""".encodeToByteArray(), emptyMap()))
        }
        val reader = AccountStorage(service, Http("test", OkHttpClient()), phone.store, phone.clock, web.url("/").toString().removeSuffix("/"))
        assertTrue(reader.read() is Reply.Ok)
        // Asked again, the server says that nothing is new.
        assertTrue(reader.read() is Reply.Ok)
        web.close()
        phone.store.read {
            val person = personQueries.byAci(ben).executeAsOne()
            assertEquals("Ben Bauer", personQueries.nameOf(person.id).executeAsOne())
            assertTrue(person.known)
            assertEquals(1L, chatQueries.byPerson(person.id).executeAsOne().pinned)
            assertEquals(1, personQueries.blocked().executeAsList().size)
            assertTrue(chatQueries.byGroup(groupId(masterKey)).executeAsOne().archived)
            assertEquals(listOf("Ben Bauer"), personQueries.contacts(1).executeAsList().map { it.name })
        }
    }

    @Test fun contactsGroupsAndPinsAreTakenOver() = check(ByteArray(32) { 4 }.toByteString())
    @Test fun recordsOfOlderClientsAreReadToo() = check(ByteString.EMPTY)

    @Test fun aGroupIsDecryptedWithItsMasterKey() {
        val secret = GroupSecretParams.deriveFromMasterKey(GroupMasterKey(masterKey))
        val cipher = ClientZkGroupCipher(secret)
        fun blob(blob: GroupAttributeBlob) = cipher.encryptBlob(blob.encode()).toByteString()
        val ada = ServiceId.Aci.parseFromString(FakeSignal.aci())
        val group = Group(
            title = blob(GroupAttributeBlob(title = "Lesekreis")), description = blob(GroupAttributeBlob(descriptionText = "Mittwochs")),
            disappearingMessagesTimer = blob(GroupAttributeBlob(disappearingMessagesDuration = 86400)), version = 4,
            accessControl = AccessControl(attributes = AccessControl.AccessRequired.ADMINISTRATOR, addFromInviteLink = AccessControl.AccessRequired.ADMINISTRATOR),
            members = listOf(
                Member(userId = cipher.encrypt(ada).serialize().toByteString(), role = Member.Role.ADMINISTRATOR),
                Member(userId = ByteArray(65).toByteString()),
            ),
        )
        val state = GroupReader(secret).read(group)
        assertEquals("Lesekreis", state.title)
        assertEquals("Mittwochs", state.about)
        assertEquals(86400L, state.timer)
        assertTrue(state.adminsEdit && !state.adminsAdd && state.linkOpen && state.linkAsks)
        // The entry that makes no sense is left out.
        assertEquals(listOf(ada.toServiceIdString() to Role.ADMIN), state.members.map { it.aci to it.role })
    }

    @Test fun aChangedGroupSaysWhatIsNew() = runTest {
        val phone = TestPhone.account(this, server())
        val ben = FakeSignal.aci()
        val cem = FakeSignal.aci()
        val ref = groupRef(masterKey.toByteString(), 1)!!
        fun state(revision: Long, title: String, vararg members: Pair<String, Role>) =
            GroupState(revision, title, "", 0, false, false, false, null, false, false, members.map { GroupMember(it.first, null, it.second) })
        phone.store.write {
            val chat = chatOf(ref)
            adopt(ref.id, state(1, "Lesekreis", phone.aci to Role.MEMBER, ben to Role.ADMIN), null, 10)
            assertTrue(messageQueries.newest(chat, 10).executeAsList().isEmpty())
            val by = person(ben)
            adopt(ref.id, state(2, "Buchclub", phone.aci to Role.MEMBER, ben to Role.ADMIN, cem to Role.MEMBER), by, 20)
            val news = messageQueries.newest(chat, 10).executeAsList().reversed().map { it.details.event as Event.Group }
            assertEquals(listOf(GroupNews.NAMED, GroupNews.ADDED), news.map { it.what })
            assertEquals("Buchclub", news[0].text)
            assertEquals(listOf(person(cem)), news[1].people)
            // An older state changes nothing any more.
            adopt(ref.id, state(1, "Lesekreis", phone.aci to Role.MEMBER), null, 30)
            assertEquals("Buchclub", grpQueries.byId(ref.id).executeAsOne().title)
            adopt(ref.id, state(3, "Buchclub", ben to Role.ADMIN, cem to Role.MEMBER), by, 40)
            assertEquals(Standing.GONE, grpQueries.byId(ref.id).executeAsOne().standing)
            assertFalse(chatQueries.byGroup(ref.id).executeAsOne().active_at == 0L)
        }
    }
}
