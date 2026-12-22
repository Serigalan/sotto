// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import com.serigalan.kompakt.kit.EntryRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Six rows to a page, equally high, and the page is full: the rule for every list and menu. */
class RowsTest : ScreenTest() {
    private fun bounds(text: String) = rule.onNodeWithText(text).getUnclippedBoundsInRoot()

    private fun rows(count: Int) = show {
        Screen("Liste") { Rows(count) { i -> EntryRow("Zeile $i", if (i % 2 == 0) "mit zweiter Zeile" else null, onClick = {}) } }
    }

    private fun shown(count: Int) = (0 until count).count { i ->
        runCatching { rule.onNodeWithText("Zeile $i").assertExists() }.isSuccess
    }

    @Test fun sixRowsFillThePage() {
        rows(20)
        assertEquals(6, shown(20))
        val all = (0..5).map { bounds("Zeile $it") }
        assertEquals("starts below the header", 70f, all.first().top.value, 0.7f)
        assertEquals("ends with the screen", 533f, all.last().bottom.value, 0.7f)
        for ((above, below) in all.zipWithNext()) assertEquals(above.bottom.value, below.top.value, 0.01f)
        val heights = all.map { (it.bottom - it.top).value }
        assertTrue("equally high: $heights", heights.max() - heights.min() < 0.7f)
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
        assertEquals((533f - 70f) / 6, height.value, 0.7f)
    }
}
