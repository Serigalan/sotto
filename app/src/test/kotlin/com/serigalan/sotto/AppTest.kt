// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import com.serigalan.sotto.model.Details
import com.serigalan.sotto.model.MessageState
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Uses the whole app as a finger would: activity, navigation, pages and database, but no connection. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
class AppTest : WholeApp() {
    @Test fun readsWritesAndReacts() {
        waitFor("Ada Lovelace")
        waitFor("Ada: Umfrage: Was lesen wir?")
        shot("a1-list")
        tap("Ada Lovelace")
        // The chat opens at what is new, and it counts as read then.
        waitFor("Neue Nachrichten")
        shot("a2-chat")
        rule.waitUntil(LONG) { unread() == 0L }

        rule.onNode(hasSetTextAction()).performTextInput("Gern, bis morgen!")
        tapOn("Senden")
        waitFor("Gern, bis morgen!")
        rule.waitUntil(LONG) { newest().first == "Gern, bis morgen!" }
        assertEquals(MessageState.WAITING, newest().second)
        shot("a3-sent")

        press("Um zehn am Tor?")
        waitFor("Antworten")
        shot("a4-message")
        tapOn("👍")
        waitFor("👍")
        shot("a5-reaction")

        press("Um zehn am Tor?")
        tap("Antworten")
        waitFor("Ada Lovelace: Ja. Um zehn am Tor?")
        shot("a6-answer")
        rule.onNode(hasSetTextAction()).performTextInput("Zehn passt")
        tapOn("Senden")
        rule.waitUntil(LONG) { newest().first == "Zehn passt" }
        rule.waitUntil(LONG) { rule.onAllNodesWithText("Zehn passt").fetchSemanticsNodes().size == 1 }

        press("Zehn passt")
        tap("Löschen")
        tap("Für mich löschen")
        rule.waitUntil(LONG) { newest().first == "Gern, bis morgen!" }
        waitFor("Gern, bis morgen!")
    }

    @Test fun aQuoteLeadsToWhatItAnswers() {
        runBlocking {
            val (chat, asked) = parts.store.read {
                val chat = chatQueries.overview().executeAsList().first { it.title == "Ada Lovelace" }.id
                chat to messageQueries.newest(chat, 20).executeAsList().first { "Um zehn am Tor?" in it.body }.id
            }
            for (i in 1..12) parts.engine.chatting.write(chat, "Zeile $i", Details())
            parts.engine.chatting.write(chat, "Zehn passt", Details(), asked)
            // Or the chat would open at what is new.
            parts.engine.chatting.read(chat)
        }
        tap("Ada Lovelace")
        val quote = hasText("Ada Lovelace: Ja. Um zehn am Tor?")
        rule.waitUntil(LONG) { rule.onAllNodes(quote, useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        waitFor("Zehn passt")
        rule.onNode(quote, useUnmergedTree = true).performClick()
        rule.waitUntil(LONG) { rule.onAllNodesWithText("Zehn passt").fetchSemanticsNodes().isEmpty() }
        waitFor("Ja. Um zehn am Tor?")
        shot("a7-quoted")
    }

    @Test fun draftsAreKept() {
        tap("Lesekreis")
        waitFor("Ich bringe Kaffee mit")
        shot("b1-group")
        rule.onNode(hasSetTextAction()).performTextInput("Und ich Kuchen @Gr")
        waitFor("@ Grace Hopper")
        shot("b2-mention")
        tap("@ Grace Hopper")
        rule.waitForIdle()
        tapOn("Zurück")
        waitFor("Entwurf: Und ich Kuchen @Grace Hopper")
        shot("b3-draft")
        tap("Lesekreis")
        waitFor("Und ich Kuchen @Grace Hopper")
    }

    @Test fun chatsAreArranged() {
        press("Lesekreis")
        waitFor("Fixieren")
        tap("Fixieren")
        waitFor("Ada Lovelace")
        rule.waitUntil(LONG) { runBlocking { parts.store.read { chatQueries.pins().executeAsList().size } } == 1 }
        press("Lesekreis")
        tap("Archivieren")
        waitFor("Archiviert")
        shot("c1-archived")
        tap("Archiviert")
        waitFor("Lesekreis")
        press("Lesekreis")
        tap("Löschen")
        waitFor("Unterhaltung löschen?")
        shot("c2-ask")
        rule.onAllNodesWithText("Löschen")[1].performClick()
        waitFor("Nichts archiviert.")
    }

    @Test fun someoneIsFoundAndWrittenTo() {
        tapOn("Erstellen")
        tap("Kontakte")
        waitFor("Grace Hopper")
        shot("e1-contacts")
        rule.onNode(hasSetTextAction()).performTextInput("gra")
        rule.waitUntil(LONG) { rule.onAllNodesWithText("Ada Lovelace").fetchSemanticsNodes().isEmpty() }
        tap("Grace Hopper")
        rule.waitUntilAtLeastOneExists(hasContentDescription("Nachricht schreiben"), LONG)
        rule.onNode(hasSetTextAction()).performTextInput("Hallo Grace")
        tapOn("Senden")
        waitFor("Hallo Grace")
        tapOn("Zurück")
        // Not back to the contacts, but to the list, where the chat is now.
        waitFor("Chats")
        waitFor("Hallo Grace")

        tapOn("Suchen")
        rule.onNode(hasSetTextAction()).performTextInput("kaffee")
        tap("1 gefunden")
        waitFor("Grace: Ich bringe Kaffee mit".substringAfter(": "))
        shot("e2-found")
        tap("Ich bringe Kaffee mit")
        waitFor("Verschwindende Nachrichten auf 1 Wo. eingestellt")
        tapOn("Details")
        waitFor("Mitglieder")
        shot("e3-group")
        tap("Mitglieder")
        waitFor("Admin")
        shot("e4-members")
    }

    @Test fun peopleVoteAndForward() {
        tap("Lesekreis")
        waitFor("Was lesen wir?")
        tap("Emma")
        rule.waitUntil(LONG) { votes("Emma") == 1L }
        shot("g1-voted")
        tap("Stimmen ansehen")
        waitFor("Umfragedetails")
        tap("Middlemarch")
        waitFor("Grace Hopper")
        tapOn("Zurück")
        tapOn("Zurück")

        press("Ich bringe Kaffee mit")
        tap("Weiterleiten")
        waitFor("1 Nachricht ausgewählt")
        shot("g2-forward")
        rule.onNodeWithText("Weiter").performClick()
        waitFor("Weiterleiten an")
        rule.onAllNodesWithText("Ada Lovelace")[0].performClick()
        tap("Senden")
        rule.waitUntil(LONG) { newest().first == "Ich bringe Kaffee mit" }
        // The notice lies over the line to write in until it is tapped, or its time is over.
        tap("Weitergeleitet")
        rule.waitUntil(LONG) { rule.onAllNodesWithText("Weitergeleitet").fetchSemanticsNodes().isEmpty() }

        tapOn("Anhängen")
        tap("Umfrage erstellen")
        waitFor("Option 2")
        shot("g3-new-poll")
        for ((label, text) in listOf(0 to "Wann?", 1 to "Heute", 2 to "Morgen")) rule.onAllNodes(hasSetTextAction())[label].performTextInput(text)
        tap("Senden")
        rule.waitUntil(LONG) { runBlocking { parts.store.read { messageQueries.newest(chatQueries.byGroup(TestApp.GROUP).executeAsOne().id, 1).executeAsOne().body } } == "Wann?" }
        waitFor("Morgen")
    }

    private fun votes(option: String) = runBlocking {
        parts.store.read {
            val poll = messageQueries.newest(chatQueries.byGroup(TestApp.GROUP).executeAsOne().id, 5).executeAsList().first { it.details.poll != null }
            val index = poll.details.poll!!.options.indexOf(option).toString()
            messageQueries.votes(poll.id).executeAsList().count { index in it.choices.split(',') }.toLong()
        }
    }

    @Test fun messagesCanDisappear() {
        tap("Ada Lovelace")
        tapOn("Details")
        tap("Verschwindende Nachrichten")
        tap("Dauer")
        tap("1 Tg.")
        waitFor("1 Tg.")
        shot("f1-timer")
        tapOn("Zurück")
        waitFor("Verschwindende Nachrichten auf 1 Tg. eingestellt")
        waitFor("Löscht nach 1 Tg.")
    }

    @Test fun settingsAreKept() {
        tapOn("Einstellungen")
        tap("Chats")
        tap("Große Schrift")
        rule.waitUntil(LONG) { parts.choices.value.large }
        tap("Lautstärketasten")
        tap("Aus")
        rule.waitUntil(LONG) { parts.choices.value.keys.name == "OFF" }
        tapOn("Zurück")
        waitFor("Große Schrift")
        tapOn("Zurück")
        tap("Konto")
        waitFor("+491515550100")
        waitFor("Gekoppeltes Gerät")
        shot("d1-account")
        tap("Verbindung")
        waitFor("Abbrüche in 24 Stunden")
        shot("d2-connection")
        tapOn("Zurück")
        tapOn("Zurück")
        turn()
        tap("Über")
        tap("Lizenzen")
        tap("libsignal")
        waitFor("GNU AFFERO GENERAL PUBLIC LICENSE")
        shot("d3-licence")
    }

    private fun unread() = runBlocking { parts.store.read { chatQueries.overview().executeAsList().sumOf { it.unread } } }

    private fun newest(): Pair<String, MessageState> = runBlocking {
        parts.store.read {
            val chat = chatQueries.overview().executeAsList().first { it.title == "Ada Lovelace" }.id
            messageQueries.newest(chat, 1).executeAsOne().let { it.body to it.state }
        }
    }
}
