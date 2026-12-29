// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.Choice
import com.serigalan.sotto.core.GroupMember
import com.serigalan.sotto.core.GroupState
import com.serigalan.sotto.core.Told
import com.serigalan.sotto.core.adopt
import com.serigalan.sotto.core.chatOf
import com.serigalan.sotto.core.get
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
import okhttp3.OkHttpClient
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
import org.whispersystems.signalservice.internal.storage.protos.CallLinkRecord
import org.whispersystems.signalservice.internal.storage.protos.ContactRecord
import org.whispersystems.signalservice.internal.storage.protos.GroupV2Record
import org.whispersystems.signalservice.internal.storage.protos.StorageRecord

/** What an account keeps on the server, encrypted there and readable here. */
@OptIn(ExperimentalCoroutinesApi::class)
class StorageTest {
    private val pool = AccountEntropyPool.generate()
    private val masterKey = ByteArray(32) { 8 }
    private fun TestScope.server() = FakeSignal { TestPhone.START + currentTime }

    private fun TestPhone.storage(server: FakeStorage): AccountStorage {
        val service = object : Service by service {
            override suspend fun ask(method: String, path: String, json: String?, asOurselves: Boolean, headers: Map<String, String>, timeout: Int): Reply<Raw> =
                Reply.Ok(Raw(200, """{"username":"u","password":"p"}""".encodeToByteArray(), emptyMap()))
        }
        return AccountStorage(service, Http("test", OkHttpClient()), store, clock, server.address)
    }

    private val ben = FakeSignal.aci()
    private fun things() = arrayOf(
        StorageRecord(contact = ContactRecord(aci = ben, e164 = "+491510000001", systemGivenName = "Ben", systemFamilyName = "Bauer", whitelisted = true, profileKey = ByteArray(32) { 2 }.toByteString(), note = "kennt sich aus")),
        StorageRecord(contact = ContactRecord(aci = FakeSignal.aci(), givenName = "Eve", blocked = true)),
        StorageRecord(groupV2 = GroupV2Record(masterKey = masterKey.toByteString(), archived = true)),
        StorageRecord(
            account = AccountRecord(
                givenName = "Ada", familyName = "Lovelace", readReceipts = true, typingIndicators = false,
                pinnedConversations = listOf(
                    AccountRecord.PinnedConversation(contact = AccountRecord.PinnedConversation.Contact(serviceId = ben)),
                    AccountRecord.PinnedConversation(releaseNotes = AccountRecord.PinnedConversation.ReleaseNotes()),
                ),
            ),
        ),
        StorageRecord(callLink = CallLinkRecord(rootKey = ByteArray(16).toByteString())),
    )

    private fun check(secret: ByteString) = runTest {
        val phone = TestPhone.account(this, server())
        val server = FakeStorage(pool, secret).apply { put(*things()) }
        phone.store.write { this[Account.POOL] = pool }
        val storage = phone.storage(server)
        assertTrue(storage.read() is Reply.Ok)
        // Asked again, the server says that nothing is new.
        assertTrue(storage.read() is Reply.Ok)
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

    @Test fun whatIsArrangedHereReachesTheOtherDevices() = runTest {
        val signal = server()
        val phone = TestPhone.account(this, signal)
        val tablet = TestPhone.device(this, signal, phone, 2)
        val server = FakeStorage(pool).apply { put(*things()) }
        for (device in listOf(phone, tablet)) {
            device.store.write { this[Account.POOL] = pool }
            assertTrue(device.storage(server).read() is Reply.Ok)
        }
        val withBen = phone.store.read { chatQueries.byPerson(personQueries.byAci(ben).executeAsOne().id).executeAsOne().id }
        val group = phone.store.read { chatQueries.byGroup(groupId(masterKey)).executeAsOne().id }
        phone.engine.chatting.pin(withBen, false)
        phone.engine.chatting.pin(group, true)
        phone.engine.chatting.markUnread(withBen, true)
        phone.engine.chatting.setMuted(withBen, 99)
        phone.engine.chatting.setForAccount(Choice.READ_RECEIPTS, false)

        // The tablet writes something else first; the phone then looks again before it writes.
        val before = server.records().size
        server.meanwhile = { server.put(*server.records().map { r -> r.contact?.takeIf { it.aci == ben }?.let { StorageRecord(contact = it.copy(systemFamilyName = "Berger")) } ?: r }.toTypedArray()) }
        assertTrue(phone.storage(server).write() is Reply.Ok)
        assertEquals(1, server.writes)
        assertEquals(before, server.records().size)
        assertEquals(before, server.identifiers().size)
        // Nothing left to say.
        assertTrue(phone.storage(server).write() is Reply.Ok)
        assertEquals(1, server.writes)

        val contact = server.records().firstNotNullOf { r -> r.contact?.takeIf { it.aci == ben } }
        assertEquals("what we do not know stays", "kennt sich aus", contact.note)
        assertEquals(listOf(true, 99L, "Berger"), listOf(contact.markedUnread, contact.mutedUntilTimestamp, contact.systemFamilyName))
        val account = server.records().firstNotNullOf { it.account }
        assertFalse(account.readReceipts)
        assertEquals("a pin we cannot show stays too", 2, account.pinnedConversations.size)

        assertTrue(tablet.storage(server).read() is Reply.Ok)
        tablet.store.read {
            assertEquals("Ben Berger", personQueries.nameOf(personQueries.byAci(ben).executeAsOne().id).executeAsOne())
            val chat = chatQueries.byPerson(personQueries.byAci(ben).executeAsOne().id).executeAsOne()
            assertEquals(listOf(null, true, 99L), listOf(chat.pinned, chat.marked_unread, chat.muted_until))
            chatQueries.byGroup(groupId(masterKey)).executeAsOne().let { assertEquals(1L to false, it.pinned to it.archived) }
            assertEquals(false, this[Choice.READ_RECEIPTS])
        }
    }

    @Test fun readingDoesNotUndoWhatIsNotWrittenYet() = runTest {
        val phone = TestPhone.account(this, server())
        val server = FakeStorage(pool).apply { put(*things()) }
        phone.store.write { this[Account.POOL] = pool }
        phone.storage(server).read()
        val withBen = phone.store.read { chatQueries.byPerson(personQueries.byAci(ben).executeAsOne().id).executeAsOne().id }
        phone.engine.chatting.archive(withBen, true)
        server.put(*server.records().toTypedArray())
        phone.storage(server).read()
        assertTrue(phone.store.read { chatQueries.byId(withBen).executeAsOne().archived })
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
            adopt(ref.id, state(2, "Buchclub", phone.aci to Role.MEMBER, ben to Role.ADMIN, cem to Role.MEMBER), Told(by, 2), 20)
            val news = messageQueries.newest(chat, 10).executeAsList().reversed().map { it.details.event as Event.Group }
            assertEquals(listOf(GroupNews.NAMED, GroupNews.ADDED), news.map { it.what })
            assertEquals("Buchclub", news[0].text)
            assertEquals(listOf(person(cem)), news[1].people)
            // An older state changes nothing any more.
            adopt(ref.id, state(1, "Lesekreis", phone.aci to Role.MEMBER), null, 30)
            assertEquals("Buchclub", grpQueries.byId(ref.id).executeAsOne().title)
            adopt(ref.id, state(3, "Buchclub", ben to Role.ADMIN, cem to Role.MEMBER), Told(by, 3), 40)
            assertEquals(Standing.GONE, grpQueries.byId(ref.id).executeAsOne().standing)
            assertFalse(chatQueries.byGroup(ref.id).executeAsOne().active_at == 0L)
        }
    }
}
