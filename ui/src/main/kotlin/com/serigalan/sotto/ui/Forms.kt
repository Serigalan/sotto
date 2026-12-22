// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.serigalan.kompakt.kit.EmptyState
import com.serigalan.kompakt.kit.InputField
import com.serigalan.kompakt.kit.KitType
import com.serigalan.kompakt.kit.PageText
import com.serigalan.kompakt.kit.PagedList
import com.serigalan.kompakt.kit.PrimaryButton
import com.serigalan.kompakt.kit.SearchPill
import com.serigalan.kompakt.kit.acrossPage
import com.serigalan.kompakt.kit.rememberPagedState
import com.serigalan.kompakt.kit.rowEnd

/** What saving something says: nothing yet, that it is under way, or why it did not work. */
@Immutable
data class SaveUi(val busy: Boolean = false, val trouble: String? = null)

/** A few words in a form. */
@Composable
internal fun FormText(text: String, strong: Boolean = false) =
    PageText(AnnotatedString(text), if (strong) KitType.LabelSmall else KitType.BodySmall, Modifier.padding(start = 16.dp, end = rowEnd(), top = 8.dp), paged = false)

/** The button below the fields of a form, and above it why it did not work the last time. */
@Composable
internal fun SaveButton(save: SaveUi, enabled: Boolean, label: String = stringResource(R.string.save), busy: String = stringResource(R.string.saving), onSave: () -> Unit) {
    save.trouble?.let { FormText(it, strong = true) }
    PrimaryButton(if (save.busy) busy else label, onSave, Modifier.acrossPage(), enabled = enabled && !save.busy)
}

/** A single text to be changed, such as the name of a group. A [long] one has several lines. */
@Composable
fun EditTextScreen(
    title: String, subtitle: String?, value: String, most: Int, save: SaveUi, onBack: () -> Unit, onSave: (String) -> Unit,
    hint: String? = null, long: Boolean = false, needed: Boolean = false, label: String = stringResource(R.string.save),
) {
    var text by rememberSaveable { mutableStateOf(value) }
    Screen(title, onBack, subtitle) {
        PagedList(rememberPagedState(), inset = false) {
            InputField(
                null, text, { text = it.take(most) }, hint = hint, singleLine = !long, wrap = true, capitalization = KeyboardCapitalization.Sentences,
                autoFocus = value.isEmpty(), enabled = !save.busy,
            )
            SaveButton(save, text.trim() != value.trim() && (!needed || text.isNotBlank()), label) { onSave(text.trim()) }
        }
    }
}

/** A list that is narrowed by what is typed above it. Another search starts on its first page again. */
@Composable
internal fun Searched(
    search: String, onSearch: (String) -> Unit, hint: String, count: Int, empty: String, key: (Int) -> Any, oneLine: Boolean = false, row: @Composable (Int) -> Unit,
) {
    Column {
        SearchPill(search, onSearch, hint, Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp))
        Box(Modifier.weight(1f)) {
            key(search) { if (count == 0) EmptyState(empty) else Rows(count, key, oneLine = oneLine, row = row) }
        }
    }
}
