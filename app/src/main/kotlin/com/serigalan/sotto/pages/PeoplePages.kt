// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.serigalan.sotto.Page
import com.serigalan.sotto.Parts
import com.serigalan.sotto.core.Wanted
import com.serigalan.sotto.core.chatWith
import com.serigalan.sotto.store.SottoDb
import com.serigalan.sotto.store.Table
import com.serigalan.sotto.ui.ContactUi
import com.serigalan.sotto.ui.ContactsScreen
import com.serigalan.sotto.ui.FoundMessagesScreen
import com.serigalan.sotto.ui.FoundUi
import com.serigalan.sotto.ui.HitUi
import com.serigalan.sotto.ui.R
import com.serigalan.sotto.ui.SearchScreen
import com.serigalan.sotto.ui.countryOf
import com.serigalan.sotto.ui.internationalNumber
import com.serigalan.sotto.ui.systemCountry
import com.serigalan.sotto.words.Names
import com.serigalan.sotto.words.Words
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch

/** For LIKE, in which some signs stand for others. */
internal fun String.plain(): String = replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

/** The digits of a number that is looked for, however it is written; what cannot be found if there are none. */
internal fun String.digits(): String = filter(Char::isDigit).trimStart('0').ifEmpty { "none" }

/** Opens the chat with someone; from there it goes back to the list of chats, or with [above] to the page that led to it. */
internal suspend fun openChatWith(parts: Parts, person: Long, above: Boolean = false) {
    val chat = parts.store.write { chatWith(person) }
    if (above) parts.nav.open(ChatPage(parts, chat)) else parts.nav.openChat(chat)
}

/** Whom to write to: the notes to oneself, everyone known, and whoever else is found by the number or username typed. */
@OptIn(ExperimentalCoroutinesApi::class)
class ContactsPage(parts: Parts) : Page(parts) {
    private class Listed(val people: List<ContactUi>, val other: Wanted?)

    private val search = MutableStateFlow("")
    private val listed = search.flatMapLatest { typed ->
        val text = typed.trim()
        parts.live(Table.PERSON) { words ->
            val self = Names(this, words).self
            val notes = listOf(ContactUi(self, words.text(R.string.note_to_self), null)).filter { it.name.contains(text, ignoreCase = true) }
            if (text.isEmpty()) return@live Listed(notes + personQueries.contacts(self).executeAsList().map { ContactUi(it.id, it.name, detail(it.number, it.username, words)) }, null)
            val found = personQueries.named(self, text.plain(), text.digits()).executeAsList().filter { it.known }
            val other = wantedBy(text)?.takeIf { wanted -> found.none { wanted.isOf(it.number, it.username) } }
            Listed(notes + found.map { ContactUi(it.id, it.name, detail(it.number, it.username, words)) }, other)
        }
    }.held()

    override suspend fun ready() {
        listed.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val now by listed.collectAsStateWithLifecycle()
        val text by search.collectAsStateWithLifecycle()
        val (people, other) = now?.run { people to other } ?: return
        ContactsScreen(people, other?.called(parts.words), text, { search.value = it }, { nav.back() }, { other?.let { nav.open(SomeonePage(parts, it)) } }) {
            scope.launch { openChatWith(parts, it) }
        }
    }
}

private val USERNAME = Regex("""@?([A-Za-z_][A-Za-z0-9_]{2,31}\.\d{2,9})""")
private val NUMBER = Regex("""[+(]?[0-9][0-9 ()/.-]*""")

/** The fewest digits that may already be a whole number. */
private const val SHORTEST_NUMBER = 6

/** Who could be meant by what was typed into a search, as far as Signal can be asked for them. */
internal fun wantedBy(typed: String): Wanted? {
    USERNAME.matchEntire(typed)?.let { return Wanted.Username(it.groupValues[1]) }
    if (!NUMBER.matches(typed) || typed.count(Char::isDigit) < SHORTEST_NUMBER) return null
    val here = systemCountry()
    return internationalNumber(typed, countryOf(typed, here) ?: here)?.let { Wanted.Number(it) }
}

private fun Wanted.isOf(number: String?, username: String?): Boolean = when (this) {
    is Wanted.Number -> this.number == number
    is Wanted.Username -> name.equals(username, ignoreCase = true)
    is Wanted.Link -> false
}

/** As it is shown; a link says nothing to people. */
internal fun Wanted.called(words: Words): String? = when (this) {
    is Wanted.Number -> words.number(number)
    is Wanted.Username -> name
    is Wanted.Link -> null
}

internal fun detail(number: String?, username: String?, words: Words): String? = number?.let(words::number) ?: username

/** Looks for chats, people and messages. */
@OptIn(ExperimentalCoroutinesApi::class)
class SearchPage(parts: Parts) : Page(parts) {
    private val search = MutableStateFlow("")
    private val found = search.flatMapLatest { text ->
        parts.live(Table.PERSON, Table.GRP, Table.CHAT, Table.MESSAGE) { words -> if (text.isBlank()) null else find(text.trim(), words) }
    }.held()

    /** What the rows stand for: a chat by its id, or someone without one, whose id is taken negative. */
    private fun SottoDb.find(text: String, words: Words): FoundUi {
        val names = Names(this, words)
        val chats = chatQueries.overview().executeAsList().map { it to names.chat(it.person, it.title) }.filter { (_, title) -> title.contains(text, ignoreCase = true) }
        val with = chats.mapNotNullTo(HashSet()) { (chat, _) -> chat.person }
        val people = personQueries.named(names.self, text.plain(), text.digits()).executeAsList().filter { it.id !in with }
        return FoundUi(
            chats.map { (chat, title) -> ContactUi(chat.id, title, if (chat.grp != null) words.text(R.string.group) else null) } +
                people.map { ContactUi(-it.id, it.name, detail(it.number, it.username, words)) },
            hits(text, MOST).size,
        )
    }

    @Composable
    override fun Show() {
        val text by search.collectAsStateWithLifecycle()
        val now by found.collectAsStateWithLifecycle()
        SearchScreen(text, now, { search.value = it }, { nav.back() }, { nav.open(FoundPage(parts, text.trim())) }) { id ->
            if (id >= 0) nav.open(ChatPage(parts, id)) else scope.launch { openChatWith(parts, -id, above = true) }
        }
    }
}

private const val MOST = 300L

private class Hit(val message: Long, val chat: Long, val at: Long)

/** The messages that hold a text, the latest first. */
private fun SottoDb.hits(text: String, most: Long): List<Hit> =
    if (text.length >= 3) messageQueries.find("\"" + text.replace("\"", "\"\"") + "\"", most).executeAsList().map { Hit(it.id, it.chat, it.sent_at) }
    else messageQueries.findShort(5_000, text.plain(), most).executeAsList().map { Hit(it.id, it.chat, it.sent_at) }

class FoundPage(parts: Parts, private val search: String) : Page(parts) {
    private val hits = parts.live(Table.MESSAGE) { words ->
        val names = Names(this, words)
        hits(search, MOST).mapNotNull { hit ->
            val chat = chatQueries.row(hit.chat).executeAsOneOrNull() ?: return@mapNotNull null
            HitUi(hit.message, hit.chat, names.chat(chat.person, chat.title), around(summaryOf(hit.message, words, names)), words.times.short(hit.at))
        }
    }.held()

    /** Where in a long text it was found, so that the row shows it. */
    private fun around(text: String): String {
        val at = text.indexOf(search, ignoreCase = true)
        if (at < 20) return text
        val from = text.lastIndexOf(' ', at - 8).coerceAtLeast(0)
        return "…" + text.substring(from).trimStart()
    }

    override suspend fun ready() {
        hits.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val now by hits.collectAsStateWithLifecycle()
        FoundMessagesScreen(search, now ?: return, { nav.back() }) { nav.open(ChatPage(parts, it.chat, at = it.message)) }
    }
}
