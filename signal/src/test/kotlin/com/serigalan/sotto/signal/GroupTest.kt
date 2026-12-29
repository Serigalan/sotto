// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Bytes
import com.serigalan.sotto.core.FindResult
import com.serigalan.sotto.core.GroupEdit
import com.serigalan.sotto.core.GroupLinkResult
import com.serigalan.sotto.core.GroupRef
import com.serigalan.sotto.core.GroupResult
import com.serigalan.sotto.core.KnownGroup
import com.serigalan.sotto.core.Wanted
import com.serigalan.sotto.core.adopt
import com.serigalan.sotto.model.Event
import com.serigalan.sotto.model.GroupNews
import com.serigalan.sotto.model.MessageState
import com.serigalan.sotto.model.Role
import com.serigalan.sotto.model.Standing
import com.serigalan.sotto.store.Grp
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Groups among several phones, over a server that checks who may do what. */
@OptIn(ExperimentalCoroutinesApi::class)
class GroupTest {
    private fun TestScope.server() = FakeSignal { TestPhone.START + currentTime }

    /** Groups go over a real connection, which takes real time. */
    private suspend fun TestScope.until(what: String, done: suspend () -> Boolean) {
        // Long enough for a slow machine; usually it takes a moment.
        repeat(6_000) {
            runCurrent()
            if (done()) return
            Thread.sleep(5)
        }
        throw AssertionError("did not happen: $what")
    }

    private suspend fun TestPhone.group(title: String): Grp? = store.read { chatQueries.overview().executeAsList().mapNotNull { it.grp }.map { grpQueries.byId(it).executeAsOne() }.find { it.title == title } }
    private suspend fun TestPhone.person(of: TestPhone): Long = store.read { personQueries.byAci(of.aci).executeAsOne().id }
    private suspend fun TestPhone.role(group: String, of: TestPhone): Role? = store.read { personQueries.byAci(of.aci).executeAsOneOrNull()?.let { grpQueries.roleOf(group, it.id).executeAsOneOrNull() } }
    private suspend fun TestPhone.news(group: String): List<GroupNews> = store.read { chatQueries.byGroup(group).executeAsOne().id }.let { chat -> messages(chat).mapNotNull { (it.details.event as? Event.Group)?.what } }

    private class Three(val ada: TestPhone, val ben: TestPhone, val cem: TestPhone, val id: String, val chat: Long)

    /** Ada makes a group with Ben and Cem. */
    private suspend fun TestScope.three(server: FakeSignal): Three {
        val (ada, ben, cem) = List(3) { TestPhone.account(this, server) }
        for (one in listOf(ada, ben, cem)) for (other in listOf(ada, ben, cem)) if (one !== other) one.chat(other)
        val chat = ada.groups.create("Lesekreis", listOf(ada.person(ben), ada.person(cem)))
        assertNotNull(chat)
        for (phone in listOf(ben, cem)) until("the group arrives") { phone.group("Lesekreis")?.standing == Standing.MEMBER }
        return Three(ada, ben, cem, ada.group("Lesekreis")!!.id, chat!!)
    }

    @Test fun aGroupIsMadeAndWrittenIn() = runTest {
        val server = server()
        val three = three(server)
        with(three) {
            assertEquals(listOf(Role.ADMIN, Role.MEMBER, Role.MEMBER), listOf(ada, ben, cem).map { ben.role(id, it) })
            assertTrue(GroupNews.CREATED in ada.news(id))
            ada.engine.chatting.write(chat, "Hallo zusammen")
            val there = ben.store.read { chatQueries.byGroup(id).executeAsOne().id }
            until("the message arrives") { ben.texts(there) == listOf("Hallo zusammen") }
        }
    }

    @Test fun aMessageToAGroupIsSentOnce() = runTest {
        val server = server()
        with(three(server)) {
            server.crowds = true
            val dora = TestPhone.account(this@runTest, server)
            for (one in listOf(ada, ben, cem)) { dora.chat(one); one.chat(dora) }
            val chat = dora.groups.create("Chor", listOf(dora.person(ben), dora.person(cem)))!!
            until("the group arrives") { listOf(ben, cem).all { it.group("Chor")?.standing == Standing.MEMBER } }
            // The news of the group itself went to all at once already, after each had got the key.
            assertEquals(1, server.crowded)
            val before = server.sealed
            val first = dora.engine.chatting.write(chat, "Probe um acht")
            val id = dora.group("Chor")!!.id
            suspend fun there(phone: TestPhone) = phone.texts(phone.store.read { chatQueries.byGroup(id).executeAsOne().id })
            until("it arrives") { listOf(ben, cem).all { there(it) == listOf("Probe um acht") } }
            until("it is told") { dora.state(first) == MessageState.DELIVERED }
            assertEquals(2, server.crowded)
            assertEquals("nothing but the two receipts went to anyone alone", before + 2, server.sealed)
            dora.engine.chatting.write(chat, "Bringt Noten mit")
            until("the second arrives") { listOf(ben, cem).all { there(it).size == 2 } }
            assertEquals(3, server.crowded)

            // Cem takes a new phone: the server says so, and he gets the key there.
            val new = TestPhone.again(this@runTest, server, cem)
            new.chat(dora)
            dora.engine.chatting.write(chat, "Bis gleich")
            until("the new phone has it") { new.store.read { chatQueries.overview().executeAsList() }.any { it.grp != null } }
            until("and can read it") { new.store.read { chatQueries.overview().executeAsList().firstNotNullOfOrNull { it.grp }?.let { chatQueries.byGroup(it).executeAsOne().id } }?.let { new.texts(it) } == listOf("Bis gleich") }
        }
    }

    @Test fun adminsChangeAGroupAndTheOthersHearOfIt() = runTest {
        with(three(server())) {
            assertEquals(GroupResult.DONE, ada.groups.edit(id, GroupEdit.Rename("Buchclub")))
            until("the new name arrives") { ben.group("Buchclub") != null && cem.group("Buchclub") != null }
            assertTrue(GroupNews.NAMED in ben.news(id))
            // Only admins may let others be admins.
            assertEquals(GroupResult.NOT_ALLOWED, ben.groups.edit(id, GroupEdit.SetAdmin(ben.person(cem), true)))
            assertEquals(GroupResult.DONE, ada.groups.edit(id, GroupEdit.SetAdmin(ada.person(ben), true)))
            until("Ben is an admin") { ben.group("Buchclub")?.standing == Standing.ADMIN }
            ada.groups.edit(id, GroupEdit.OnlyAdminsWrite(true))
            ada.groups.edit(id, GroupEdit.Timer(3600))
            until("the rules arrive") { cem.group("Buchclub")?.only_admins_write == true && cem.store.read { chatQueries.byGroup(id).executeAsOne().timer } == 3600L }
        }
    }

    @Test fun whoeverIsRemovedLearnsOfItAndCannotComeBackByTheLink() = runTest {
        with(three(server())) {
            assertEquals(GroupResult.DONE, ada.groups.edit(id, GroupEdit.Link(open = true, asks = false)))
            val link = ada.groups.link(id)!!
            assertEquals(GroupResult.DONE, ada.groups.edit(id, GroupEdit.Remove(ada.person(cem))))
            until("Cem is out") { cem.group("Lesekreis")?.standing == Standing.GONE }
            until("Ben sees it") { ben.role(id, cem) == null }
            assertTrue(GroupNews.REMOVED in ben.news(id))
            assertEquals(GroupLinkResult.Not.BANNED, cem.groups.look(link))
            // Unless an admin wants them back.
            assertEquals(GroupResult.DONE, ada.groups.edit(id, GroupEdit.Add(listOf(ada.person(cem)))))
            until("Cem is back") { cem.group("Lesekreis")?.standing == Standing.MEMBER }
        }
    }

    @Test fun aLinkLeadsIntoTheGroup() = runTest {
        val server = server()
        with(three(server)) {
            val dora = TestPhone.account(this@runTest, server)
            assertNull(ada.groups.link(id))
            ada.groups.edit(id, GroupEdit.Link(open = true, asks = true))
            val link = ada.groups.link(id)!!
            val preview = (dora.groups.look(link) as GroupLinkResult.Found).preview
            assertEquals(listOf("Lesekreis", 3, true, false), listOf(preview.title, preview.members, preview.asks, preview.waiting))
            assertTrue(dora.groups.join(link) is GroupLinkResult.Joined)
            assertEquals(Standing.ASKING, dora.group("Lesekreis")?.standing)
            assertTrue((dora.groups.look(link) as GroupLinkResult.Found).preview.waiting)

            // Ada sees the request and lets Dora in.
            ada.store.write { grpQueries.forget(id) }
            ada.engine.chatting.readGroup(id)
            until("the request is seen") { ada.role(id, dora) == Role.ASKING }
            assertEquals(GroupResult.DONE, ada.groups.edit(id, GroupEdit.Approve(ada.person(dora))))
            until("Dora is in") { dora.group("Lesekreis")?.standing == Standing.MEMBER }

            // An old link leads nowhere once there is a new one.
            ada.groups.edit(id, GroupEdit.NewLink)
            assertEquals(GroupLinkResult.Not.NOT_ACTIVE, TestPhone.account(this@runTest, server).groups.look(link))
            assertEquals(GroupLinkResult.Not.NO_LINK, dora.groups.look("https://signal.group/#abc"))
        }
    }

    @Test fun whoeverIsAddedSeesTheGroupAtOnceAndIsTold() = runTest {
        val server = server()
        with(three(server)) {
            suspend fun TestPhone.byWhom() = messages(store.read { chatQueries.byGroup(this@with.id).executeAsOne().id }).map { it.details.event as Event.Group }.map { it.what to it.by }
            assertEquals(listOf(GroupNews.ADDED to ben.person(ada)), ben.byWhom())
            assertEquals(1L, ben.store.read { chatQueries.overview().executeAsList().first { it.grp == id }.unread })
            assertEquals(1, ben.told.count { it == "arrived" })

            // Dora's phone has no connection for a while, in which she is added and the group gets another name.
            val dora = TestPhone.account(this@runTest, server)
            ada.chat(dora)
            dora.chat(ada)
            val phone = dora.account.devices.getValue(1).apply { away = true }
            assertEquals(GroupResult.DONE, ada.groups.edit(id, GroupEdit.Add(listOf(ada.person(dora)))))
            assertEquals(GroupResult.DONE, ada.groups.edit(id, GroupEdit.Rename("Buchclub")))
            until("the others hear of it") { ben.group("Buchclub") != null }
            // Her account tells of the group before the message does; so far it could be one she has been in for years.
            val key = Bytes(ada.store.read { grpQueries.byId(id).executeAsOne().master_key })
            dora.store.write { adopt(KnownGroup(GroupRef(id, key, 0), blocked = false, archived = false, markedUnread = false, mutedUntil = 0), 1) }
            dora.engine.jobs.nudge()
            until("the group is read") { dora.store.read { grpQueries.byId(id).executeAsOne().standing } == Standing.MEMBER }
            assertNull(dora.group("Buchclub"))
            phone.comeBack()
            until("Dora sees it") { dora.group("Buchclub") != null }
            assertEquals(GroupNews.ADDED to dora.person(ada), dora.byWhom().first())
            until("and is told once") { dora.told.count { it == "arrived" } == 1 }

            // Whoever left and is added again sees that as well, also when others changed something meanwhile.
            assertEquals(GroupResult.DONE, cem.groups.edit(id, GroupEdit.Leave()))
            until("Cem is out") { ada.role(id, cem) == null }
            assertEquals(GroupResult.DONE, ada.groups.edit(id, GroupEdit.Rename("Lesekreis")))
            val before = cem.told.count { it == "arrived" }
            assertEquals(GroupResult.DONE, ada.groups.edit(id, GroupEdit.Add(listOf(ada.person(cem)))))
            until("Cem is in again") { cem.group("Lesekreis")?.standing == Standing.MEMBER }
            assertEquals(GroupNews.ADDED to cem.person(ada), cem.byWhom().last())
            assertEquals(before + 1, cem.told.count { it == "arrived" })
        }
    }

    @Test fun whoeverIsNotKnownIsInvited() = runTest {
        val server = server()
        with(three(server)) {
            val emil = TestPhone.account(this@runTest, server)
            ada.chat(emil, knowsKey = false)
            assertEquals(GroupResult.DONE, ada.groups.edit(id, GroupEdit.Add(listOf(ada.person(emil)))))
            assertEquals(Role.INVITED, ada.role(id, emil))
            until("the invitation arrives") { emil.group("Lesekreis")?.standing == Standing.INVITED }
            assertEquals(GroupResult.DONE, emil.groups.edit(id, GroupEdit.AcceptInvitation))
            assertEquals(Standing.MEMBER, emil.group("Lesekreis")?.standing)
            until("Ada sees it") { ada.role(id, emil) == Role.MEMBER }

            val fritz = TestPhone.account(this@runTest, server)
            ada.chat(fritz, knowsKey = false)
            ada.groups.edit(id, GroupEdit.Add(listOf(ada.person(fritz))))
            until("another invitation arrives") { fritz.group("Lesekreis")?.standing == Standing.INVITED }
            assertEquals(GroupResult.DONE, fritz.groups.edit(id, GroupEdit.Withdraw))
            until("it was declined") { ada.role(id, fritz) == null }
            assertEquals(Standing.GONE, fritz.group("Lesekreis")!!.standing)
        }
    }

    @Test fun whoeverIsOnlyKnownByNumberIsInvitedByIt() = runTest {
        val server = server()
        with(three(server)) {
            val dora = TestPhone.account(this@runTest, server, "+491515550104")
            val found = (ada.finder.find(Wanted.Number("+491515550104")) as FindResult.Found).person
            assertEquals(GroupResult.DONE, ada.groups.edit(id, GroupEdit.Add(listOf(found))))
            assertEquals(Role.INVITED, ada.store.read { grpQueries.roleOf(id, found).executeAsOne() })
            until("the invitation arrives") { dora.group("Lesekreis")?.standing == Standing.INVITED }
            assertEquals(GroupResult.DONE, dora.groups.edit(id, GroupEdit.AcceptInvitation))
            assertEquals(Standing.MEMBER, dora.group("Lesekreis")!!.standing)
            until("the others see who it is") { listOf(ada, ben, cem).all { it.role(id, dora) == Role.MEMBER } }
        }
    }

    @Test fun twoChangesAtOnceBothHold() = runTest {
        val server = server()
        with(three(server)) {
            assertEquals(GroupResult.DONE, ada.groups.edit(id, GroupEdit.Describe("Mittwochs um acht")))
            assertEquals(GroupResult.DONE, ben.groups.edit(id, GroupEdit.Rename("Mittwochskreis")))
            until("both hold") { cem.group("Mittwochskreis")?.about == "Mittwochs um acht" }
        }
    }

    @Test fun leavingNamesTheNextAdmin() = runTest {
        with(three(server())) {
            assertEquals(GroupResult.DONE, ada.groups.edit(id, GroupEdit.Leave(ada.person(ben))))
            assertEquals(Standing.GONE, ada.group("Lesekreis")?.standing)
            assertEquals(GroupNews.LEFT, ada.news(id).last())
            until("Ben follows") { ben.group("Lesekreis")?.standing == Standing.ADMIN && ben.role(id, ada) == null }
        }
    }
}
