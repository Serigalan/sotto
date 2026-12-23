// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.serigalan.kompakt.kit.CheckRow
import com.serigalan.kompakt.kit.EmptyState
import com.serigalan.kompakt.kit.EntryRow
import com.serigalan.kompakt.kit.MenuRow
import com.serigalan.kompakt.kit.Paper
import com.serigalan.kompakt.kit.PrimaryButton
import com.serigalan.kompakt.kit.SearchHeader

/** Someone in a list of people, with the number or the username by which one knows them apart. */
@Immutable
data class ContactUi(val id: Long, val name: String, val detail: String?)

/** Whom to write to. If what is typed reads as a number or a username of someone else, the last row looks for [other] on Signal. */
@Composable
fun ContactsScreen(people: List<ContactUi>, other: String?, search: String, onSearch: (String) -> Unit, onBack: () -> Unit, onOther: () -> Unit, onOpen: (Long) -> Unit) {
    Screen(stringResource(R.string.contacts), onBack) {
        Searched(
            search, onSearch, stringResource(R.string.name_or_number), people.size + if (other != null) 1 else 0,
            stringResource(if (search.isEmpty()) R.string.no_contacts else R.string.nothing_found), { people.getOrNull(it)?.id ?: "other" },
        ) { i ->
            val person = people.getOrNull(i)
            if (person != null) EntryRow(person.name, person.detail) { onOpen(person.id) } else EntryRow(other.orEmpty(), stringResource(R.string.find_on_signal), onClick = onOther)
        }
    }
}

/** Several people to be chosen at once, for a new group or for one that is there. */
@Composable
fun ChoosePeopleScreen(
    title: String, button: String, people: List<ContactUi>, chosen: Set<Long>, needed: Boolean, busy: Boolean, search: String, onSearch: (String) -> Unit,
    onBack: () -> Unit, onChoose: (Long, Boolean) -> Unit, onDone: () -> Unit,
) {
    Screen(title, onBack, if (chosen.isEmpty()) null else pluralStringResource(R.plurals.people_count, chosen.size, chosen.size), foot = {
        PrimaryButton(button, onDone, Modifier.fillMaxWidth().padding(16.dp), enabled = !busy && (chosen.isNotEmpty() || !needed))
    }) {
        Searched(
            search, onSearch, stringResource(R.string.name_or_number), people.size,
            stringResource(if (search.isEmpty()) R.string.no_contacts else R.string.nothing_found), { people[it].id }, oneLine = true,
        ) { i -> people[i].let { CheckRow(it.name, it.id in chosen, { on -> onChoose(it.id, on) }) } }
    }
}

@Immutable
data class FoundUi(val chats: List<ContactUi> = emptyList(), /** In how many messages it was found. */ val messages: Int = 0)

/** Looks for chats, people and messages. The messages have a page of their own, first in the list while there are any. */
@Composable
fun SearchScreen(search: String, found: FoundUi?, onSearch: (String) -> Unit, onBack: () -> Unit, onMessages: () -> Unit, onOpen: (Long) -> Unit) {
    Column(Modifier.fillMaxSize().background(Paper)) {
        SearchHeader(search, onSearch, stringResource(R.string.search), onBack, autoFocus = search.isEmpty())
        val messages = if ((found?.messages ?: 0) > 0) 1 else 0
        Box(Modifier.weight(1f)) {
            key(search) {
                if (found == null) Unit
                else if (found.chats.isEmpty() && messages == 0) EmptyState(stringResource(R.string.nothing_found))
                else Rows(found.chats.size + messages) { i ->
                    if (i < messages) MenuRow(stringResource(R.string.messages), onMessages, stringResource(R.string.found_in, found.messages))
                    else found.chats[i - messages].let { EntryRow(it.name, it.detail) { onOpen(it.id) } }
                }
            }
        }
    }
}

@Immutable
data class HitUi(val message: Long, val chat: Long, val title: String, val text: String, val time: String)

@Composable
fun FoundMessagesScreen(search: String, hits: List<HitUi>, onBack: () -> Unit, onOpen: (HitUi) -> Unit) {
    Screen(stringResource(R.string.messages), onBack, stringResource(R.string.searched_for, search)) {
        Rows(hits.size, { hits[it].message }) { i -> EntryRow(hits[i].title, hits[i].text, hits[i].time) { onOpen(hits[i]) } }
    }
}
