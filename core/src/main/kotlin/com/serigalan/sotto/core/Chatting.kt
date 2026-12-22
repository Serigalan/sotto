// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

import com.serigalan.sotto.model.Details
import com.serigalan.sotto.model.Event
import com.serigalan.sotto.model.MessageKind
import com.serigalan.sotto.model.MessageState
import com.serigalan.sotto.model.Poll
import com.serigalan.sotto.model.Quote
import com.serigalan.sotto.model.Role
import com.serigalan.sotto.store.SottoDb
import com.serigalan.sotto.store.Store

/**
 * What the user does in a chat. Everything shows here at once and goes on the list of [Work], from where it
 * reaches the others as soon as there is a connection.
 */
class Chatting(private val store: Store, private val clock: Clock, private val times: Times, private val notices: Notices, private val worked: () -> Unit) {

    private suspend fun <T> change(block: SottoDb.() -> T): T = store.write(block).also { worked() }

    private fun SottoDb.say(chat: Long, change: Change, at: Long = times.next()) = todo(Work.Say(chat, at, change), clock.now())

    /** Writes a message; [details] holds styles, mentions and the like, [answers] is the message it answers. */
    suspend fun write(chat: Long, text: String, details: Details = Details.NONE, answers: Long? = null): Long = change {
        val quoted = answers?.let { messageQueries.byId(it).executeAsOneOrNull() }
        val quote = quoted?.let {
            val file = attachmentQueries.of(it.id).executeAsList().firstOrNull()?.kind
            Quote(it.author, latestTime(it.id, it.sent_at), it.body, it.details.mentions, file, it.kind == MessageKind.POLL)
        }
        val id = add(chat, MessageKind.TEXT, text, details.copy(quote = quote))
        chatQueries.setDraft(null, chat)
        id
    }

    suspend fun askPoll(chat: Long, question: String, options: List<String>, several: Boolean): Long = change {
        add(chat, MessageKind.POLL, question, Details(poll = Poll(options, several)))
    }

    /** Adds a message of ours and sends it on its way. */
    fun SottoDb.add(chat: Long, kind: MessageKind, text: String, details: Details, viewOnce: Boolean = false): Long {
        val row = chatQueries.byId(chat).executeAsOne()
        val at = times.next()
        messageQueries.add(
            chat, self, outgoing = true, sent_at = at, received_at = at, kind = kind, state = MessageState.WAITING, body = text,
            details = details, unread = false, timer = row.timer, expires_at = null, viewed = if (viewOnce) 0 else null,
        )
        val id = lastMessage()
        for (person in others(chat)) messageQueries.expect(id, person, MessageState.WAITING)
        accept(chat)
        chatQueries.touch(at, chat)
        chatQueries.setArchived(false, chat)
        chatQueries.setMarkedUnread(false, chat)
        todo(Work.Message(id, chat), clock.now())
        return id
    }

    /** Sends a message again that did not get through, to those who do not have it. */
    suspend fun sendAgain(message: Long) = change {
        val row = messageQueries.byId(message).executeAsOneOrNull() ?: return@change
        messageQueries.expectAgain(message)
        // Trying again also means to accept a safety number that changed.
        for (delivery in messageQueries.deliveries(message).executeAsList()) {
            if (delivery.state == MessageState.WAITING) delivery.aci?.let { keysQueries.approve(it) }
        }
        messageQueries.setState(MessageState.WAITING, message)
        todo(Work.Message(message, row.chat), clock.now())
    }

    suspend fun edit(message: Long, text: String, details: Details) = change {
        val row = messageQueries.byId(message).executeAsOneOrNull() ?: return@change
        val target = latestTime(message, row.sent_at)
        val at = times.next()
        messageQueries.setText(text, details.copy(quote = row.details.quote), at, message)
        messageQueries.addRevision(message, at)
        say(row.chat, Change.Edit(message, target), at)
    }

    /** Reacts, changes the reaction, or takes back the same one. */
    suspend fun react(message: Long, emoji: String) = change {
        val row = messageQueries.byId(message).executeAsOneOrNull() ?: return@change
        val mine = messageQueries.reactions(message).executeAsList().firstOrNull { it.person == self }
        val gone = mine?.emoji == emoji
        val at = times.next()
        if (gone) messageQueries.unreact(message, self) else messageQueries.react(message, self, emoji, at)
        accept(row.chat)
        say(row.chat, Change.React(aciOf(row.author), latestTime(message, row.sent_at), emoji, gone), at)
    }

    suspend fun vote(message: Long, option: Int) = change {
        val row = messageQueries.byId(message).executeAsOneOrNull() ?: return@change
        val poll = row.details.poll?.takeIf { !it.ended } ?: return@change
        val mine = messageQueries.votes(message).executeAsList().firstOrNull { it.person == self }
        val chosen = mine.choices()
        val now = when {
            option in chosen -> chosen - option
            poll.several -> (chosen + option).sorted()
            else -> listOf(option)
        }
        val count = (mine?.count ?: 0) + 1
        messageQueries.vote(message, self, count, now.joinToString(","))
        say(row.chat, Change.Vote(aciOf(row.author), row.sent_at, now, count))
    }

    suspend fun closePoll(message: Long) = change {
        val row = messageQueries.byId(message).executeAsOneOrNull()?.takeIf { it.outgoing } ?: return@change
        val poll = row.details.poll?.takeIf { !it.ended } ?: return@change
        messageQueries.setDetails(row.details.copy(poll = poll.copy(ended = true)), message)
        val at = times.next()
        addEvent(row.chat, self, Event.PollEnded(row.body), at, clock.now())
        say(row.chat, Change.ClosePoll(row.sent_at), at)
    }

    suspend fun deleteForMe(message: Long) {
        change {
            val row = messageQueries.byId(message).executeAsOneOrNull() ?: return@change
            messageQueries.drop(message)
            val chat = chatQueries.byId(row.chat).executeAsOne()
            tell(News.Deleted(chat.person?.let(::aciOrNull), chat.grp, listOf(aciOf(row.author) to row.sent_at)))
        }
        notices.filesGone()
    }

    suspend fun deleteForEveryone(message: Long) {
        change {
            val row = messageQueries.byId(message).executeAsOneOrNull() ?: return@change
            val chat = chatQueries.byId(row.chat).executeAsOne()
            val admin = !row.outgoing && chat.grp?.let { grpQueries.roleOf(it, self).executeAsOneOrNull() } == Role.ADMIN
            if (!row.outgoing && !admin) return@change
            messageQueries.drop(message)
            say(row.chat, Change.Delete(latestTime(message, row.sent_at), if (admin) aciOf(row.author) else null))
        }
        notices.filesGone()
    }

    /** Empties a chat and takes it out of the list, on our other devices too. */
    suspend fun clear(chat: Long) {
        change {
            val row = chatQueries.byId(chat).executeAsOne()
            messageQueries.clear(chat)
            chatQueries.hide(chat)
            tell(News.Deleted(row.person?.let(::aciOrNull), row.grp, null))
        }
        notices.filesGone()
    }

    /** Messages of the chat with one person disappear after [seconds]; in a group its settings are changed instead. */
    suspend fun setTimer(chat: Long, seconds: Long) = change {
        val row = chatQueries.byId(chat).executeAsOne()
        if (row.grp != null || row.timer == seconds) return@change
        val version = row.timer_version + 1
        val at = times.next()
        chatQueries.setTimer(seconds, version, chat)
        addEvent(chat, self, Event.Timer(seconds), at, clock.now())
        say(chat, Change.SetTimer(seconds, version), at)
    }

    /** Everything up to now is read: the senders and our other devices are told. */
    suspend fun read(chat: Long) = change {
        val unread = messageQueries.unreadIn(chat).executeAsList()
        val row = chatQueries.byId(chat).executeAsOne()
        if (row.marked_unread) {
            chatQueries.setMarkedUnread(false, chat)
        }
        if (unread.isEmpty()) return@change
        val now = clock.now()
        for (message in unread) messageQueries.setRead(now, message.id)
        val marks = unread.mapNotNull { m -> m.aci?.let { it to m.sent_at } }
        for (part in marks.chunked(MOST_MARKS)) tell(News.Read(part))
        // Whoever asks to write learns nothing until they are accepted.
        if (this[Choice.READ_RECEIPTS] != false && !row.request) {
            for ((author, messages) in unread.groupBy { it.author }) if (author != self) {
                for (part in messages.map { it.sent_at }.chunked(MOST_MARKS)) todo(Work.Receipts(author, Receipt.Kind.READ, part), now)
            }
        }
    }

    suspend fun saveDraft(chat: Long, text: String) = store.write { chatQueries.setDraft(text.ifBlank { null }, chat) }

    /** Puts a chat after the other pinned ones, or takes it from there. */
    suspend fun pin(chat: Long, pinned: Boolean) = store.write {
        chatQueries.setPinned(if (pinned) (chatQueries.lastPin().executeAsOne().MAX ?: 0) + 1 else null, chat)
        if (pinned) chatQueries.setArchived(false, chat)
    }

    suspend fun archive(chat: Long, archived: Boolean) = store.write { chatQueries.setArchived(archived, chat) }

    /** Shows a chat as unread until it is opened, or takes everything in it as read. */
    suspend fun markUnread(chat: Long, unread: Boolean) {
        if (unread) store.write { chatQueries.setMarkedUnread(true, chat) } else read(chat)
    }

    suspend fun setMuted(chat: Long, until: Long) = store.write { chatQueries.setMuted(until, chat) }

    /** Answers whoever wrote without being known. */
    suspend fun answer(chat: Long, answer: RequestAnswered.Answer) {
        val after = After()
        change {
            val row = chatQueries.byId(chat).executeAsOne()
            answer(row, answer, after)
            tell(News.Answered(row.person?.let(::aciOrNull), row.grp, answer))
            if (answer == RequestAnswered.Answer.ACCEPT) {
                say(chat, Change.ShowKey)
                // What was read before the answer is told now.
                if (this[Choice.READ_RECEIPTS] != false) for (sent in messageQueries.readFrom(chat, self).executeAsList().groupBy({ it.author }, { it.sent_at })) {
                    todo(Work.Receipts(sent.key, Receipt.Kind.READ, sent.value.takeLast(MOST_MARKS)), clock.now())
                }
            }
        }
        after.run(notices)
    }

    private fun SottoDb.tell(news: News) = todo(Work.Tell(news), clock.now())

    /** Whoever is written to may see our profile, and needs no request to write back. */
    private fun SottoDb.accept(chat: Long) {
        val row = chatQueries.byId(chat).executeAsOne()
        if (row.request) chatQueries.setRequest(false, chat)
        row.person?.let { personQueries.setKnown(true, it) }
    }

    private companion object {
        const val MOST_MARKS = 100
    }
}

/** Everyone in a chat but us; empty for the notes to ourselves. */
fun SottoDb.others(chat: Long): List<Long> {
    val row = chatQueries.byId(chat).executeAsOne()
    val group = row.grp
    return if (group == null) listOfNotNull(row.person).filter { it != self }
    else grpQueries.members(group).executeAsList().filter { (it.role == Role.MEMBER || it.role == Role.ADMIN) && it.person != self }.map { it.person }
}

internal fun SottoDb.aciOrNull(person: Long): String? = personQueries.byId(person).executeAsOne().aci

internal fun SottoDb.aciOf(person: Long): String = checkNotNull(aciOrNull(person)) { "person $person has no ACI" }

/** The time others know a message by after its latest edit. */
internal fun SottoDb.latestTime(message: Long, sentAt: Long): Long = messageQueries.lastRevision(message).executeAsOne().MAX ?: sentAt

/** The options a vote chose. */
internal fun com.serigalan.sotto.store.Votes?.choices(): List<Int> = this?.choices?.split(',')?.mapNotNull { it.toIntOrNull() }.orEmpty()
