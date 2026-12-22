// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.mudita.mmd.components.text.TextMMD
import com.serigalan.kompakt.kit.EmptyState
import com.serigalan.kompakt.kit.EntryRow
import com.serigalan.kompakt.kit.InputField
import com.serigalan.kompakt.kit.KitType
import com.serigalan.kompakt.kit.MenuRow
import com.serigalan.kompakt.kit.PagedList
import com.serigalan.kompakt.kit.PrimaryButton
import com.serigalan.kompakt.kit.rememberPagedState

/** Both kinds of backups, each with how it is set, and what is needed to get one back. */
@Composable
fun BackupsScreen(local: String, cloud: String, /** Only the main device may have one with Signal. */ main: Boolean, onBack: () -> Unit, onLocal: () -> Unit, onCloud: () -> Unit, onRestore: () -> Unit, onKey: () -> Unit) {
    Screen(stringResource(R.string.backups), onBack) {
        val onlyMain = stringResource(R.string.cloud_only_main)
        Menu {
            page(R.string.local_backups, local, onLocal)
            if (main) page(R.string.cloud_backups, cloud, onCloud) else fact(R.string.cloud_backups, onlyMain)
            page(R.string.restore_backup, onClick = onRestore)
            page(R.string.show_key, onClick = onKey)
        }
    }
}

@Immutable
data class BackupUi(
    val on: Boolean,
    /** How often one is written, and from when on the next. */
    val every: String = "",
    /** When the last one was written, or why it was not. */
    val last: String = "",
    val writing: Boolean = false,
    /** Only for those on the phone: where they are, and how many are kept. */
    val folder: String? = null,
    val kept: Int? = null,
)

open class BackupActions {
    open fun back() = Unit
    open fun turn(on: Boolean) = Unit
    open fun every() = Unit
    open fun folder() = Unit
    open fun keep() = Unit
    open fun write() = Unit
}

/** One kind of backups. What there is to it is only shown while it is on. */
@Composable
fun BackupScreen(title: String, ui: BackupUi, on: BackupActions) {
    Screen(title, on::back) {
        val kept = ui.kept?.let { pluralStringResource(R.plurals.backups_kept, it, it) }
        val writing = stringResource(R.string.writing_backup)
        Menu {
            switch(R.string.backup, ui.on, onChange = on::turn)
            if (!ui.on) return@Menu
            page(R.string.backup_frequency, ui.every, on::every)
            if (ui.folder != null) page(R.string.backup_folder, ui.folder, on::folder)
            if (kept != null) page(R.string.backup_keep, kept, on::keep)
            fact(R.string.last_backup, ui.last)
            if (ui.writing) row("writing") { EntryRow(writing) } else action(R.string.create_backup, onClick = on::write)
        }
    }
}

/** One of several answers to a question a page asks, by its place among them. */
@Composable
fun ChoiceScreen(title: String, subtitle: String?, choices: List<String>, chosen: Int, onBack: () -> Unit, onChoose: (Int) -> Unit) {
    Screen(title, onBack, subtitle) {
        Menu { choices.forEachIndexed { i, label -> choice(label, i == chosen) { onChoose(i) } } }
    }
}

/** The recovery key: first what it is for, and the key itself only when it is asked for. */
@Composable
fun RecoveryKeyScreen(key: String?, onBack: () -> Unit) {
    var shown by rememberSaveable { mutableStateOf(false) }
    Screen(stringResource(R.string.recovery_key), onBack, foot = {
        if (key != null && !shown) PrimaryButton(stringResource(R.string.show_key), { shown = true }, Modifier.fillMaxWidth().padding(16.dp))
    }) {
        when {
            key == null -> EmptyState(stringResource(R.string.no_recovery_key))
            !shown -> TextMMD(stringResource(R.string.recovery_key_text), Modifier.padding(16.dp), style = KitType.Body)
            // Four rows of four groups, as Signal shows it.
            else -> Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                for (row in key.chunked(4).chunked(4)) Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                    for (group in row) TextMMD(group, style = KitType.BodyLarge.copy(fontFamily = FontFamily.Monospace))
                }
            }
        }
    }
}

/** Where a backup is to come from. */
@Composable
fun RestoreScreen(onBack: () -> Unit, onFolder: () -> Unit, onCloud: () -> Unit) {
    Screen(stringResource(R.string.restore_backup), onBack) {
        Menu {
            page(R.string.from_folder, onClick = onFolder)
            page(R.string.from_cloud, onClick = onCloud)
        }
    }
}

/** The backups in a folder by their times, the latest first. */
@Composable
fun FoundBackupsScreen(times: List<String>, onBack: () -> Unit, onOpen: (Int) -> Unit) {
    Screen(stringResource(R.string.choose_backup), onBack) {
        Rows(times.size) { i -> MenuRow(times[i], { onOpen(i) }) }
    }
}

/** Asks for the key of a backup that is not one of this account's current key. */
@Composable
fun EnterKeyScreen(time: String, save: SaveUi, onBack: () -> Unit, onRestore: (String) -> Unit) {
    var key by rememberSaveable { mutableStateOf("") }
    val signs = key.count(Char::isLetterOrDigit)
    Screen(stringResource(R.string.recovery_key), onBack, time) {
        PagedList(rememberPagedState(), inset = false) {
            FormText(stringResource(R.string.enter_key_text))
            InputField(
                null, key, { key = it.take(KEY + 40) }, singleLine = false, keyboardType = KeyboardType.Ascii, autoCorrect = false, enabled = !save.busy,
                capitalization = KeyboardCapitalization.None, textStyle = KitType.Body.copy(fontFamily = FontFamily.Monospace),
            )
            FormText(stringResource(R.string.key_length, signs, KEY))
            SaveButton(save, signs == KEY, stringResource(R.string.restore), stringResource(R.string.working)) { onRestore(key) }
        }
    }
}

/** How many letters and digits a recovery key has. */
private const val KEY = 64

/** What goes on, or how it ended; then with a button that leads on. */
@Composable
fun StepScreen(title: String, text: String, button: String? = null, onBack: (() -> Unit)? = null, onButton: () -> Unit = {}) {
    Screen(title, onBack, foot = {
        if (button != null) PrimaryButton(button, onButton, Modifier.fillMaxWidth().padding(16.dp))
    }) { Middle(text) }
}
