// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.words

import com.serigalan.sotto.core.spelled
import com.serigalan.sotto.model.AttachmentKind
import com.serigalan.sotto.model.MessageKind
import com.serigalan.sotto.model.MessageState
import com.serigalan.sotto.model.Quote
import com.serigalan.sotto.model.Standing
import com.serigalan.sotto.model.TextStyle
import com.serigalan.sotto.store.Chat_row
import com.serigalan.sotto.store.Message_row
import com.serigalan.sotto.store.SottoDb
import com.serigalan.sotto.ui.AnswerUi
import com.serigalan.sotto.ui.ChatUi
import com.serigalan.sotto.ui.Entry
import com.serigalan.sotto.ui.Foot
import com.serigalan.sotto.ui.Mark
import com.serigalan.sotto.ui.MessageUi
import com.serigalan.sotto.ui.PersonUi
import com.serigalan.sotto.ui.QuoteUi
import com.serigalan.sotto.ui.R
import com.serigalan.sotto.ui.SentUi
import com.serigalan.sotto.ui.Span
import com.serigalan.sotto.ui.TextUi

/** What can be answered to someone unknown who wrote, or to an invitation. */
object Answers {
    const val BLOCK = "block"
    const val DELETE = "delete"
    const val ACCEPT = "accept"
}

/** A chat as its page shows it: its [count] newest messages, and the line above [firstNew]. */
fun SottoDb.conversation(chat: Long, count: Int, firstNew: Long?, words: Words): ChatUi? {
    val row = chatQueries.row(chat).executeAsOneOrNull() ?: return null
    val names = Names(this, words)
    val messages = messageQueries.newest(chat, count.toLong()).executeAsList()
    val group = row.grp
    val members = if (group == null) emptyList() else grpQueries.members(group).executeAsList().filter { it.role.isIn && it.person != names.self }
    return ChatUi(
        title = names.chat(row.person, row.title),
        subtitle = subtitle(row, words),
        entries = entries(messages, group != null, firstNew, words, names),
        more = messages.size == count,
        foot = foot(row, words, names),
        members = members.map { PersonUi(it.person, names.of(it.person)) },
    )
}

private fun subtitle(row: Chat_row, words: Words): String? = if (row.timer > 0) words.text(R.string.disappearing_after, words.times.span(row.timer)) else null

private fun foot(row: Chat_row, words: Words, names: Names): Foot = when {
    row.person_blocked == true || row.grp_blocked == true -> Foot.Closed(words.text(R.string.is_blocked))
    row.standing == Standing.GONE -> Foot.Closed(words.text(R.string.not_a_member))
    row.standing == Standing.ASKING -> Foot.Closed(words.text(R.string.request_sent))
    row.standing == Standing.INVITED -> Foot.Closed(words.text(R.string.is_invited))
    row.standing == Standing.UNKNOWN -> Foot.Closed(words.text(R.string.group_loading))
    row.request -> Foot.Question(
        words.text(R.string.request_title, names.chat(row.person, row.title)), words.text(R.string.request_text),
        listOf(AnswerUi(Answers.BLOCK, words.text(R.string.block)), AnswerUi(Answers.DELETE, words.text(R.string.delete)), AnswerUi(Answers.ACCEPT, words.text(R.string.accept))),
    )
    row.only_admins_write == true && row.standing == Standing.MEMBER -> Foot.Closed(words.text(R.string.only_admins_write))
    else -> Foot.Write
}

/** The entries of a conversation, the newest first, with a line above the first message of every day. */
private fun SottoDb.entries(messages: List<Message_row>, group: Boolean, firstNew: Long?, words: Words, names: Names): List<Entry> {
    val ids = messages.map { it.id }
    val reactions = messageQueries.reactionsIn(ids).executeAsList().groupBy({ it.message }, { it.emoji })
    val files = attachmentQueries.allIn(ids).executeAsList().groupBy({ it.message }, { it.kind })
    return buildList {
        messages.forEachIndexed { i, message ->
            val event = message.details.event
            if (event != null) add(Entry.News(message.id, words.event(event, names), words.times.clock(message.sent_at)))
            else add(Entry.Message(message(message, group, reactions[message.id].orEmpty(), files[message.id].orEmpty(), words, names)))
            if (message.id == firstNew) add(Entry.Unread)
            val date = words.times.date(message.sent_at)
            val before = messages.getOrNull(i + 1)
            if (before == null || words.times.date(before.sent_at) != date) add(Entry.Day(words.times.day(date)))
        }
    }
}

private fun message(row: Message_row, group: Boolean, reactions: List<String>, files: List<AttachmentKind>, words: Words, names: Names): MessageUi {
    val spelled = spelled(row.body, row.details.styles, row.details.mentions, names::mentioned)
    val spans = spelled.styles.map { Span(it.start, it.start + it.length, markOf(it.style)) } + spelled.names.map { Span(it.start, it.start + it.length, Mark.BOLD) }
    val note = when {
        row.details.other != null -> words.other(row.details.other!!)
        row.viewed != null -> words.text(R.string.only_in_signal, words.text(R.string.view_once_photo))
        row.kind == MessageKind.POLL -> words.text(R.string.only_in_signal, words.text(R.string.poll))
        files.isNotEmpty() -> files.joinToString(", ", transform = words::file)
        row.details.cards.isNotEmpty() -> row.details.cards.joinToString(", ") { it.name }
        else -> null
    }
    return MessageUi(
        id = row.id,
        mine = row.outgoing,
        author = if (group && !row.outgoing) names.of(row.author) else null,
        quote = row.details.quote?.let { QuoteUi(names.of(it.author), quoted(it, words, names)) },
        text = TextUi(spelled.text, spans).takeIf { spelled.text.isNotEmpty() },
        note = note,
        reactions = counted(reactions),
        time = words.times.clock(row.sent_at),
        edited = row.edited_at != null,
        sent = if (row.outgoing) sentOf(row.state) else null,
    )
}

/** What an answer shows of the message it is about. */
fun quoted(quote: Quote, words: Words, names: Names): String {
    val text = spelled(quote.text, emptyList(), quote.mentions, names::mentioned).text.replace('\n', ' ').trim()
    return when {
        quote.poll -> words.text(R.string.poll_of, text)
        text.isNotEmpty() -> text
        else -> quote.file?.let(words::file) ?: words.text(R.string.message)
    }
}

/** Each emoji once, the most used first, with its count from two on. */
fun counted(emoji: List<String>): List<String> =
    emoji.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { (emoji, count) -> if (count > 1) "$emoji $count" else emoji }

fun sentOf(state: MessageState): SentUi = when (state) {
    MessageState.WAITING -> SentUi.WAITING
    MessageState.SENT, MessageState.RECEIVED -> SentUi.SENT
    MessageState.DELIVERED -> SentUi.DELIVERED
    MessageState.READ -> SentUi.READ
    MessageState.FAILED -> SentUi.FAILED
}

private fun markOf(style: TextStyle): Mark = when (style) {
    TextStyle.BOLD -> Mark.BOLD
    TextStyle.ITALIC -> Mark.ITALIC
    TextStyle.SPOILER -> Mark.SPOILER
    TextStyle.STRIKETHROUGH -> Mark.STRIKETHROUGH
    TextStyle.MONOSPACE -> Mark.MONOSPACE
}
