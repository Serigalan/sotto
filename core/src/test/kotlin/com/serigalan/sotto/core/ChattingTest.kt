// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

import com.serigalan.sotto.model.Details
import com.serigalan.sotto.model.Event
import com.serigalan.sotto.model.MessageState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Two or three phones and what they tell each other. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChattingTest {
    private fun phones(body: suspend TestScope.(Exchange) -> Unit) = runTest { body(Exchange(this)) }

    private suspend fun TestScope.start(exchange: Exchange, name: String, device: Int = 1) = exchange.phone(name, device).start(backgroundScope)

    @Test fun aMessageArrivesIsConfirmedAndRead() = phones { x ->
        val ada = start(x, "ada")
        val ben = start(x, "ben")
        val toBen = ada.chat("ben")
        val toAda = ben.chat("ada")
        val id = ada.chatting.write(toBen, "Hallo Ben")
        assertEquals(MessageState.WAITING, ada.state(id))
        runCurrent()
        assertEquals(listOf("Hallo Ben"), ben.texts(toAda))
        assertEquals(MessageState.DELIVERED, ada.state(id))
        assertTrue("arrived" in ben.told)
        ben.chatting.read(toAda)
        runCurrent()
        assertEquals(MessageState.READ, ada.state(id))
    }

    @Test fun withoutConnectionItWaitsAndTroubleIsTriedAgain() = phones { x ->
        val ada = start(x, "ada")
        val ben = start(x, "ben")
        val toBen = ada.chat("ben")
        val toAda = ben.chat("ada")
        ada.online.value = false
        val id = ada.chatting.write(toBen, "eins")
        ada.chatting.write(toBen, "zwei")
        advanceTimeBy(60_000)
        assertEquals(emptyList<String>(), ben.texts(toAda))
        // Signal asks to wait for a minute: nothing overtakes the first message meanwhile.
        x.trouble["ben"] = ArrayDeque(listOf(Sent.Later(60_000)))
        ada.online.value = true
        advanceTimeBy(59_000)
        assertEquals(emptyList<String>(), ben.texts(toAda))
        advanceTimeBy(2_000)
        assertEquals(listOf("eins", "zwei"), ben.texts(toAda))
        assertEquals(MessageState.DELIVERED, ada.state(id))
    }

    @Test fun aNewSafetyNumberHasToBeAccepted() = phones { x ->
        val ada = start(x, "ada")
        val ben = start(x, "ben")
        val toBen = ada.chat("ben")
        val toAda = ben.chat("ada")
        x.trouble["ben"] = ArrayDeque(listOf(Sent.NewKey))
        val id = ada.chatting.write(toBen, "Bist du es?")
        runCurrent()
        assertEquals(MessageState.FAILED, ada.state(id))
        ada.chatting.sendAgain(id)
        runCurrent()
        assertEquals(MessageState.DELIVERED, ada.state(id))
        assertEquals(listOf("Bist du es?"), ben.texts(toAda))
    }

    @Test fun editsReactionsAnswersAndDeletingReachTheOther() = phones { x ->
        val ada = start(x, "ada")
        val ben = start(x, "ben")
        val toBen = ada.chat("ben")
        val toAda = ben.chat("ada")
        val id = ada.chatting.write(toBen, "Um acht?")
        runCurrent()
        val received = ben.last(toAda).id
        ben.chatting.react(received, "👍")
        ben.chatting.write(toAda, "Gern", answers = received)
        runCurrent()
        assertEquals(listOf("👍"), ada.store.read { messageQueries.reactions(id).executeAsList().map { it.emoji } })
        assertEquals("Um acht?", ada.last(toBen).details.quote?.text)
        ada.chatting.edit(id, "Um neun?", Details.NONE)
        runCurrent()
        assertEquals(listOf("Um neun?", "Gern"), ben.texts(toAda))
        // The same reaction once more takes it back, also after the edit gave the message another time.
        ben.chatting.react(received, "👍")
        runCurrent()
        assertTrue(ada.store.read { messageQueries.reactions(id).executeAsList() }.isEmpty())
        ada.chatting.deleteForEveryone(id)
        runCurrent()
        assertEquals(listOf("Gern"), ben.texts(toAda))
    }

    @Test fun ourOtherDeviceSeesTheSame() = phones { x ->
        val ada = start(x, "ada")
        val tablet = start(x, "ada", device = 2)
        val ben = start(x, "ben")
        val toBen = ada.chat("ben")
        val toAda = ben.chat("ada")
        ada.chatting.write(toBen, "Von unterwegs")
        runCurrent()
        val there = tablet.chat("ben")
        assertEquals(listOf("Von unterwegs"), tablet.texts(there))
        assertTrue(tablet.last(there).outgoing)
        ben.chatting.write(toAda, "Alles klar")
        runCurrent()
        assertTrue(tablet.last(there).unread)
        ada.chatting.read(toBen)
        runCurrent()
        assertFalse(tablet.last(there).unread)
        ada.chatting.clear(toBen)
        runCurrent()
        assertTrue(tablet.messages(there).isEmpty())
    }

    @Test fun strangersAskFirstAndLearnNothingUntilAccepted() = phones { x ->
        val ada = start(x, "ada")
        val eve = start(x, "eve")
        val toAda = eve.chat("ada")
        val id = eve.chatting.write(toAda, "Hallo?")
        runCurrent()
        val fromEve = ada.chat("eve", known = false)
        assertTrue(ada.store.read { chatQueries.byId(fromEve).executeAsOne().request })
        ada.chatting.read(fromEve)
        runCurrent()
        assertEquals(MessageState.SENT, eve.state(id))
        ada.chatting.answer(fromEve, RequestAnswered.Answer.ACCEPT)
        runCurrent()
        assertEquals(MessageState.READ, eve.state(id))
        ada.chatting.answer(fromEve, RequestAnswered.Answer.BLOCK_AND_DELETE)
        eve.chatting.write(toAda, "Noch da?")
        runCurrent()
        assertTrue(ada.messages(fromEve).isEmpty())
    }

    @Test fun aGroupKnowsWhoGotWhatAndPollsCountVotesOnce() = phones { x ->
        val names = arrayOf("ada", "ben", "cem")
        val all = names.map { start(x, it) }
        val chats = all.map { it.group("lesekreis", *names) }
        x.trouble["cem"] = ArrayDeque(listOf(Sent.Later(10_000)))
        val poll = all[0].chatting.askPoll(chats[0], "Was lesen wir?", listOf("Emma", "Middlemarch"), several = false)
        runCurrent()
        assertEquals(MessageState.WAITING, all[0].state(poll))
        assertEquals(listOf("Was lesen wir?"), all[1].texts(chats[1]))
        advanceTimeBy(11_000)
        assertEquals(MessageState.DELIVERED, all[0].state(poll))
        // Ben got it only once, although Cem's phone needed a second try.
        assertEquals(1, all[1].messages(chats[1]).size)
        val there = all[1].last(chats[1]).id
        all[1].chatting.vote(there, 0)
        all[1].chatting.vote(there, 1)
        runCurrent()
        assertEquals(listOf("1"), all[2].store.read { messageQueries.votes(all[2].let { messageQueries.newest(chats[2], 1).executeAsOne().id }).executeAsList().map { it.choices } })
        all[0].chatting.closePoll(poll)
        runCurrent()
        assertTrue(all[2].last(chats[2]).details.poll!!.ended)
        assertEquals(Event.PollEnded("Was lesen wir?"), all[2].messages(chats[2]).last().details.event)
        // Someone who is not in the group is not heard.
        val eve = start(x, "eve")
        eve.group("lesekreis", *names, "eve")
        eve.chatting.write(eve.store.read { chatQueries.byGroup("lesekreis").executeAsOne().id }, "Ich auch")
        runCurrent()
        assertFalse("Ich auch" in all[0].texts(chats[0]))
    }

    @Test fun messagesDisappearInTheirTimeOnBothSides() = phones { x ->
        val ada = start(x, "ada")
        val ben = start(x, "ben")
        val toBen = ada.chat("ben")
        val toAda = ben.chat("ada")
        ada.chatting.setTimer(toBen, 60)
        ada.chatting.write(toBen, "Gleich weg")
        runCurrent()
        assertEquals(60L, ben.store.read { chatQueries.byId(toAda).executeAsOne().timer })
        assertEquals(Event.Timer(60), ben.messages(toAda).first().details.event)
        // Ben has not read it yet, so it runs with Ada only.
        advanceTimeBy(61_000)
        assertTrue(ada.texts(toBen).isEmpty())
        assertEquals(listOf("Gleich weg"), ben.texts(toAda))
        ben.chatting.read(toAda)
        advanceTimeBy(59_000)
        assertEquals(1, ben.texts(toAda).size)
        advanceTimeBy(2_000)
        assertTrue(ben.texts(toAda).isEmpty())
    }

    @Test fun rowsOfOnePersonBecomeOne() = phones { x ->
        val ada = start(x, "ada")
        ada.store.write {
            val byNumber = person(null, number = "+491510000001")
            val chat = chatWith(byNumber)
            chatQueries.touch(5, chat)
            val byAci = person("ben")
            chatWith(byAci)
            // The number turns out to be Ben's.
            assertEquals(byAci, person("ben", number = "+491510000001"))
            assertNull(personQueries.byId(byNumber).executeAsOneOrNull())
            assertEquals(5L, chatQueries.byPerson(byAci).executeAsOne().active_at)
            // Later it belongs to someone else.
            val cem = person("cem", number = "+491510000001")
            assertTrue(cem != byAci)
            assertNull(personQueries.byId(byAci).executeAsOne().number)
        }
    }
}
