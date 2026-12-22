// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.FindResult
import com.serigalan.sotto.core.ProfileResult
import com.serigalan.sotto.core.RequestAnswered
import com.serigalan.sotto.core.Wanted
import com.serigalan.sotto.core.chatWith
import com.serigalan.sotto.core.get
import com.serigalan.sotto.core.person
import com.serigalan.sotto.core.self
import com.serigalan.sotto.core.set
import com.serigalan.sotto.model.MessageState
import java.util.Base64
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Finding people, what one shows of oneself, and making sure who somebody is. */
@OptIn(ExperimentalCoroutinesApi::class)
class PeopleTest {
    private fun TestScope.server() = FakeSignal { TestPhone.START + currentTime }

    private fun FindResult.person(): Long = (this as FindResult.Found).person

    @Test fun someoneIsFoundByTheirNumber() = runTest {
        val server = server()
        val ada = TestPhone.account(this, server, "+491515550101")
        val ben = TestPhone.account(this, server, "+491515550102")
        assertEquals(FindResult.Not.NOBODY, ada.finder.find(Wanted.Number("+491515550199")))
        val found = ada.finder.find(Wanted.Number("+491515550102")).person()
        // Signal tells no more than that the number is in use.
        assertNull(ada.store.read { personQueries.byId(found).executeAsOne().aci })

        val chat = ada.store.write { chatWith(found) }
        val first = ada.engine.chatting.write(chat, "Bist du das, Ben?")
        runCurrent()
        assertEquals(MessageState.DELIVERED, ada.state(first))
        val toAda = ben.store.read { chatQueries.byPerson(personQueries.byAci(ada.aci).executeAsOne().id).executeAsOne().id }
        assertEquals(listOf("Bist du das, Ben?"), ben.texts(toAda))

        // The answer proves whose number it is, and from then on there is nothing but the account.
        ben.engine.chatting.answer(toAda, RequestAnswered.Answer.ACCEPT)
        ben.engine.chatting.write(toAda, "Ja!")
        runCurrent()
        assertEquals(found, ada.store.read { personQueries.byAci(ben.aci).executeAsOne().id })
        assertEquals(listOf("Bist du das, Ben?", "Ja!"), ada.texts(chat))
        ada.engine.chatting.write(chat, "Schön")
        runCurrent()
        assertEquals(listOf("Bist du das, Ben?", "Ja!", "Schön"), ben.texts(toAda))
        assertEquals(false, ben.store.read { personQueries.byAci(ada.aci).executeAsOne().wants_proof })
    }

    @Test fun whoeverIsKnownAlreadyIsRecognisedByTheNumber() = runTest {
        val server = server()
        val ada = TestPhone.account(this, server)
        val ben = TestPhone.account(this, server, "+491515550102")
        val chat = ada.chat(ben)
        val found = ada.finder.find(Wanted.Number("+491515550102")).person()
        assertEquals(chat, ada.store.write { chatWith(found) })
        assertEquals("+491515550102", ada.store.read { personQueries.byAci(ben.aci).executeAsOne().number })
    }

    @Test fun usernamesAreTakenAndFound() = runTest {
        val server = server()
        val ada = TestPhone.account(this, server)
        val ben = TestPhone.account(this, server)
        val other = TestPhone.device(this, server, ben, 2)
        assertEquals(ProfileResult.WRONG, ben.profile.setUsername("b", ""))
        assertEquals(ProfileResult.WRONG, ben.profile.setUsername("1ben", ""))
        assertEquals(ProfileResult.DONE, ben.profile.setUsername("ben", "42"))
        assertEquals(ProfileResult.TAKEN, ada.profile.setUsername("ben", "42"))
        assertEquals(ProfileResult.DONE, ada.profile.setUsername("ben", ""))
        assertTrue(ada.store.read { this[Account.USERNAME]!! }.startsWith("ben."))

        assertEquals(FindResult.Not.WRONG, ada.finder.find(Wanted.Username("ben")))
        assertEquals(FindResult.Not.NOBODY, ada.finder.find(Wanted.Username("ben.4711")))
        val found = ada.finder.find(Wanted.Username("ben.42")).person()
        assertEquals(ben.aci, ada.store.read { personQueries.byId(found).executeAsOne().aci })
        assertEquals("ben.42", ada.store.read { personQueries.nameOf(found).executeAsOne() })

        val link = ben.store.read { this[Account.USERNAME_LINK]!! }
        val code = Base64.getUrlEncoder().withoutPadding().encodeToString(link.array)
        assertEquals(found, ada.finder.find(Wanted.Link(code)).person())
        assertEquals(FindResult.Not.WRONG, ada.finder.find(Wanted.Link("nichts")))

        assertEquals(ProfileResult.DONE, ben.profile.dropUsername())
        assertEquals(FindResult.Not.NOBODY, ada.finder.find(Wanted.Link(code)))
        runCurrent()
        assertTrue("the other device was told", other.told.isEmpty())
    }

    @Test fun theProfileIsChanged() = runTest {
        val server = server()
        val ada = TestPhone.account(this, server)
        assertEquals(ProfileResult.DONE, ada.profile.rename("Ada", "Lovelace"))
        assertEquals(ProfileResult.DONE, ada.profile.describe("Rechnet gern"))
        val me = ada.store.read { personQueries.byId(self).executeAsOne() }
        assertEquals("Ada Lovelace", me.profile_name)
        assertEquals("Rechnet gern", me.about)
        assertEquals("Lovelace", server.accounts.getValue(ada.aci).profile.familyName)
        assertEquals("Rechnet gern", server.accounts.getValue(ada.aci).profile.about)
    }

    @Test fun safetyNumbersAreCompared() = runTest {
        val server = server()
        val ada = TestPhone.account(this, server)
        val ben = TestPhone.account(this, server)
        val laptop = TestPhone.device(this, server, ada, 2)
        val chat = ada.chat(ben)
        val toAda = ben.chat(ada)
        laptop.chat(ben)
        val benAtAda = ada.store.read { chatQueries.byId(chat).executeAsOne().person!! }
        val adaAtBen = ben.store.read { chatQueries.byId(toAda).executeAsOne().person!! }
        // Nobody wrote yet: the profile tells the key.
        val here = ada.fingerprints.with(benAtAda)!!
        val there = ben.fingerprints.with(adaAtBen)!!
        assertEquals(60, here.digits.length)
        assertEquals(here.digits, there.digits)
        assertEquals(true, ada.fingerprints.compare(benAtAda, there.code.array))
        assertNull(ada.fingerprints.compare(benAtAda, "Einkaufszettel".encodeToByteArray()))

        ada.engine.chatting.setVerified(benAtAda, true)
        runCurrent()
        fun TestPhone.trusts() = store.db.personQueries.byAci(ben.aci).executeAsOne().verified
        assertTrue(ada.trusts())
        assertTrue("the other device follows", laptop.trusts())

        // Ben takes a new phone. Ada had compared numbers, so nothing is sent before she knows.
        TestPhone.again(this, server, ben).chat(ada)
        val message = ada.engine.chatting.write(chat, "Alles gut?")
        runCurrent()
        assertEquals(MessageState.FAILED, ada.state(message))
        assertEquals(false, ada.trusts())
        assertNotEquals(here.digits, ada.fingerprints.with(benAtAda)!!.digits)
        assertEquals(false, ada.fingerprints.compare(benAtAda, there.code.array))
        ada.engine.chatting.sendAgain(message)
        runCurrent()
        assertEquals(MessageState.DELIVERED, ada.state(message))
    }

    @Test fun anotherPersonIsNotTakenForTheNumber() = runTest {
        val server = server()
        val ada = TestPhone.account(this, server)
        val ben = TestPhone.account(this, server, "+491515550102")
        val eve = TestPhone.account(this, server)
        val found = ada.finder.find(Wanted.Number("+491515550102")).person()
        ada.engine.chatting.write(ada.store.write { chatWith(found) }, "Hallo")
        runCurrent()
        // Eve claims the number without the key that belongs to it.
        eve.store.write {
            this[Account.PNI] = ben.account.pni
            personQueries.setWantsProof(true, person(ada.aci))
        }
        eve.engine.chatting.write(eve.chat(ada), "Ich bin Ben")
        runCurrent()
        assertNotEquals(found, ada.store.read { personQueries.byAci(eve.aci).executeAsOne().id })
        assertNull(ada.store.read { personQueries.byId(found).executeAsOne().aci })
    }
}
