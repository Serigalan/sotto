// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Call
import com.serigalan.sotto.core.CallEnd
import com.serigalan.sotto.core.CallStage
import com.serigalan.sotto.core.LinkResult
import com.serigalan.sotto.core.Partner
import com.serigalan.sotto.model.CallResult
import com.serigalan.sotto.model.Event
import com.serigalan.sotto.model.Standing
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Whole phones that call each other. Everything is real but the sound. */
@OptIn(ExperimentalCoroutinesApi::class)
class CallTest {
    private fun TestScope.server() = FakeSignal { TestPhone.START + currentTime }
    private val TestPhone.call: Call? get() = calling.call.value
    private suspend fun TestPhone.rowOf(other: TestPhone): Long = store.read { personQueries.byAci(other.aci).executeAsOne().id }
    private suspend fun TestPhone.calls(chat: Long): List<CallResult> = messages(chat).mapNotNull { (it.details.event as? Event.Call)?.result }

    private class Two(val ada: TestPhone, val ben: TestPhone, val toBen: Long, val toAda: Long)

    private suspend fun TestScope.two(server: FakeSignal): Two {
        val ada = TestPhone.account(this, server)
        val ben = TestPhone.account(this, server)
        val two = Two(ada, ben, ada.chat(ben), ben.chat(ada))
        // They have written before, so they know each other's keys.
        ada.engine.chatting.write(two.toBen, "Bist du da?")
        runCurrent()
        return two
    }

    @Test fun aCallIsAnsweredAndEnded() = runTest {
        with(two(server())) {
            ada.calling.call(ada.rowOf(ben))
            runCurrent()
            assertEquals(CallStage.RINGING, ada.call!!.stage)
            assertEquals(CallStage.INCOMING, ben.call!!.stage)
            assertEquals(Partner.Person(ben.rowOf(ada)), ben.call!!.partner)
            assertEquals(listOf("turn:192.0.2.1", "turn:turn.test"), ada.voices.relays!!.flatMap { it.urls })
            // Both sides bind the sound to the same two keys.
            assertEquals(ada.voices.keys!!.first, ben.voices.keys!!.second)
            assertEquals(32, ada.voices.keys!!.first.size)

            ben.calling.accept()
            runCurrent()
            assertEquals(CallStage.TALKING, ada.call!!.stage)
            assertEquals(CallStage.TALKING, ben.call!!.stage)
            assertEquals(false, ada.voices.muted)
            ada.calling.mute(true)
            runCurrent()
            assertEquals(true, ada.voices.muted)

            advanceTimeBy(65_000)
            ben.calling.hangUp()
            runCurrent()
            assertEquals(CallEnd.OVER, ada.call!!.end)
            assertEquals(CallEnd.OVER, ben.call!!.end)
            advanceTimeBy(5_000)
            assertNull(ada.call)
            assertEquals(listOf(CallResult.PLACED), ada.calls(toBen))
            assertEquals(listOf(CallResult.ANSWERED), ben.calls(toAda))
        }
    }

    @Test fun aDeclinedCallIsNotMissed() = runTest {
        with(two(server())) {
            ada.calling.call(ada.rowOf(ben))
            runCurrent()
            ben.calling.hangUp()
            runCurrent()
            assertNull(ben.call)
            assertEquals(CallEnd.DECLINED, ada.call!!.end)
            assertEquals(listOf(CallResult.DECLINED), ben.calls(toAda))
        }
    }

    @Test fun whoeverGivesUpLeavesAMissedCall() = runTest {
        with(two(server())) {
            ada.calling.call(ada.rowOf(ben))
            runCurrent()
            val before = ben.told.size
            ada.calling.hangUp()
            runCurrent()
            assertNull(ben.call)
            assertEquals(listOf(CallResult.MISSED), ben.calls(toAda))
            assertTrue("it is told like a message", ben.told.size > before)
            assertTrue(ben.store.read { messageQueries.unreadIn(toAda).executeAsList() }.size > 1)
        }
    }

    @Test fun onlyOneCallAtATime() = runTest {
        val server = server()
        with(two(server)) {
            val cem = TestPhone.account(this@runTest, server)
            val cemToBen = cem.chat(ben)
            val benToCem = ben.chat(cem)
            cem.engine.chatting.write(cemToBen, "Hallo")
            ada.calling.call(ada.rowOf(ben))
            runCurrent()
            ben.calling.accept()
            runCurrent()
            cem.calling.call(cem.rowOf(ben))
            runCurrent()
            assertEquals(CallEnd.BUSY, cem.call!!.end)
            assertEquals(listOf(CallResult.MISSED), ben.calls(benToCem))
            assertEquals(CallStage.TALKING, ben.call!!.stage)
        }
    }

    @Test fun aCallOverTheMobileNetworkComesFirst() = runTest {
        with(two(server())) {
            ben.busy = true
            ada.calling.call(ada.rowOf(ben))
            runCurrent()
            assertEquals(CallEnd.BUSY, ada.call!!.end)
            assertNull(ben.call)
            assertEquals(listOf(CallResult.MISSED), ben.calls(toAda))
        }
    }

    @Test fun strangersDoNotRing() = runTest {
        val server = server()
        val ada = TestPhone.account(this, server)
        val ben = TestPhone.account(this, server)
        ada.chat(ben)
        ada.calling.call(ada.rowOf(ben))
        runCurrent()
        assertEquals(CallEnd.NOT_ACCEPTED, ada.call!!.end)
        assertNull(ben.call)
        val chat = ben.store.read { chatQueries.byPerson(personQueries.byAci(ada.aci).executeAsOne().id).executeAsOne().id }
        assertEquals(listOf(CallResult.MISSED), ben.calls(chat))
    }

    @Test fun anotherDeviceAnswers() = runTest {
        val server = server()
        with(two(server)) {
            val tablet = TestPhone.device(this@runTest, server, ben, 2)
            val there = tablet.chat(ada)
            // Ada hears of the new device with the next message.
            ada.engine.chatting.write(toBen, "Und jetzt?")
            runCurrent()
            ada.calling.call(ada.rowOf(ben))
            runCurrent()
            assertEquals(CallStage.INCOMING, ben.call!!.stage)
            assertEquals(CallStage.INCOMING, tablet.call!!.stage)
            tablet.calling.accept()
            runCurrent()
            assertEquals(CallStage.TALKING, tablet.call!!.stage)
            assertNull("the phone stops ringing", ben.call)
            assertEquals(listOf(CallResult.ANSWERED), ben.calls(toAda))
            tablet.calling.hangUp()
            runCurrent()
            assertEquals(listOf(CallResult.PLACED), ada.calls(toBen))
            assertEquals(listOf(CallResult.ANSWERED), tablet.calls(there))
        }
    }

    @Test fun withoutAConnectionTheCallFails() = runTest {
        val server = server()
        with(two(server)) {
            server.trouble = Handed.Later()
            ada.calling.call(ada.rowOf(ben))
            runCurrent()
            assertEquals(CallEnd.FAILED, ada.call!!.end)
            server.trouble = null
            advanceTimeBy(10_000)
            ada.calling.call(ada.rowOf(ben))
            runCurrent()
            assertEquals(CallStage.RINGING, ada.call!!.stage)
        }
    }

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

    @Test fun aGroupCallRingsAndIsJoined() = runTest {
        val server = server()
        val (ada, ben, cem) = List(3) { TestPhone.account(this, server) }
        for (one in listOf(ada, ben, cem)) for (other in listOf(ada, ben, cem)) if (one !== other) one.chat(other)
        ada.groups.create("Lesekreis", listOf(ada.rowOf(ben), ada.rowOf(cem)))
        val id = ada.store.read { chatQueries.overview().executeAsList().firstNotNullOf { it.grp } }
        until("the group arrives") { listOf(ben, cem).all { it.store.read { grpQueries.byId(id).executeAsOneOrNull() }?.standing == Standing.MEMBER } }
        suspend fun TestPhone.chat() = store.read { chatQueries.byGroup(id).executeAsOne().id }

        ada.calling.join(id)
        until("Ada is in the call") { ada.call?.stage == CallStage.TALKING }
        until("the others hear it ring") { listOf(ben, cem).all { it.call?.stage == CallStage.INCOMING } }
        assertEquals(Partner.Group(id), ben.call!!.partner)
        ben.calling.accept()
        until("Ben joins") { ben.call?.stage == CallStage.TALKING && ada.call!!.speakers.size == 1 }
        assertEquals(ada.rowOf(ben), ada.call!!.speakers.single().person)
        ben.calling.mute(true)
        until("Ada sees that Ben is silent") { ada.call!!.speakers.single().muted }
        cem.calling.hangUp()
        until("it stops ringing") { cem.call == null }
        until("Cem sees that it goes on without him") { cem.calling.running.value[id]?.people?.size == 2 }

        ada.calling.hangUp()
        ben.calling.hangUp()
        until("it is over") { listOf(ada, ben, cem).all { it.calling.running.value.isEmpty() } }
        assertEquals(listOf(CallResult.PLACED), ada.calls(ada.chat()))
        assertEquals(listOf(CallResult.ANSWERED), ben.calls(ben.chat()))
        assertEquals(listOf(CallResult.DECLINED), cem.calls(cem.chat()))
    }

    @Test fun aLinkLeadsIntoACall() = runTest {
        val server = server()
        with(two(server)) {
            val links = ada.calling.links
            val key = (links.create("Sonntagsrunde", asks = true) as LinkResult.Done).key
            val url = links.urlOf(key)
            assertTrue(url.startsWith("https://signal.link/call/#key="))
            assertEquals(null, ben.calling.links.parse("https://signal.link/call/#key=nichts"))
            assertEquals(key, ben.calling.links.parse(url))

            val seen = ben.calling.links.look(key) as LinkResult.Seen
            assertEquals("Sonntagsrunde", seen.state.name)
            assertTrue(seen.state.asks)
            assertEquals(LinkResult.Not.NOT_ALLOWED, ben.calling.links.rename(key, "Montagsrunde"))

            ada.calling.joinLink(key)
            until("Ada is in the call") { ada.call?.stage == CallStage.TALKING }
            assertTrue(ada.call!!.host)
            assertEquals(1, (ben.calling.links.look(key) as LinkResult.Seen).people)
            ben.calling.links.joined(seen)
            ben.calling.joinLink(key)
            until("Ben waits") { ben.call?.stage == CallStage.WAITING }
            until("Ada is asked") { ada.call!!.asking == listOf(ada.rowOf(ben)) }
            ada.calling.admit(ada.rowOf(ben), true)
            until("Ben is let in") { ben.call?.stage == CallStage.TALKING && ada.call!!.speakers.size == 1 }
            assertTrue(ada.call!!.asking.isEmpty())
            assertEquals(false, ben.call!!.host)

            // What the phones have to tell each other goes sealed, as Signal vouches for them.
            val before = server.open
            ada.voices.sayToAll("Schlüssel")
            until("Ben hears it") { ben.voices.heard == listOf("Schlüssel") }
            assertEquals(before, server.open)

            ada.calling.remove(ada.call!!.speakers.single().device)
            until("Ben is out") { ben.call?.end == CallEnd.REMOVED }
            ada.calling.hangUp()
            until("it is over") { ada.call?.over != false }

            assertTrue(links.setAsks(key, false) is LinkResult.Done)
            assertEquals(false, (ben.calling.links.look(key) as LinkResult.Seen).state.asks)
            assertTrue(links.delete(key) is LinkResult.Done)
            assertEquals(LinkResult.Not.GONE, ben.calling.links.look(key))
            assertTrue(ada.store.read { callLinkQueries.links().executeAsList() }.isEmpty())
            assertEquals(1, ben.store.read { callLinkQueries.links().executeAsList() }.size)
        }
    }

    @Test fun aRingingGroupIsMissed() = runTest {
        val server = server()
        val (ada, ben) = List(2) { TestPhone.account(this, server) }
        ada.chat(ben)
        ben.chat(ada)
        ada.groups.create("Zu zweit", listOf(ada.rowOf(ben)))
        val id = ada.store.read { chatQueries.overview().executeAsList().firstNotNullOf { it.grp } }
        until("the group arrives") { ben.store.read { grpQueries.byId(id).executeAsOneOrNull() }?.standing == Standing.MEMBER }
        ada.calling.join(id)
        until("it rings") { ben.call?.stage == CallStage.INCOMING }
        advanceTimeBy(61_000)
        until("it stops") { ben.call == null }
        val chat = ben.store.read { chatQueries.byGroup(id).executeAsOne().id }
        assertEquals(listOf(CallResult.MISSED), ben.calls(chat))
        assertTrue(ben.store.read { messageQueries.unreadIn(chat).executeAsList() }.isNotEmpty())
    }
}
