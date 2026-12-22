// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.serigalan.kompakt.kit.rememberAsk
import com.serigalan.sotto.Page
import com.serigalan.sotto.Parts
import com.serigalan.sotto.core.Line
import com.serigalan.sotto.ui.ArchiveScreen
import com.serigalan.sotto.ui.ChatListActions
import com.serigalan.sotto.ui.ChatListScreen
import com.serigalan.sotto.ui.ChatListUi
import com.serigalan.sotto.ui.ChatMenuActions
import com.serigalan.sotto.ui.ChatMenuScreen
import com.serigalan.sotto.ui.ChatMenuUi
import com.serigalan.sotto.ui.R
import com.serigalan.sotto.ui.UnreadScreen
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** The ways that lead on from any list of chats. */
internal open class ChatWays(private val parts: Parts) : ChatListActions() {
    override fun open(chat: Long) = parts.nav.open(ChatPage(parts, chat))
    override fun menu(chat: Long) = parts.nav.open(ChatMenuPage(parts, chat))
}

/** The list of chats, the first page of the app. */
class ChatListPage(parts: Parts) : Page(parts) {
    private val ui = combine(parts.chatLines, parts.away, parts.signal.line, parts.choices, parts.signal.history) { lines, away, line, choices, history ->
        ChatListUi(
            chats = lines.list,
            archived = lines.archived.size,
            state = if (away) parts.words.text(R.string.connecting) else history?.let(parts.words::history),
            trouble = when (line) {
                Line.SIGNED_OUT -> parts.words.text(R.string.signed_out)
                Line.OUTDATED -> parts.words.text(R.string.outdated)
                else -> null
            },
            unreadButton = choices.unreadButton,
            unreadBefore = choices.unreadBefore,
        )
    }.held()

    override suspend fun ready() {
        ui.filterNotNull().first()
    }

    private val on = object : ChatWays(parts) {
        override fun unread() = nav.open(UnreadPage(parts))
        override fun archive() = nav.open(ArchivePage(parts))
        override fun search() = nav.open(SearchPage(parts))
        override fun create() = nav.open(ContactsPage(parts))
        override fun settings() = nav.open(SettingsPage(parts))
        override fun state() {
            if (parts.signal.history.value == null) nav.open(ConnectionPage(parts))
        }

        override fun trouble() = nav.open(if (parts.signal.line.value == Line.SIGNED_OUT) LinkPage(parts) else AboutPage(parts))
    }

    @Composable
    override fun Show() {
        val now by ui.collectAsStateWithLifecycle()
        ChatListScreen(now ?: return, on)
    }
}

class UnreadPage(parts: Parts) : Page(parts) {
    private val chats = parts.chatLines.map { lines -> lines.list.filter { it.unread } }.held()
    private val on = ChatWays(parts)

    override suspend fun ready() {
        chats.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val now by chats.collectAsStateWithLifecycle()
        UnreadScreen(now ?: return, on) { nav.back() }
    }
}

class ArchivePage(parts: Parts) : Page(parts) {
    private val chats = parts.chatLines.map { it.archived }.held()
    private val on = ChatWays(parts)

    override suspend fun ready() {
        chats.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val now by chats.collectAsStateWithLifecycle()
        ArchiveScreen(now ?: return, on) { nav.back() }
    }
}

/** What a long press on a chat offers. */
class ChatMenuPage(parts: Parts, private val chat: Long) : Page(parts) {
    private val ui = parts.chatLines.map { lines ->
        val archived = lines.archived.find { it.id == chat }
        (archived ?: lines.list.find { it.id == chat })?.let { ChatMenuUi(it.title, it.unread, it.pinned, archived != null) }
    }.held()

    override suspend fun ready() {
        ui.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val now by ui.collectAsStateWithLifecycle()
        val menu = now ?: return
        val ask = rememberAsk()
        val delete = parts.words.text(R.string.delete)
        val question = parts.words.text(R.string.ask_delete_chat)
        ChatMenuScreen(menu, object : ChatMenuActions() {
            private fun then(what: suspend () -> Unit) {
                parts.app.scope.launch { what() }
                nav.back()
            }

            override fun back() {
                nav.back()
            }

            override fun markUnread(unread: Boolean) = then { parts.engine.chatting.markUnread(chat, unread) }
            override fun pin(pinned: Boolean) = then { parts.engine.chatting.pin(chat, pinned) }
            override fun archive(archived: Boolean) = then { parts.engine.chatting.archive(chat, archived) }
            override fun delete() = ask(question, delete, menu.title) { then { parts.engine.chatting.clear(chat) } }
        })
    }
}
