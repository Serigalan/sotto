// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where a conversation opens, and what stays in view while things happen in it. */
class ChatPlaceTest : ScreenTest() {
    private fun message(id: Long, mine: Boolean = false) = Entry.Message(MessageUi(id, mine, text = TextUi("Nachricht $id"), time = "09:12"))

    private var ui by mutableStateOf(ChatUi("Ada", entries = (40L downTo 1L).map { message(it) }))
    private val place = ChatPlace()
    private var asked = 0

    /** What the message with a quote answers. */
    private var answered = 15L

    private fun open() = show {
        ChatScreen(ui, place, ComposerState(), object : ChatActions() {
            override fun older() {
                asked++
            }

            override fun quoted(message: Long) = place.show(answered)
        })
    }

    /** Turns to older messages, as a finger does that moves down the conversation. */
    private fun back() {
        rule.onRoot().performTouchInput { swipe(Offset(centerX, 250f), Offset(centerX, 550f)) }
        rule.waitForIdle()
    }

    /** Turns to newer messages. */
    private fun on() {
        rule.onRoot().performTouchInput { swipe(Offset(centerX, 550f), Offset(centerX, 250f)) }
        rule.waitForIdle()
    }

    private fun shown(text: String) = runCatching { rule.onNodeWithText(text).assertIsDisplayed() }.isSuccess
    private fun top(text: String) = rule.onNodeWithText(text).getUnclippedBoundsInRoot().top.value

    @Test fun opensAtTheNewest() {
        open()
        assertTrue(shown("Nachricht 40"))
        assertTrue(!shown("Nachricht 20"))
    }

    @Test fun opensAtWhatIsNew() {
        ui = ui.copy(entries = ui.entries.toMutableList().apply { add(20, Entry.Unread) })
        place.show(Entry.Unread.key)
        open()
        // The line is at the very top, the first new message below it.
        assertTrue("${top("Neue Nachrichten")}", top("Neue Nachrichten") in 70f..100f)
        assertTrue(shown("Nachricht 21"))
        assertTrue(!shown("Nachricht 40"))
    }

    @Test fun opensAtAMessage() {
        place.show(15L)
        open()
        assertTrue(shown("Nachricht 15"))
        assertTrue(top("Nachricht 15") > 70f)
    }

    @Test fun aTapOnAQuoteGoesToWhatItAnswers() {
        val answer = Entry.Message(MessageUi(41, mine = false, text = TextUi("Gern"), quote = QuoteUi("Du", "Nachricht 15"), time = "09:13"))
        ui = ui.copy(entries = listOf(answer) + ui.entries)
        open()
        assertTrue(!shown("Nachricht 15"))
        // All of the conversation is there already, so nothing but the place changes.
        rule.onNodeWithText("Du: Nachricht 15", substring = true, useUnmergedTree = true).performClick()
        rule.waitForIdle()
        assertTrue(shown("Nachricht 15"))
        assertTrue(top("Nachricht 15") > 70f)
        // From there it goes on as before, and the same way a second time.
        repeat(8) { on() }
        assertTrue(shown("Gern"))
        rule.onNodeWithText("Du: Nachricht 15", substring = true, useUnmergedTree = true).performClick()
        rule.waitForIdle()
        assertTrue(shown("Nachricht 15"))
    }

    @Test fun whatIsNewComesIntoViewAtTheEnd() {
        open()
        ui = ui.copy(entries = listOf(message(41)) + ui.entries)
        rule.waitForIdle()
        assertTrue(shown("Nachricht 41"))
    }

    @Test fun readingBackIsNotDisturbedButOwnMessagesAreShown() {
        open()
        back()
        assertTrue(!shown("Nachricht 40"))
        val kept = (1L..40L).first { shown("Nachricht $it") }
        val before = top("Nachricht $kept")
        ui = ui.copy(entries = listOf(message(41)) + ui.entries)
        rule.waitForIdle()
        assertTrue(!shown("Nachricht 41"))
        assertEquals(before, top("Nachricht $kept"), 0.1f)
        ui = ui.copy(entries = listOf(message(42, mine = true)) + ui.entries)
        rule.waitForIdle()
        assertTrue(shown("Nachricht 42"))
    }

    @Test fun olderMessagesAreAskedForInTime() {
        ui = ui.copy(more = true)
        open()
        assertEquals(0, asked)
        repeat(6) { back() }
        assertTrue(asked > 0)
    }
}
