// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.serigalan.sotto.Page
import com.serigalan.sotto.Parts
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

/** Whom to write to. */
@OptIn(ExperimentalCoroutinesApi::class)
class ContactsPage(parts: Parts) : Page(parts) {
    private val search = MutableStateFlow("")
    private val people = search.flatMapLatest { text ->
        parts.live(Table.PERSON) { words ->
            val self = Names(this, words).self
            if (text.isBlank()) personQueries.contacts(self).executeAsList().map { ContactUi(it.id, it.name, detail(it.number, it.username, words)) }
            else personQueries.named(self, text.trim().plain(), text.digits()).executeAsList().filter { it.known }.map { ContactUi(it.id, it.name, detail(it.number, it.username, words)) }
        }
    }.held()

    override suspend fun ready() {
        people.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val now by people.collectAsStateWithLifecycle()
        val text by search.collectAsStateWithLifecycle()
        ContactsScreen(now ?: return, text, { search.value = it }, { nav.back() }) { scope.launch { openChatWith(parts, it) } }
    }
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
