// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.res.stringResource
import com.serigalan.kompakt.kit.ConversationRow
import com.serigalan.kompakt.kit.EmptyState
import com.serigalan.kompakt.kit.FolderRow
import com.serigalan.kompakt.kit.Glyphs
import com.serigalan.kompakt.kit.HeaderAction
import com.serigalan.kompakt.kit.RowPagerState
import com.serigalan.kompakt.kit.StatusLine
import com.serigalan.kompakt.kit.rememberRowPagerState

/** A chat as a list shows it. */
@Immutable
data class ChatLine(
    val id: Long,
    val title: String,
    /** The last message in a few words. */
    val text: String,
    val time: String,
    val unread: Boolean = false,
    val pinned: Boolean = false,
)

@Immutable
data class ChatListUi(
    /** Pinned ones first. */
    val chats: List<ChatLine> = emptyList(),
    val archived: Int = 0,
    /** What goes on, such as "Connecting …"; it stands in the header, so that no row has to move. */
    val state: String? = null,
    /** What keeps Sotto from working until something is done about it. */
    val trouble: String? = null,
    /** Whether the header has a button for the unread chats. */
    val unreadButton: Boolean = false,
    /** Whether they lie before the first page. */
    val unreadBefore: Boolean = false,
) {
    val anyUnread: Boolean get() = chats.any { it.unread }
}

open class ChatListActions {
    open fun open(chat: Long) = Unit

    /** What can be done with a chat. */
    open fun menu(chat: Long) = Unit
    open fun unread() = Unit
    open fun archive() = Unit
    open fun search() = Unit
    open fun settings() = Unit
    open fun create() = Unit
    open fun state() = Unit
    open fun trouble() = Unit
}

/** The first page of the app. */
@Composable
fun ChatListScreen(ui: ChatListUi, on: ChatListActions, page: RowPagerState = rememberRowPagerState()) {
    val actions = buildList {
        if (ui.unreadButton) add(HeaderAction(Glyphs.Unread, stringResource(R.string.unread_chats), enabled = ui.anyUnread, onClick = on::unread))
        add(HeaderAction(Glyphs.Search, stringResource(R.string.search), onClick = on::search))
        add(HeaderAction(Glyphs.Settings, stringResource(R.string.settings), onClick = on::settings))
        add(HeaderAction(Glyphs.Add, stringResource(R.string.create), style = HeaderAction.Style.FILLED, onClick = on::create))
    }
    Screen(
        stringResource(R.string.chats),
        subtitle = ui.state,
        actions = actions,
        onTitle = if (ui.state != null) on::state else null,
        foot = ui.trouble?.let { { StatusLine(it, on::trouble) } },
    ) {
        if (ui.chats.isEmpty() && ui.archived == 0) EmptyState(stringResource(R.string.no_chats))
        else ChatRows(
            ui.chats, on::open, on::menu, page,
            onBefore = if (ui.unreadBefore && ui.anyUnread) on::unread else null,
            last = if (ui.archived > 0) ({ FolderRow(stringResource(R.string.archived), ui.archived.toString(), on::archive) }) else null,
        )
    }
}

/** The unread chats alone. Turning on past their end leads back, and so does having read them all. */
@Composable
fun UnreadScreen(chats: List<ChatLine>, on: ChatListActions, onBack: () -> Unit) {
    LaunchedEffect(chats.isEmpty()) { if (chats.isEmpty()) onBack() }
    Screen(stringResource(R.string.unread), onBack) {
        ChatRows(chats, on::open, on::menu, onAfter = onBack)
    }
}

@Composable
fun ArchiveScreen(chats: List<ChatLine>, on: ChatListActions, onBack: () -> Unit) {
    Screen(stringResource(R.string.archived), onBack) {
        if (chats.isEmpty()) EmptyState(stringResource(R.string.no_archived)) else ChatRows(chats, on::open, on::menu)
    }
}

/** Chats one below the other; a solid line closes off the pinned ones. [last] is a row of its own after them. */
@Composable
internal fun ChatRows(
    chats: List<ChatLine>,
    onOpen: (Long) -> Unit,
    onMenu: (Long) -> Unit,
    page: RowPagerState = rememberRowPagerState(),
    onBefore: (() -> Unit)? = null,
    onAfter: (() -> Unit)? = null,
    last: (@Composable () -> Unit)? = null,
) {
    val lastPinned = chats.indexOfLast { it.pinned }
    Rows(
        chats.size + if (last != null) 1 else 0, { if (it < chats.size) chats[it].id else "last" }, page, onBefore, onAfter,
    ) { i ->
        if (i == chats.size) last?.invoke()
        else {
            val chat = chats[i]
            ConversationRow(
                chat.title, chat.text, chat.time, { onOpen(chat.id) }, chat.unread, { onMenu(chat.id) },
                ruleBelow = i == lastPinned && i < chats.lastIndex,
            )
        }
    }
}

@Immutable
data class ChatMenuUi(val title: String, val unread: Boolean, val pinned: Boolean, val archived: Boolean)

open class ChatMenuActions {
    open fun back() = Unit
    open fun markUnread(unread: Boolean) = Unit
    open fun pin(pinned: Boolean) = Unit
    open fun archive(archived: Boolean) = Unit
    open fun delete() = Unit
}

/** What a long press on a chat offers. */
@Composable
fun ChatMenuScreen(ui: ChatMenuUi, on: ChatMenuActions) {
    Screen(ui.title, on::back) {
        Menu {
            action(if (ui.unread) R.string.mark_read else R.string.mark_unread) { on.markUnread(!ui.unread) }
            if (!ui.archived) action(if (ui.pinned) R.string.unpin else R.string.pin) { on.pin(!ui.pinned) }
            action(if (ui.archived) R.string.unarchive else R.string.archive) { on.archive(!ui.archived) }
            action(R.string.delete, onClick = on::delete)
        }
    }
}
