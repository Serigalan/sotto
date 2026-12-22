// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

import com.serigalan.sotto.model.MENTION_MARK
import com.serigalan.sotto.model.Mention
import com.serigalan.sotto.model.TextSpan
import com.serigalan.sotto.model.TextStyle
import org.junit.Assert.assertEquals
import org.junit.Test

class TextsTest {
    private val names = mapOf(1L to "Ada Lovelace", 2L to "Ben")

    @Test fun namesStandWhereTheMarksWere() {
        val text = "Hallo $MENTION_MARK und $MENTION_MARK, kommt ihr?"
        val spelled = spelled(text, listOf(TextSpan(0, 5, TextStyle.BOLD), TextSpan(15, 5, TextStyle.ITALIC)), listOf(Mention(12, 1, 2), Mention(6, 1, 1)), names::getValue)
        assertEquals("Hallo @Ada Lovelace und @Ben, kommt ihr?", spelled.text)
        assertEquals(listOf("@Ada Lovelace", "@Ben"), spelled.names.map { spelled.text.substring(it.start, it.start + it.length) })
        assertEquals(listOf("Hallo", "kommt"), spelled.styles.map { spelled.text.substring(it.start, it.start + it.length) })
    }

    @Test fun mentionsOutsideTheTextAreLeftOut() {
        assertEquals("kurz", spelled("kurz", emptyList(), listOf(Mention(9, 1, 1)), names::getValue).text)
    }

    @Test fun writtenNamesBecomeMarksAgain() {
        val (text, mentions) = marked("  @Ada Lovelace und @Ben! ", listOf(Mention(2, 13, 1), Mention(20, 4, 2)))
        assertEquals("$MENTION_MARK und $MENTION_MARK!", text)
        assertEquals(listOf(Mention(0, 1, 1), Mention(6, 1, 2)), mentions)
        assertEquals("@Ada Lovelace und @Ben!", spelled(text, emptyList(), mentions, names::getValue).text)
    }
}
