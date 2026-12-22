// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.mudita.mmd.components.text.TextMMD
import com.serigalan.kompakt.kit.EmptyState
import com.serigalan.kompakt.kit.EntryRow
import com.serigalan.kompakt.kit.InputField
import com.serigalan.kompakt.kit.KitType
import com.serigalan.kompakt.kit.PagedList
import com.serigalan.kompakt.kit.SecondaryButton
import com.serigalan.kompakt.kit.acrossPage
import com.serigalan.kompakt.kit.rememberPagedState

/** What others see of us. */
@Immutable
data class ProfileUi(val name: String, val about: String, val username: String?, /** The username can be handed on as a link. */ val hasLink: Boolean)

@Composable
fun ProfileScreen(ui: ProfileUi, onBack: () -> Unit, onName: () -> Unit, onAbout: () -> Unit, onUsername: () -> Unit, onCode: () -> Unit) {
    Screen(stringResource(R.string.profile), onBack) {
        val nothing = stringResource(R.string.nothing_written)
        val none = stringResource(R.string.none)
        Menu {
            page(R.string.name, ui.name, onName)
            page(R.string.about_me, ui.about.ifEmpty { nothing }, onAbout)
            page(R.string.username, ui.username ?: none, onUsername)
            if (ui.hasLink) page(R.string.username_code, onClick = onCode)
        }
    }
}

/** The first name is needed, the last name is not. */
@Composable
fun NameScreen(given: String, family: String, save: SaveUi, onBack: () -> Unit, onSave: (String, String) -> Unit) {
    var first by rememberSaveable { mutableStateOf(given) }
    var last by rememberSaveable { mutableStateOf(family) }
    Screen(stringResource(R.string.name), onBack) {
        PagedList(rememberPagedState(), inset = false) {
            InputField(stringResource(R.string.first_name), first, { first = it.take(LONGEST_NAME) }, capitalization = KeyboardCapitalization.Words, enabled = !save.busy)
            InputField(stringResource(R.string.last_name), last, { last = it.take(LONGEST_NAME) }, capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done, enabled = !save.busy)
            SaveButton(save, first.isNotBlank() && (first.trim() != given || last.trim() != family)) { onSave(first.trim(), last.trim()) }
        }
    }
}

/** The username: a name, and behind the dot a number of at least two digits, which is picked when it is left empty. */
@Composable
fun UsernameScreen(current: String?, save: SaveUi, onBack: () -> Unit, onSave: (name: String, number: String) -> Unit, onDelete: () -> Unit) {
    var name by rememberSaveable { mutableStateOf(current?.substringBeforeLast('.').orEmpty()) }
    var number by rememberSaveable { mutableStateOf(current?.substringAfterLast('.', "").orEmpty()) }
    Screen(stringResource(R.string.username), onBack, current) {
        PagedList(rememberPagedState(), inset = false) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                InputField(
                    null, name, { name = it.filter { c -> c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_' }.take(32) }, Modifier.weight(1f),
                    hint = stringResource(R.string.username_name), keyboardType = KeyboardType.Ascii, autoCorrect = false, enabled = !save.busy,
                )
                TextMMD(".", Modifier.padding(bottom = 18.dp), style = KitType.Title)
                InputField(null, number, { number = it.filter(Char::isDigit).take(9) }, Modifier.width(112.dp), hint = "00", keyboardType = KeyboardType.Number, imeAction = ImeAction.Done, enabled = !save.busy)
            }
            FormText(stringResource(R.string.username_rules))
            val new = if (number.isEmpty()) name else "$name.$number"
            SaveButton(save, name.length >= 3 && new != current) { onSave(name, number) }
            if (current != null) SecondaryButton(stringResource(R.string.username_delete), onDelete, Modifier.acrossPage(), enabled = !save.busy)
        }
    }
}

/** Everyone and every group that is blocked. */
@Composable
fun BlockedScreen(blocked: List<ContactUi>, onBack: () -> Unit, onOpen: (ContactUi) -> Unit) {
    Screen(stringResource(R.string.blocked_people), onBack) {
        if (blocked.isEmpty()) EmptyState(stringResource(R.string.nobody_blocked))
        else Rows(blocked.size, { blocked[it].id }) { i -> EntryRow(blocked[i].name, blocked[i].detail) { onOpen(blocked[i]) } }
    }
}

/** The longest first or last name, and the longest text about oneself, that Signal's own apps take. */
private const val LONGEST_NAME = 26
const val LONGEST_ABOUT = 140

/** The same for what groups are called and what is said about them. */
const val LONGEST_GROUP_NAME = 32
const val LONGEST_DESCRIPTION = 480
