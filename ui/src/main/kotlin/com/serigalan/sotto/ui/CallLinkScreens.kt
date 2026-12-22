// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.serigalan.kompakt.kit.ActionRow
import com.serigalan.kompakt.kit.Glyphs
import com.serigalan.kompakt.kit.InputField
import com.serigalan.kompakt.kit.MenuRow
import com.serigalan.kompakt.kit.PagedList
import com.serigalan.kompakt.kit.PrimaryButton
import com.serigalan.kompakt.kit.SecondaryButton
import com.serigalan.kompakt.kit.SwitchRow
import com.serigalan.kompakt.kit.acrossPage
import com.serigalan.kompakt.kit.rememberPagedState

/** A link in the list, by its place there. */
@Immutable
data class CallLinkLine(val name: String, val detail: String)

/** Our links to calls, and those of others we used; before them the ways to more. */
@Composable
fun CallLinksScreen(links: List<CallLinkLine>, onBack: () -> Unit, onNew: () -> Unit, onEnter: () -> Unit, onOpen: (Int) -> Unit) {
    Screen(stringResource(R.string.call_links), onBack) {
        Rows(links.size + 2) { i ->
            when (i) {
                0 -> ActionRow(stringResource(R.string.call_link_new), onNew, Glyphs.Add)
                1 -> MenuRow(stringResource(R.string.call_link_open), onEnter)
                else -> links[i - 2].let { MenuRow(it.name, { onOpen(i - 2) }, it.detail) }
            }
        }
    }
}

@Composable
fun NewCallLinkScreen(save: SaveUi, onBack: () -> Unit, onCreate: (name: String, asks: Boolean) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var asks by rememberSaveable { mutableStateOf(true) }
    Screen(stringResource(R.string.call_link_new), onBack) {
        PagedList(rememberPagedState(), inset = false) {
            InputField(stringResource(R.string.call_name_optional), name, { name = it.take(LONGEST_CALL_NAME) }, capitalization = KeyboardCapitalization.Sentences, enabled = !save.busy)
            SwitchRow(stringResource(R.string.call_link_asks), asks, { asks = it })
            SaveButton(save, true, stringResource(R.string.create)) { onCreate(name.trim(), asks) }
        }
    }
}

/** For a link that is not in a message. */
@Composable
fun EnterCallLinkScreen(link: String, save: SaveUi, onLink: (String) -> Unit, onBack: () -> Unit, onPaste: () -> Unit, onOpen: () -> Unit) {
    Screen(stringResource(R.string.call_link_open), onBack) {
        PagedList(rememberPagedState(), inset = false) {
            InputField(null, link, onLink, hint = "https://signal.link/call/…", keyboardType = KeyboardType.Uri, autoCorrect = false, wrap = true, onImeAction = onOpen)
            save.trouble?.let { FormText(it, strong = true) }
            Row(Modifier.acrossPage(), Arrangement.spacedBy(8.dp)) {
                SecondaryButton(stringResource(R.string.paste), onPaste, Modifier.weight(1f))
                PrimaryButton(stringResource(R.string.open), onOpen, Modifier.weight(1f), enabled = link.isNotBlank() && !save.busy)
            }
        }
    }
}

@Immutable
data class CallLinkUi(
    val name: String,
    /** Whether one has to be let in, and how many are there. */
    val state: String,
    val asks: Boolean,
    /** Ours, so that it can be changed. */
    val ours: Boolean,
    /** Stands in the list. */
    val kept: Boolean,
)

open class CallLinkActions {
    open fun back() = Unit
    open fun join() = Unit
    open fun send() = Unit
    open fun share() = Unit
    open fun copy() = Unit
    open fun code() = Unit
    open fun rename() = Unit
    open fun asks(on: Boolean) = Unit
    open fun delete() = Unit
}

/** A link to a call: joining it, handing it on, and for its owner what holds for it. */
@Composable
fun CallLinkScreen(ui: CallLinkUi, on: CallLinkActions) {
    Screen(ui.name, on::back, ui.state) {
        Menu {
            action(if (ui.asks && !ui.ours) R.string.join_ask else R.string.join, Glyphs.Phone, on::join)
            page(R.string.call_link_send, onClick = on::send)
            page(R.string.share_link, onClick = on::share)
            action(R.string.copy, onClick = on::copy)
            page(R.string.link_code, onClick = on::code)
            if (ui.ours) {
                page(R.string.call_name, ui.name, on::rename)
                switch(R.string.call_link_asks, ui.asks, onChange = on::asks)
            }
            if (ui.kept) action(if (ui.ours) R.string.call_link_delete else R.string.call_link_forget, onClick = on::delete)
        }
    }
}

/** The longest name a call may have. */
const val LONGEST_CALL_NAME = 32
