// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import com.serigalan.kompakt.kit.EntryRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Seven rows to a page, equally high, and the page is full: the rule for every list and menu. A button below takes one. */
class RowsTest : ScreenTest() {
    private fun bounds(text: String) = rule.onNodeWithText(text).getUnclippedBoundsInRoot()

    private fun rows(count: Int, button: Boolean = false) = show {
        Screen("Liste", foot = if (button) ({ FootButton("Weiter", {}) }) else null) {
            Rows(count) { i -> EntryRow("Zeile $i", if (i % 2 == 0) "mit zweiter Zeile" else null, onClick = {}) }
        }
    }

    private val row = (533f - 70f) / 7

    private fun shown(count: Int) = (0 until count).count { i ->
        runCatching { rule.onNodeWithText("Zeile $i").assertExists() }.isSuccess
    }

    @Test fun sevenRowsFillThePage() {
        rows(20)
        assertEquals(7, shown(20))
        val all = (0..6).map { bounds("Zeile $it") }
        assertEquals("starts below the header", 70f, all.first().top.value, 0.7f)
        assertEquals("ends with the screen", 533f, all.last().bottom.value, 0.7f)
        for ((above, below) in all.zipWithNext()) assertEquals(above.bottom.value, below.top.value, 0.01f)
        val heights = all.map { (it.bottom - it.top).value }
        assertTrue("equally high: $heights", heights.max() - heights.min() < 0.7f)
        assertEquals(row, heights.first(), 0.7f)
    }

    @Test fun aButtonBelowTakesTheRoomOfARow() {
        rows(20, button = true)
        assertEquals(6, shown(20))
        val all = (0..5).map { bounds("Zeile $it") }
        for (it in all) assertEquals(row, (it.bottom - it.top).value, 0.7f)
        val button = bounds("Weiter")
        assertTrue("below the rows: ${button.top}", button.top.value >= all.last().bottom.value)
        assertTrue("within the last seventh: ${button.bottom}", button.bottom.value <= 533f)
    }

    @Test fun fewRowsAreAsHighAsMany() {
        rows(20)
        val many = bounds("Zeile 0").run { bottom - top }
        rows(2)
        val few = bounds("Zeile 0").run { bottom - top }
        assertEquals(many.value, few.value, 0.7f)
        assertTrue(bounds("Zeile 1").bottom < 300.dp)
    }

    @Test fun menusFollowTheSameRule() {
        show { SettingsScreen({}, {}, {}, {}, {}, {}, {}, {}, {}) }
        val height = bounds("Konto").run { bottom - top }
        assertEquals(row, height.value, 0.7f)
    }
}
