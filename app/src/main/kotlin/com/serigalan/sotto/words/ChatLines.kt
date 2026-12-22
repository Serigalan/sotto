// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.words

import com.serigalan.sotto.model.MessageKind
import com.serigalan.sotto.store.Overview
import com.serigalan.sotto.store.SottoDb
import com.serigalan.sotto.ui.ChatLine
import com.serigalan.sotto.ui.R

/** The chats in the list, in their order, and those in the archive. */
class ChatLines(val list: List<ChatLine>, val archived: List<ChatLine>)

fun SottoDb.chatLines(words: Words): ChatLines {
    val names = Names(this, words)
    val (archived, list) = chatQueries.overview().executeAsList().partition { it.archived }
    return ChatLines(list.map { line(it, words, names) }, archived.map { line(it, words, names) })
}

private fun line(row: Overview, words: Words, names: Names) = ChatLine(
    id = row.id,
    title = names.chat(row.person, row.title),
    text = said(row, words, names),
    time = words.times.short(row.active_at),
    unread = row.unread > 0 || row.marked_unread,
    pinned = row.pinned != null,
)

private fun said(row: Overview, words: Words, names: Names): String {
    row.draft?.let { return words.text(R.string.draft_of, it.replace('\n', ' ').trim()) }
    val kind = row.kind ?: return ""
    val text = words.summary(kind, row.body.orEmpty(), row.details!!, row.file_, row.viewed != null, names)
    // In a group it matters who said it.
    val author = row.author
    val line = if (row.grp != null && kind != MessageKind.EVENT && author != null) words.text(R.string.said_by, names.short(author), text) else text
    return if (row.request) words.text(R.string.request_of, line) else line
}
