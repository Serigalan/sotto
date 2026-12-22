// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.words

import com.serigalan.sotto.core.spelled
import com.serigalan.sotto.model.MessageState
import com.serigalan.sotto.model.Quote
import com.serigalan.sotto.model.Standing
import com.serigalan.sotto.store.Chat_row
import com.serigalan.sotto.store.Message_row
import com.serigalan.sotto.store.SottoDb
import com.serigalan.sotto.ui.AnswerUi
import com.serigalan.sotto.ui.ChatUi
import com.serigalan.sotto.ui.Entry
import com.serigalan.sotto.ui.Foot
import com.serigalan.sotto.ui.PersonUi
import com.serigalan.sotto.ui.R
import com.serigalan.sotto.ui.SentUi

/** What can be answered to someone unknown who wrote, to an invitation and the like. */
enum class Answers {
    /** To someone unknown, or to a group they put us into. */
    BLOCK, DELETE, ACCEPT,

    /** To an invitation. */
    DECLINE, JOIN,

    /** Not to wait for an admin any more. */
    WITHDRAW,
    UNBLOCK,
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
        canCall = canCall(row, names),
        members = members.map { PersonUi(it.person, names.of(it.person)) },
    )
}

/** Whether a call can be begun here: with whoever knows us, or in a group we belong to and may write in. */
private fun SottoDb.canCall(row: Chat_row, names: Names): Boolean {
    val person = row.person
    if (row.request || row.person_blocked == true || row.grp_blocked == true) return false
    if (person != null) return person != names.self && personQueries.byId(person).executeAsOne().aci != null
    return row.standing == Standing.ADMIN || (row.standing == Standing.MEMBER && row.only_admins_write != true)
}

private fun subtitle(row: Chat_row, words: Words): String? = if (row.timer > 0) words.text(R.string.disappearing_after, words.times.span(row.timer)) else null

private fun question(title: String, text: String?, vararg answers: Pair<Answers, String>) = Foot.Question(title, text, answers.map { (answer, label) -> AnswerUi(answer.name, label) })

private fun SottoDb.foot(row: Chat_row, words: Words, names: Names): Foot = when {
    row.person_blocked == true || row.grp_blocked == true -> question(words.text(R.string.is_blocked), null, Answers.UNBLOCK to words.text(R.string.unblock))
    row.standing == Standing.GONE -> Foot.Closed(words.text(R.string.not_a_member))
    row.standing == Standing.ASKING -> question(words.text(R.string.request_sent), null, Answers.WITHDRAW to words.text(R.string.request_withdraw))
    row.standing == Standing.INVITED -> question(
        words.text(R.string.invited_title, grpQueries.byId(row.grp!!).executeAsOne().invited_by?.let(names::of) ?: words.text(R.string.unknown)), words.text(R.string.invited_text),
        Answers.DECLINE to words.text(R.string.group_decline), Answers.JOIN to words.text(R.string.join),
    )
    row.standing == Standing.UNKNOWN -> Foot.Closed(words.text(R.string.group_loading))
    row.request -> {
        val name = names.chat(row.person, row.title)
        question(
            words.text(if (row.grp != null) R.string.group_request_title else R.string.request_title, name), words.text(if (row.grp != null) R.string.group_request_text else R.string.request_text),
            Answers.BLOCK to words.text(R.string.block), Answers.DELETE to words.text(R.string.delete), Answers.ACCEPT to words.text(R.string.accept),
        )
    }
    row.only_admins_write == true && row.standing == Standing.MEMBER -> Foot.Closed(words.text(R.string.only_admins_write))
    else -> Foot.Write
}

/** The entries of a conversation, the newest first, with a line above the first message of every day. */
private fun SottoDb.entries(messages: List<Message_row>, group: Boolean, firstNew: Long?, words: Words, names: Names): List<Entry> {
    val parts = MessageParts(this, messages.map { it.id }, group, words, names)
    return buildList {
        messages.forEachIndexed { i, message ->
            val event = message.details.event
            if (event != null) add(Entry.News(message.id, words.event(event, names), words.times.clock(message.sent_at)))
            else add(Entry.Message(parts.message(message)))
            if (message.id == firstNew) add(Entry.Unread)
            val date = words.times.date(message.sent_at)
            val before = messages.getOrNull(i + 1)
            if (before == null || words.times.date(before.sent_at) != date) add(Entry.Day(words.times.day(date)))
        }
    }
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
