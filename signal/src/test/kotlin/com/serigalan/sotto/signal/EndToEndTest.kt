// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Choice
import com.serigalan.sotto.core.Clock
import com.serigalan.sotto.core.Inbox
import com.serigalan.sotto.core.set
import com.serigalan.sotto.model.Event
import com.serigalan.sotto.model.KeyKind
import com.serigalan.sotto.model.MessageState
import com.serigalan.sotto.model.Owner
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Whole phones that write to each other, with real encryption over a server made up for it. */
@OptIn(ExperimentalCoroutinesApi::class)
class EndToEndTest {
    private fun TestScope.server() = FakeSignal { TestPhone.START + currentTime }

    @Test fun firstContactAndTicks() = runTest {
        val server = server()
        val ada = TestPhone.account(this, server)
        val ben = TestPhone.account(this, server)
        val toBen = ada.chat(ben)
        val toAda = ben.chat(ada)
        val id = ada.engine.chatting.write(toBen, "Hallo Ben")
        runCurrent()
        assertEquals(listOf("Hallo Ben"), ben.texts(toAda))
        assertEquals(MessageState.DELIVERED, ada.state(id))
        ben.engine.chatting.read(toAda)
        ben.engine.chatting.write(toAda, "Hallo Ada")
        runCurrent()
        assertEquals(MessageState.READ, ada.state(id))
        assertEquals(listOf("Hallo Ben", "Hallo Ada"), ada.texts(toBen))
        // Signal never learnt who wrote to whom.
        assertEquals(0, server.open)
    }

    @Test fun withoutTheProfileKeyItGoesOpenly() = runTest {
        val server = server()
        val ada = TestPhone.account(this, server)
        val ben = TestPhone.account(this, server)
        val toBen = ada.chat(ben, knowsKey = false)
        val toAda = ben.chat(ada)
        ada.engine.chatting.write(toBen, "Kennen wir uns?")
        runCurrent()
        assertEquals(listOf("Kennen wir uns?"), ben.texts(toAda))
        assertTrue(server.open > 0)
        // Ben's answer brings his key along, so the next one is sealed.
        ben.engine.chatting.write(toAda, "Jetzt schon")
        runCurrent()
        val before = server.sealed
        ada.engine.chatting.write(toBen, "Schön")
        runCurrent()
        assertTrue(server.sealed > before)
    }

    @Test fun theOtherOneSeesThatSomethingIsBeingWritten() = runTest {
        val server = server()
        val ada = TestPhone.account(this, server)
        val ben = TestPhone.account(this, server)
        val toBen = ada.chat(ben)
        ben.chat(ada)
        ada.store.write { personQueries.setKnown(true, personQueries.byAci(ben.aci).executeAsOne().id) }
        ada.engine.typist.writes(toBen)
        advanceTimeBy(2_000)
        // Not with every letter, but again after a while.
        ada.engine.typist.writes(toBen)
        advanceTimeBy(9_000)
        ada.engine.typist.writes(toBen)
        ada.engine.typist.rests(toBen)
        runCurrent()
        assertEquals(listOf("writes", "writes", "rests"), ben.told)
        // Whoever does not want that says nothing.
        ada.store.write { this[Choice.TYPING] = false }
        ada.engine.typist.writes(toBen)
        runCurrent()
        assertEquals(3, ben.told.size)
    }

    @Test fun aSecondDeviceGetsEverythingFromThenOn() = runTest {
        val server = server()
        val ada = TestPhone.account(this, server)
        val ben = TestPhone.account(this, server)
        val toBen = ada.chat(ben)
        val toAda = ben.chat(ada)
        ada.engine.chatting.write(toBen, "eins")
        runCurrent()
        val tablet = TestPhone.device(this, server, ben, 2)
        ada.engine.chatting.write(toBen, "zwei")
        advanceTimeBy(1_000)
        ben.engine.chatting.write(toAda, "drei")
        runCurrent()
        val there = tablet.chat(ada)
        assertEquals(listOf("zwei" to false, "drei" to true), tablet.messages(there).map { it.body to it.outgoing })
        assertEquals(listOf("eins", "zwei", "drei"), ada.texts(toBen))
    }

    @Test fun aNewPhoneIsNoticedAndWrittenTo() = runTest {
        val server = server()
        val ada = TestPhone.account(this, server)
        val ben = TestPhone.account(this, server)
        val toBen = ada.chat(ben)
        ben.chat(ada)
        ada.engine.chatting.write(toBen, "alt")
        runCurrent()
        val new = TestPhone.again(this, server, ben)
        val toAda = new.chat(ada)
        ada.engine.chatting.write(toBen, "neu")
        runCurrent()
        assertEquals(listOf("neu"), new.texts(toAda))
        assertTrue(ada.messages(toBen).any { it.details.event == Event.NewKey })
    }

    @Test fun whoComparedSafetyNumbersHasToAcceptANewOne() = runTest {
        val server = server()
        val ada = TestPhone.account(this, server)
        val ben = TestPhone.account(this, server)
        val toBen = ada.chat(ben)
        ben.chat(ada)
        ada.engine.chatting.write(toBen, "alt")
        runCurrent()
        ada.store.write { personQueries.setVerified(true, personQueries.byAci(ben.aci).executeAsOne().id) }
        val new = TestPhone.again(this, server, ben)
        val toAda = new.chat(ada)
        val id = ada.engine.chatting.write(toBen, "neu")
        runCurrent()
        assertEquals(MessageState.FAILED, ada.state(id))
        assertTrue(new.texts(toAda).isEmpty())
        ada.engine.chatting.sendAgain(id)
        runCurrent()
        assertEquals(listOf("neu"), new.texts(toAda))
    }

    @Test fun whatCannotBeOpenedIsAskedForAgain() = runTest {
        val server = server()
        val ada = TestPhone.account(this, server)
        val ben = TestPhone.account(this, server)
        val toBen = ada.chat(ben)
        val toAda = ben.chat(ada)
        ada.engine.chatting.write(toBen, "eins")
        ben.engine.chatting.write(toAda, "zwei")
        runCurrent()
        // Ben's phone forgets the session, as after a restored database.
        ben.store.write { keysQueries.clearSessions() }
        val id = ada.engine.chatting.write(toBen, "drei")
        advanceTimeBy(20_000)
        assertEquals(1, ben.texts(toAda).count { it == "drei" })
        assertEquals(MessageState.DELIVERED, ada.state(id))
    }

    @Test fun aGroupIsReachedAndAnswers() = runTest {
        val server = server()
        val all = List(3) { TestPhone.account(this, server) }
        val key = ByteArray(32) { it.toByte() }
        val chats = all.map { it.group(key, *all.toTypedArray()) }
        val id = all[0].engine.chatting.write(chats[0], "Wer kommt?")
        runCurrent()
        for (i in 1..2) assertEquals(listOf("Wer kommt?"), all[i].texts(chats[i]))
        assertEquals(MessageState.DELIVERED, all[0].state(id))
        all[2].engine.chatting.write(chats[2], "Ich")
        runCurrent()
        assertEquals(listOf("Wer kommt?", "Ich"), all[1].texts(chats[1]))
    }

    @Test fun keysAreRefilledAndRenewed() = runTest {
        val server = server()
        val ben = TestPhone.account(this, server)
        val device = server.accounts.getValue(ben.aci).devices.getValue(1)
        assertEquals(100, device.own.plain.size)
        repeat(95) { device.own.plain.removeFirst() }
        val first = device.own.signed!!.id
        ben.keeper.check()
        assertEquals(100, device.own.plain.size)
        assertEquals(first, device.own.signed!!.id)
        advanceTimeBy(49 * 3_600_000L)
        ben.keeper.check()
        assertTrue(first != device.own.signed!!.id)
        // The old one is kept for messages under way.
        assertEquals(2, ben.store.read { keysQueries.prekeys(Owner.ACI, KeyKind.SIGNED).executeAsList() }.size)
        advanceTimeBy(31 * 24 * 3_600_000L)
        ben.keeper.check()
        assertTrue(ben.store.read { keysQueries.prekeys(Owner.ACI, KeyKind.SIGNED).executeAsList() }.none { it.id == first.toLong() })
    }

    @Test fun endingInTheMiddleLosesNothingAndDoublesNothing() = runTest {
        val server = server()
        val ada = TestPhone.account(this, server)
        val ben = TestPhone.account(this, server)
        val toBen = ada.chat(ben)
        val toAda = ben.chat(ada)
        // Ben's app is not running while the message arrives.
        val kept = ArrayList<ByteArray>()
        val account = server.accounts.getValue(ben.aci)
        val real = account.devices.getValue(1)
        account.devices[1] = FakeSignal.Device(1, real.registration) { envelope, _ -> kept += envelope }.also {
            it.own.signed = real.own.signed
            it.own.lastResort = real.own.lastResort
        }
        ada.engine.chatting.write(toBen, "hallo")
        runCurrent()
        val opener = EnvelopeOpener(ben.clock, server.validator)
        val dying = Inbox(ben.store, { db, envelope, at -> opener.open(db, envelope, at); error("the app ends here") }, Clock { 0 }, NoNotices, {})
        dying.keep(kept.single(), ben.clock.now())
        assertTrue(runCatching { dying.drain() }.isFailure)
        assertTrue(ben.texts(toAda).isEmpty())
        // Started again, it opens the same envelope. The server sends it once more, too.
        ben.engine.inbox.keep(kept.single(), ben.clock.now())
        runCurrent()
        assertEquals(listOf("hallo"), ben.texts(toAda))
    }
}
