// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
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
import com.serigalan.kompakt.kit.RowList
import com.serigalan.kompakt.kit.RowListScope
import com.serigalan.kompakt.kit.RowPagerState
import com.serigalan.kompakt.kit.SwitchRow
import com.serigalan.kompakt.kit.backAction
import com.serigalan.kompakt.kit.rememberRowPagerState

/** Every list and every menu shows this many rows to a page, all equally high, so that they fill it exactly. */
const val ROWS = 6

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
        Box(Modifier.weight(1f)) { content() }
        foot?.invoke()
    }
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
) = PagedRows(count, rowHeight = if (oneLine) 46.dp else 72.dp, state = state, rows = ROWS, key = key, onBefore = onBefore, onAfter = onAfter, row = row)

/** A page of settings or of things to do. There are no headings: what belongs together gets a page of its own. */
@Composable
fun Menu(state: RowPagerState = rememberRowPagerState(), content: MenuScope.() -> Unit) =
    RowList(state = state, rows = ROWS) { MenuScope(this).content() }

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
