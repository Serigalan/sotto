// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.serigalan.kompakt.kit.EntryRow
import com.serigalan.kompakt.kit.InputField
import com.serigalan.kompakt.kit.MenuRow
import com.serigalan.kompakt.kit.PagedList
import com.serigalan.kompakt.kit.PrimaryButton
import com.serigalan.kompakt.kit.SwitchRow
import com.serigalan.kompakt.kit.rememberPagedState

/** The options of a poll with how many chose each; each leads to who they are. */
@Immutable
data class VotesUi(val question: String, val ended: Boolean, val options: List<Option>, val canEnd: Boolean) {
    @Immutable
    data class Option(val text: String, val voters: List<String>, /** Chosen most. */ val leads: Boolean)
}

@Composable
fun VotesScreen(ui: VotesUi, onBack: () -> Unit, onOption: (Int) -> Unit, onEnd: () -> Unit) {
    Screen(stringResource(if (ui.ended) R.string.poll_result else R.string.poll_details), onBack, ui.question) {
        Menu {
            ui.options.forEachIndexed { i, option ->
                row(i) {
                    val count = option.voters.size
                    val votes = if (count == 0) stringResource(R.string.poll_no_votes) else pluralStringResource(R.plurals.poll_count, count, count)
                    val detail = if (option.leads) stringResource(R.string.poll_leads, votes) else votes
                    if (count == 0) EntryRow(option.text, detail) else MenuRow(option.text, { onOption(i) }, detail)
                }
            }
            if (ui.canEnd) action(R.string.poll_end, onClick = onEnd)
        }
    }
}

/** Who chose an option. */
@Composable
fun VotersScreen(option: VotesUi.Option, onBack: () -> Unit) {
    Screen(option.text, onBack, pluralStringResource(R.plurals.poll_count, option.voters.size, option.voters.size)) {
        Rows(option.voters.size) { i -> EntryRow(option.voters[i]) }
    }
}

/** A question to the group with up to ten options; there is always one more empty line until then. */
@Composable
fun NewPollScreen(onBack: () -> Unit, onSend: (question: String, options: List<String>, several: Boolean) -> Unit) {
    var question by rememberSaveable { mutableStateOf("") }
    var options by rememberSaveable { mutableStateOf(listOf("", "")) }
    var several by rememberSaveable { mutableStateOf(false) }
    val given = options.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    val ready = question.isNotBlank() && given.size >= 2
    Screen(stringResource(R.string.poll_new), onBack, foot = {
        PrimaryButton(stringResource(R.string.send), { onSend(question.trim(), given, several) }, Modifier.fillMaxWidth().padding(16.dp), enabled = ready)
    }) {
        PagedList(rememberPagedState(), inset = false) {
            InputField(
                stringResource(R.string.poll_question), question, { question = it.take(MOST_LETTERS) }, capitalization = KeyboardCapitalization.Sentences,
                imeAction = ImeAction.Next, wrap = true, autoFocus = true,
            )
            options.forEachIndexed { i, option ->
                InputField(
                    stringResource(R.string.poll_option, i + 1), option, { text ->
                        options = options.toMutableList().apply {
                            set(i, text.take(MOST_LETTERS))
                            if (last().isNotBlank() && size < MOST_OPTIONS) add("")
                        }
                    }, capitalization = KeyboardCapitalization.Sentences,
                )
            }
            SwitchRow(stringResource(R.string.poll_multiple), several, { several = it })
        }
    }
}

private const val MOST_LETTERS = 100
private const val MOST_OPTIONS = 10
