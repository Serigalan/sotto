// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.serigalan.sotto.core.GroupEdit
import com.serigalan.sotto.core.GroupResult
import com.serigalan.sotto.model.Role
import com.serigalan.sotto.model.Standing
import com.serigalan.sotto.store.SottoDb
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Finding people, groups and the own profile, with someone in place of Signal who does what is asked for. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
class PeopleTest : WholeApp() {
    private val test get() = parts as TestParts
    private fun <T> read(block: SottoDb.() -> T): T = runBlocking { parts.store.read(block) }
    private fun write(block: SottoDb.() -> Unit) = runBlocking { parts.store.write(block) }

    /** Makes us the admin of the group there is. */
    private fun admin() = write {
        grpQueries.setState(2, "Lesekreis", "", false, false, false, null, false, false, Standing.ADMIN, null, TestApp.GROUP)
        grpQueries.putMember(TestApp.GROUP, personQueries.byAci(TestApp.ME).executeAsOne().id, Role.ADMIN, null, 0)
    }

    @Test fun someoneIsFoundByUsernameAndNumber() {
        waitFor("Chats")
        tapOn("Erstellen")
        tap("Nutzernamen suchen")
        waitFor("name.123")
        type("clara")
        tap("Weiter")
        waitFor("Das ist kein Nutzername.")
        type(".20")
        tap("Weiter")
        waitFor("clara.20 nutzt Signal nicht.")
        shot("h1-not-found")
        retype("clara.19")
        tap("Weiter")
        rule.waitUntilAtLeastOneExists(hasContentDescription("Nachricht schreiben"), LONG)
        tapOn("Zurück")
        waitFor("Chats")

        tapOn("Erstellen")
        tap("Telefonnummer suchen")
        waitFor("Deutschland (+49)")
        tap("Ländervorwahl")
        waitFor("+49")
        type("schwei")
        tap("Schweiz")
        waitFor("Schweiz (+41)")
        type("0049 1515 550102")
        waitFor("Deutschland (+49)")
        shot("h2-number")
        tap("Weiter")
        waitFor("+491515550102")
    }

    @Test fun whoeverIsTypedIntoTheContactsIsLookedForOnSignal() {
        waitFor("Chats")
        tapOn("Erstellen")
        tap("Kontakte")
        waitFor("Notiz an mich")
        waitFor("Grace Hopper")
        type("clara.20")
        tap("Bei Signal suchen")
        waitFor("clara.20 nutzt Signal nicht.")
        tapOn("Zurück")
        retype("clara.19")
        rule.waitUntilAtLeastOneExists(hasText("clara.19") and hasText("Bei Signal suchen"), LONG)
        shot("h3-typed")
        tap("Bei Signal suchen")
        rule.waitUntilAtLeastOneExists(hasContentDescription("Nachricht schreiben"), LONG)
        tapOn("Zurück")
        // Not of interest any more once they are among the contacts, and never for a number that is too short.
        write { personQueries.setKnown(true, personQueries.byAci(TestParts.CLARA).executeAsOne().id) }
        rule.waitUntilDoesNotExist(hasText("Bei Signal suchen"), LONG)
        retype("01515")
        waitFor("Nichts gefunden.")
        retype("01515 550102")
        tap("Bei Signal suchen")
        rule.waitUntilAtLeastOneExists(hasContentDescription("Nachricht schreiben"), LONG)
        waitFor("+491515550102")
    }

    @Test fun aGroupIsMadeAndLookedAfter() {
        waitFor("Chats")
        tapOn("Erstellen")
        tap("Neue Gruppe")
        waitFor("Grace Hopper")
        tap("Ada Lovelace")
        tap("Grace Hopper")
        waitFor("2 Personen")
        tap("Weiter")
        waitFor("Gruppenname")
        type("Chor")
        tap("Erstellen")
        waitFor("Chor")
        tapOn("Details")
        waitFor("3 Personen")
        shot("i1-group")
        tap("Gruppeneinstellungen")
        waitFor("Nur Admins senden")
        shot("i2-settings")
        tap("Gruppenname")
        waitFor("Speichern")
        retype("Kammerchor")
        tap("Speichern")
        waitFor("Kammerchor")
        tap("Nur Admins senden")
        until { read { grpQueries.byId("new").executeAsOne().only_admins_write } }
        tap("Gruppen-Link")
        // The page has the name of the switch on it.
        rule.waitUntilNodeCount(hasText("Gruppen-Link"), 2, LONG)
        rule.onAllNodesWithText("Gruppen-Link")[1].performClick()
        waitFor("Admin-Genehmigung")
        tap("Admin-Genehmigung")
        until { read { grpQueries.byId("new").executeAsOne().link_asks } }
        shot("i3-link")
        tap("Als Code zeigen")
        rule.waitForIdle()
        shot("i4-code")
        repeat(3) { tapOn("Zurück"); rule.waitForIdle() }

        tap("Mitglieder")
        tap("Ada Lovelace")
        waitFor("Zum Admin machen")
        test.trouble = GroupResult.NOT_ALLOWED
        tap("Zum Admin machen")
        waitFor("Das dürfen nur Admins.")
        shot("i5-refused")
        tap("Das dürfen nur Admins.")
        tap("Zum Admin machen")
        waitFor("Als Admin entfernen")
        tap("Aus Gruppe entfernen")
        waitFor("Ada Lovelace entfernen?")
        rule.onNodeWithText("Entfernen").performClick()
        waitFor("2 Personen")
        assertEquals(GroupEdit.Remove(read { personQueries.byAci(TestApp.ADA).executeAsOne().id }), test.edits.last())
        shot("i6-members")
    }

    @Test fun theOnlyAdminNamesAnotherBeforeLeaving() {
        waitFor("Lesekreis")
        admin()
        write { grpQueries.putMember(TestApp.GROUP, personQueries.byAci(TestApp.ADA).executeAsOne().id, Role.MEMBER, null, 0) }
        tap("Lesekreis")
        tapOn("Details")
        waitFor("Mitglieder")
        turn()
        tap("Gruppe verlassen")
        waitFor("Neuen Admin wählen")
        tap("Grace Hopper")
        waitFor("Grace Hopper wird Admin.")
        shot("j1-leave")
        rule.onNodeWithText("Verlassen").performClick()
        waitFor("Chats")
        tap("Lesekreis")
        waitFor("kein Gruppenmitglied mehr")
    }

    @Test fun anInvitationIsAnswered() {
        waitFor("Lesekreis")
        write { grpQueries.setState(2, "Lesekreis", "", false, false, false, null, false, false, Standing.INVITED, personQueries.byAci(TestApp.ADA).executeAsOne().id, TestApp.GROUP) }
        tap("Lesekreis")
        waitFor("Ada Lovelace hat dich in diese Gruppe eingeladen")
        shot("j2-invited")
        tap("Beitreten")
        until { read { grpQueries.byId(TestApp.GROUP).executeAsOne().standing } == Standing.MEMBER }
        assertEquals(GroupEdit.AcceptInvitation, test.edits.single())
    }

    @Test fun aGroupLinkLeadsIntoTheGroup() {
        fun SottoDb.chat() = chatQueries.byPerson(personQueries.byAci(TestApp.ADA).executeAsOne().id).executeAsOne().id
        waitFor("Ada Lovelace")
        write { messageQueries.setBody("https://signal.group/#chor", messageQueries.newest(chat(), 1).executeAsOne().id) }
        tap("Ada Lovelace")
        waitFor("signal.group/#chor")
        // Once it counts as read the page is drawn anew, and a tap in that very moment would be lost.
        until { read { messageQueries.firstUnread(chat()).executeAsOneOrNull() == null } }
        tap("signal.group/#chor")
        waitFor("Wir singen dienstags.")
        shot("j3-join")
        tap("Beitritt anfragen")
        waitFor("Deine Beitrittsanfrage wurde an den Gruppen-Admin gesendet.")
        shot("j4-asked")
        tap("Anfrage zurückziehen")
        until { test.edits.lastOrNull() == GroupEdit.Withdraw }
    }

    @Test fun someoneIsBlockedAndFreedAgain() {
        tap("Ada Lovelace")
        tapOn("Details")
        waitFor("Blockieren")
        tap("Blockieren")
        waitFor("Ada Lovelace blockieren?")
        shot("k1-block")
        rule.onAllNodesWithText("Blockieren")[1].performClick()
        until { read { personQueries.byAci(TestApp.ADA).executeAsOne().blocked } }
        rule.waitForIdle()
        tapOn("Zurück")
        waitFor("Du hast diese Unterhaltung blockiert.")
        shot("k2-blocked")
        tapOn("Zurück")
        waitFor("Chats")
        tapOn("Einstellungen")
        tap("Privatsphäre")
        tap("Blockiert")
        tap("Ada Lovelace")
        waitFor("Ada Lovelace freigeben?")
        tap("Freigeben")
        waitFor("Niemand ist blockiert.")
    }

    @Test fun safetyNumbersAreVerified() {
        tap("Ada Lovelace")
        tapOn("Details")
        waitFor("Sicherheitsnummer")
        tap("Sicherheitsnummer")
        waitFor("67890")
        shot("k3-safety")
        // Nothing of her keys is known here, so there is nothing to mark.
        tap("Code zum Vergleichen")
        rule.waitForIdle()
        shot("k4-safety-code")
    }

    @Test fun theOwnProfileIsChanged() {
        waitFor("Chats")
        tapOn("Einstellungen")
        tap("Profil")
        waitFor("Emma Meier")
        shot("l1-profile")
        tap("Name")
        waitFor("Nachname (optional)")
        rule.onNodeWithText("Speichern").assertIsNotEnabled()
        retype("Emma", 0)
        type("Noether", 1)
        tap("Speichern")
        waitFor("Emma Noether")
        tap("Nutzername")
        waitFor("Ohne Zahl wird eine gewählt.")
        type("ada")
        tap("Speichern")
        waitFor("Dieser Nutzername ist vergeben.")
        shot("l2-taken")
        retype("emma")
        tap("Speichern")
        waitFor("emma.42")
        tap("Code zum Nutzernamen")
        waitFor("Link teilen")
        shot("l3-code")
        tapOn("Zurück")
        rule.waitForIdle()
        tap("Über mich")
        waitFor("Ein paar Worte über dich")
        type("Unterwegs")
        tap("Speichern")
        waitFor("Unterwegs")
    }
}
