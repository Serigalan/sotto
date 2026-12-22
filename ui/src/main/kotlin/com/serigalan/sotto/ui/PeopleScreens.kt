// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.serigalan.kompakt.kit.EmptyState
import com.serigalan.kompakt.kit.EntryRow
import com.serigalan.kompakt.kit.MenuRow
import com.serigalan.kompakt.kit.Paper
import com.serigalan.kompakt.kit.SearchHeader
import com.serigalan.kompakt.kit.SearchPill

/** Someone in a list of people, with the number or the username by which one knows them apart. */
@Immutable
data class ContactUi(val id: Long, val name: String, val detail: String?)

/** Whom to write to. */
@Composable
fun ContactsScreen(people: List<ContactUi>, search: String, onSearch: (String) -> Unit, onBack: () -> Unit, onOpen: (Long) -> Unit) {
    Screen(stringResource(R.string.new_message), onBack) {
        Column {
            SearchPill(search, onSearch, stringResource(R.string.name_or_number), Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp))
            Box(Modifier.weight(1f)) {
                // Another search starts on its first page again.
                key(search) {
                    if (people.isEmpty()) EmptyState(stringResource(if (search.isEmpty()) R.string.no_contacts else R.string.nothing_found))
                    else Rows(people.size, { people[it].id }) { i -> EntryRow(people[i].name, people[i].detail) { onOpen(people[i].id) } }
                }
            }
        }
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

@Immutable
data class ChatDetailsUi(
    val title: String,
    /** For a group how many are in it, for a person the number. */
    val subtitle: String?,
    val muted: Boolean,
    val pinned: Boolean,
    val archived: Boolean,
    /** How long messages stay, and whether that can be changed here. Null while they stay for good. */
    val timer: String?,
    val canSetTimer: Boolean,
    val members: Int = 0,
)

open class ChatDetailsActions {
    open fun back() = Unit
    open fun mute(on: Boolean) = Unit
    open fun pin(on: Boolean) = Unit
    open fun archive(on: Boolean) = Unit
    open fun timer(on: Boolean) = Unit
    open fun duration() = Unit
    open fun members() = Unit
    open fun delete() = Unit
}

/** Everything about a chat but what is said in it. */
@Composable
fun ChatDetailsScreen(ui: ChatDetailsUi, on: ChatDetailsActions) {
    Screen(ui.title, on::back, ui.subtitle) {
        val people = stringResource(R.string.people_count, ui.members)
        Menu {
            if (ui.members > 0) page(R.string.members, people, on::members)
            switch(R.string.mute, ui.muted, onChange = on::mute)
            switch(R.string.pin, ui.pinned, onChange = on::pin)
            switch(R.string.archive, ui.archived, onChange = on::archive)
            if (ui.canSetTimer) {
                switch(R.string.disappearing, ui.timer != null, onChange = on::timer)
                if (ui.timer != null) page(R.string.duration, ui.timer, on::duration)
            } else if (ui.timer != null) fact(R.string.disappearing, ui.timer)
            action(R.string.delete_chat, onClick = on::delete)
        }
    }
}

/** How long messages stay: seconds and how they are called. */
@Composable
fun DurationScreen(choices: List<Pair<Long, String>>, chosen: Long, onBack: () -> Unit, onChoose: (Long) -> Unit) {
    Screen(stringResource(R.string.duration), onBack, stringResource(R.string.disappearing)) {
        Menu { for ((seconds, label) in choices) choice(label, seconds == chosen) { onChoose(seconds) } }
    }
}

@Composable
fun MembersScreen(people: List<ContactUi>, onBack: () -> Unit, onOpen: (Long) -> Unit) {
    Screen(stringResource(R.string.members), onBack) {
        Rows(people.size, { people[it].id }) { i -> EntryRow(people[i].name, people[i].detail) { onOpen(people[i].id) } }
    }
}
