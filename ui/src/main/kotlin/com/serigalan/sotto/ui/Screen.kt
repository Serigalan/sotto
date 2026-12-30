// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.serigalan.kompakt.kit.ActionRow
import com.serigalan.kompakt.kit.ChoiceRow
import com.serigalan.kompakt.kit.EntryRow
import com.serigalan.kompakt.kit.Header
import com.serigalan.kompakt.kit.HeaderAction
import com.serigalan.kompakt.kit.MenuRow
import com.serigalan.kompakt.kit.PagedRows
import com.serigalan.kompakt.kit.Paper
import com.serigalan.kompakt.kit.PrimaryButton
import com.serigalan.kompakt.kit.RowList
import com.serigalan.kompakt.kit.RowListScope
import com.serigalan.kompakt.kit.RowPagerState
import com.serigalan.kompakt.kit.SwitchRow
import com.serigalan.kompakt.kit.backAction
import com.serigalan.kompakt.kit.rememberRowPagerState

/**
 * So many rows fit below the header. Every row of a list or a menu is that high on every screen: where a button
 * or a search field takes room, fewer rows are shown, not lower ones.
 */
const val ROWS = 7

/** The height of a row in pixels, as [Screen] works it out; null outside one. */
private val LocalRow = compositionLocalOf<Int?> { null }

/** Whether the keyboard is up: the rows then make do with what it leaves. */
private val LocalTyping = compositionLocalOf { false }

/** Header, content and, where there is one, a [foot] that stays in its place. Every screen is made with it. */
@Composable
fun Screen(
    title: String,
    onBack: (() -> Unit)? = null,
    subtitle: String? = null,
    actions: List<HeaderAction> = emptyList(),
    onTitle: (() -> Unit)? = null,
    foot: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxSize().background(Paper)) {
        Header(title, subtitle, onBack?.let { backAction(it) }, actions, onTitle)
        BoxWithConstraints(Modifier.weight(1f)) {
            val density = LocalDensity.current
            // The keyboard takes from the bottom what the system bars do not take already.
            val keyboard = (WindowInsets.ime.getBottom(density) - WindowInsets.systemBars.getBottom(density)).coerceAtLeast(0)
            CompositionLocalProvider(LocalRow provides (constraints.maxHeight + keyboard) / ROWS, LocalTyping provides (keyboard > 0)) {
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f)) { content() }
                    foot?.invoke()
                }
            }
        }
    }
}

/** A button below a list or a menu. It takes the room of one row, so that the rows above keep their height. */
@Composable
fun FootButton(label: String, onClick: () -> Unit, enabled: Boolean = true) {
    val row = LocalRow.current
    Box(Modifier.fillMaxWidth().then(if (row != null) Modifier.heightPx(row) else Modifier.padding(vertical = 8.dp)).padding(horizontal = 16.dp), Alignment.Center) {
        PrimaryButton(label, onClick, Modifier.fillMaxWidth(), enabled = enabled)
    }
}

/**
 * Room for as many whole rows as fit, each as high as a row is on every screen. What is left over by a button or a
 * search field stays free below them. While the keyboard is up the kit decides, as there is little room then.
 */
@Composable
private fun RowRoom(list: @Composable (rows: Int) -> Unit) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val row = LocalRow.current
    if (row == null || LocalTyping.current || !constraints.hasBoundedHeight) return@BoxWithConstraints list(ROWS)
    val height = constraints.maxHeight
    val rows = (height / row).coerceAtLeast(1)
    // A few pixels left over by the division go to the rows, one each.
    val room = if (height - rows * row <= rows) height else rows * row
    Box(Modifier.fillMaxWidth().heightPx(room)) { list(rows) }
}

/** Exactly [px] pixels high. */
private fun Modifier.heightPx(px: Int): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints.copy(minHeight = px, maxHeight = px))
    layout(placeable.width, px) { placeable.place(0, 0) }
}

/** A list of one kind of thing, such as chats or people. Rows of only [oneLine] may get lower where there is little room. */
@Composable
fun Rows(
    count: Int,
    key: (Int) -> Any = { it },
    state: RowPagerState = rememberRowPagerState(),
    onBefore: (() -> Unit)? = null,
    onAfter: (() -> Unit)? = null,
    oneLine: Boolean = false,
    row: @Composable (Int) -> Unit,
) = RowRoom { rows -> PagedRows(count, rowHeight = if (oneLine) 46.dp else 72.dp, state = state, rows = rows, key = key, onBefore = onBefore, onAfter = onAfter, row = row) }

/** A page of settings or of things to do. There are no headings: what belongs together gets a page of its own. */
@Composable
fun Menu(state: RowPagerState = rememberRowPagerState(), content: MenuScope.() -> Unit) =
    RowRoom { rows -> RowList(state = state, rows = rows) { MenuScope(this).content() } }

class MenuScope internal constructor(private val list: RowListScope) {
    fun row(key: Any, content: @Composable () -> Unit) = list.row(key, content)

    /** The way to another page; [detail] says how things are set there. */
    fun page(@StringRes label: Int, detail: String? = null, onClick: () -> Unit) =
        row(label) { MenuRow(stringResource(label), onClick, detail) }

    /** Something to do. */
    fun action(@StringRes label: Int, icon: ImageVector? = null, onClick: () -> Unit) =
        row(label) { ActionRow(stringResource(label), onClick, icon) }

    fun switch(@StringRes label: Int, on: Boolean, detail: String? = null, onChange: (Boolean) -> Unit) =
        row(label) { SwitchRow(stringResource(label), on, onChange, detail) }

    /** One of several, of which only one holds. */
    fun choice(label: String, chosen: Boolean, onChoose: () -> Unit) = row(label) { ChoiceRow(label, chosen, onChoose) }

    /** Something to know that is not changed here. */
    fun fact(@StringRes label: Int, value: String) = row(label) { EntryRow(stringResource(label), value) }
}
