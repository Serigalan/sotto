// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

import com.serigalan.sotto.model.AttachmentState
import com.serigalan.sotto.model.Details
import com.serigalan.sotto.model.Event
import com.serigalan.sotto.model.Mention
import com.serigalan.sotto.model.MessageKind
import com.serigalan.sotto.model.MessageState
import com.serigalan.sotto.model.Quote
import com.serigalan.sotto.model.Role
import com.serigalan.sotto.model.Standing
import com.serigalan.sotto.store.Message
import com.serigalan.sotto.store.SottoDb

/** Files what arrived. One instance serves one transaction. */
internal class Filing(private val db: SottoDb, private val now: Long, private val after: After) {
    private val messages = db.messageQueries
    private val chats = db.chatQueries

    /** Where and by whom something was said. [copy] is set when it was us, on another device. */
    internal class Said(val chat: Long, val author: Long, val sentAt: Long, val group: String?, val copy: SentCopy?)

    fun file(letter: Letter) {
        val own = db[Account.ACI]
        val author = db.personAt(letter.from.aci, letter.from.number)
        val content = letter.content
        if (content is SyncContent) {
            if (letter.from.aci == own) FilingSync(db, now, after, this).file(content, letter)
            return
        }
        val person = db.personQueries.byId(author).executeAsOne()
        if (person.blocked) return
        if (letter.profileKey != null && letter.from.aci != own && db.learnProfileKey(author, letter.profileKey)) todo(Work.ReadProfile(author))
        when (content) {
            is ChatContent -> {
                val said = place(content, author, letter.sentAt) ?: return
                fileChat(said, content)
                if (content is Written || content is Edited) receipt(letter, author, said)
            }
            is Receipt -> fileReceipt(author, content, letter.serverAt)
            is Typing -> {
                val chat = if (content.group != null) chats.byGroup(content.group).executeAsOneOrNull() else chats.byPerson(author).executeAsOneOrNull()
                if (chat != null) after.tell { it.typing(chat.id, author, content.started) }
            }
            is CallSignals -> after.tell { it.calling(letter.from, author, content, letter.waited) }
            is Unopened -> todo(Work.SendAgain(letter.from.aci, letter.from.device, content.error.base64()))
            is SyncContent, Nothing -> Unit
        }
    }

    /** The chat something belongs to; null when it is not to be filed at all. */
    fun place(content: ChatContent, author: Long, sentAt: Long, copy: SentCopy? = null): Said? {
        val group = content.group
        if (group == null) {
            val with = if (copy != null) db.personAt(copy.to ?: return null) else author
            val chat = db.chatWith(with)
            val person = db.personQueries.byId(with).executeAsOne()
            if (copy != null) {
                // Writing to someone answers their request.
                if (!person.known) db.personQueries.setKnown(true, with)
                chats.setRequest(false, chat)
            } else if (!person.known && with != db.self) {
                if (db[Choice.BLOCK_UNKNOWN] == true) return null
                chats.setRequest(true, chat)
            }
            return Said(chat, author, sentAt, null, copy)
        }
        val new = db.grpQueries.byId(group.id).executeAsOneOrNull() == null
        val chat = db.chatOf(group)
        val row = db.grpQueries.byId(group.id).executeAsOne()
        if (row.blocked) return null
        if (new && copy == null && !db.personQueries.byId(author).executeAsOne().known) {
            // Someone unknown put us into a group; that has to be answered like a message of theirs.
            if (db[Choice.BLOCK_UNKNOWN] == true) return null
            chats.setRequest(true, chat)
        }
        val changed = content is GroupChanged
        // A change can be the one that brought us in, also when our account has told of the group before.
        if (row.revision < group.revision || row.standing == Standing.UNKNOWN || (changed && chats.byId(chat).executeAsOne().active_at == 0L)) {
            todo(if (changed) Work.ReadGroup(group.id, author, group.revision) else Work.ReadGroup(group.id))
        } else if (copy == null && db.grpQueries.roleOf(group.id, author).executeAsOneOrNull() !in setOf(Role.MEMBER, Role.ADMIN)) return null
        return Said(chat, author, sentAt, group.id, copy)
    }

    fun fileChat(said: Said, content: ChatContent) {
        when (content) {
            is Written -> {
                followTimer(said, content.draft.timer, content.draft.timerVersion)
                add(said, content.draft)
            }
            is Edited -> edit(said, content)
            is Reacted -> {
                val target = messages.named(db.person(content.author), content.target).executeAsOneOrNull()?.takeIf { it.chat == said.chat } ?: return
                if (content.gone) messages.unreact(target.id, said.author) else messages.react(target.id, said.author, content.emoji, said.sentAt)
            }
            is Deleted -> delete(said, content)
            is MembersErased -> erase(said, content)
            is Voted -> vote(said, content)
            is PollClosed -> closePoll(said, content)
            is TimerSet -> followTimer(said, content.seconds, content.version, always = true)
            is GroupCallNews -> after.tell { it.groupCall(said.chat, content.era) }
            is GroupChanged, is KeyShown -> Unit
        }
    }

    private fun add(said: Said, draft: Draft) {
        if (messages.named(said.author, said.sentAt).executeAsOneOrNull() != null) return
        val copy = said.copy
        val timerSince = copy?.timerSince
        messages.add(
            chat = said.chat, author = said.author, outgoing = copy != null, sent_at = said.sentAt, received_at = now,
            kind = if (draft.poll != null) MessageKind.POLL else MessageKind.TEXT,
            state = if (copy != null) MessageState.SENT else MessageState.RECEIVED,
            body = draft.text, details = db.detailsOf(draft), unread = copy == null, timer = draft.timer,
            expires_at = if (timerSince != null && draft.timer > 0) timerSince + draft.timer * 1000 else null,
            viewed = if (draft.viewOnce) 0 else null,
        )
        val id = db.lastMessage()
        db.addFiles(id, draft)
        for (file in db.attachmentQueries.of(id).executeAsList()) if (file.size <= LOAD_AT_ONCE) todo(Work.LoadFile(file.id))
        if (copy != null) for ((address, sealed) in copy.reached) {
            val person = db.personAt(address)
            messages.expect(id, person, MessageState.WAITING)
            messages.setSent(MessageState.SENT, sealed, id, person)
        }
        chats.touch(said.sentAt, said.chat)
        chats.setMarkedUnread(false, said.chat)
        if (copy == null) {
            // A new message brings a chat back from the archive.
            chats.setArchived(false, said.chat)
            after.tell { it.arrived(id) }
        } else readUpTo(said.chat, said.sentAt)
    }

    /** Whoever writes in a chat has seen what was there before. */
    private fun readUpTo(chat: Long, sentAt: Long) {
        val seen = messages.unreadIn(chat).executeAsList().filter { it.sent_at <= sentAt }
        for (message in seen) messages.setRead(now, message.id)
        if (seen.isNotEmpty()) after.tell { it.readElsewhere(chat) }
    }

    private fun edit(said: Said, content: Edited) {
        val target = messages.named(said.author, content.target).executeAsOneOrNull()?.takeIf { it.chat == said.chat } ?: return
        if (target.kind != MessageKind.TEXT) return
        // An edit that comes late must not undo a newer one.
        val latest = messages.lastRevision(target.id).executeAsOne().MAX ?: target.sent_at
        messages.addRevision(target.id, said.sentAt)
        if (said.sentAt < latest) return
        val new = db.detailsOf(content.draft)
        db.attachmentQueries.dropText(target.id)
        val place = db.attachmentQueries.of(target.id).executeAsList().size
        db.addFiles(target.id, content.draft.copy(files = content.draft.files.filter { it.contentType == LONG_TEXT }), from = place)
        for (file in db.attachmentQueries.of(target.id).executeAsList()) if (file.content_type == LONG_TEXT) todo(Work.LoadFile(file.id))
        messages.setText(content.draft.text, new.copy(quote = target.details.quote), said.sentAt, target.id)
    }

    private fun delete(said: Said, content: Deleted) {
        val author = if (content.author == null) said.author else db.person(content.author)
        if (author != said.author && (said.group == null || db.grpQueries.roleOf(said.group, said.author).executeAsOneOrNull() != Role.ADMIN)) return
        val target = messages.named(author, content.target).executeAsOneOrNull()?.takeIf { it.chat == said.chat } ?: return
        messages.drop(target.id)
        after.tell { it.filesGone() }
        after.tell { it.readElsewhere(said.chat) }
    }

    private fun erase(said: Said, content: MembersErased) {
        if (db.grpQueries.roleOf(content.group.id, said.author).executeAsOneOrNull() != Role.ADMIN) return
        for (aci in content.people) messages.clearBy(said.chat, db.person(aci))
        after.tell { it.filesGone() }
        after.tell { it.readElsewhere(said.chat) }
    }

    private fun poll(said: Said, author: Long, sentAt: Long): Message? =
        messages.named(author, sentAt).executeAsOneOrNull()?.takeIf { it.chat == said.chat && it.kind == MessageKind.POLL }

    private fun vote(said: Said, content: Voted) {
        val target = poll(said, db.person(content.author), content.target) ?: return
        val poll = target.details.poll ?: return
        val choices = content.choices.distinct().sorted()
        if (poll.ended || choices.any { it !in poll.options.indices } || (choices.size > 1 && !poll.several)) return
        messages.vote(target.id, said.author, content.count, choices.joinToString(","))
    }

    private fun closePoll(said: Said, content: PollClosed) {
        val target = poll(said, said.author, content.target) ?: return
        val poll = target.details.poll ?: return
        if (poll.ended) return
        messages.setDetails(target.details.copy(poll = poll.copy(ended = true)), target.id)
        db.addEvent(said.chat, said.author, Event.PollEnded(target.body), said.sentAt, now, unread = said.copy == null)
    }

    /** Every message says how long it stays, so the choice of a chat follows the latest one. */
    private fun followTimer(said: Said, seconds: Long, version: Long?, always: Boolean = false) {
        // In a group only its settings on the server count.
        if (said.group != null) return
        val chat = chats.byId(said.chat).executeAsOne()
        if (version != null && version < chat.timer_version) return
        if (version == null && !always && seconds == chat.timer) return
        if (seconds == chat.timer && (version ?: chat.timer_version) == chat.timer_version) return
        chats.setTimer(seconds, version ?: chat.timer_version, said.chat)
        if (seconds != chat.timer) db.addEvent(said.chat, said.author, Event.Timer(seconds), said.sentAt, now)
    }

    private fun fileReceipt(person: Long, receipt: Receipt, at: Long) {
        val self = db.self
        // What they got told them whose number it is.
        db.personQueries.setWantsProof(false, person)
        for (time in receipt.times) {
            val message = messages.named(self, time).executeAsOneOrNull() ?: continue
            when (receipt.kind) {
                Receipt.Kind.DELIVERED -> messages.setDelivered(at, message.id, person)
                Receipt.Kind.READ, Receipt.Kind.VIEWED -> messages.setSeen(at, message.id, person)
            }
            db.settle(message.id)
        }
    }

    /** Tells the sender that a message arrived; the server does that itself when it knows the sender. */
    private fun receipt(letter: Letter, author: Long, said: Said) {
        if (!letter.sealed || chats.byId(said.chat).executeAsOne().request) return
        todo(Work.Receipts(author, Receipt.Kind.DELIVERED, listOf(letter.sentAt)))
    }

    fun todo(work: Work, once: Boolean = work is Work.ReadProfile || work is Work.ReadGroup || work is Work.ReadStorage) {
        db.todo(work, now, once = once)
        after.work = true
    }
}

/** Larger files are loaded when they are tapped. */
const val LOAD_AT_ONCE = 10L * 1024 * 1024

/** Keeps what is known of the files of a message; they are loaded later. */
internal fun SottoDb.addFiles(message: Long, draft: Draft, state: AttachmentState = AttachmentState.OFFERED, from: Int = 0) = draft.files.forEachIndexed { i, file ->
    attachmentQueries.add(
        message, (from + i).toLong(), file.kind, file.contentType, file.name, file.size, file.width, file.height, file.duration,
        file.remote.array, if (file.gone) AttachmentState.GONE else state, null, file.localKey?.array, file.hash?.array,
    )
}

/** What a message says besides its text, with the people in it as rows of the database. */
internal fun SottoDb.detailsOf(draft: Draft): Details {
    fun mentions(named: List<Named>) = named.map { Mention(it.start, it.length, person(it.aci)) }
    return Details(
        styles = draft.styles, mentions = mentions(draft.mentions),
        quote = draft.quote?.let { Quote(person(it.author), it.sentAt, it.text, mentions(it.mentions), it.file, it.poll) },
        link = draft.link, cards = draft.cards, poll = draft.poll, other = draft.other,
    )
}

/** Works out the state of a message of ours from how it fared with each recipient. */
internal fun SottoDb.settle(message: Long) {
    val states = messageQueries.states(message).executeAsList()
    val state = when {
        states.isEmpty() -> return
        MessageState.WAITING in states -> MessageState.WAITING
        MessageState.FAILED in states -> MessageState.FAILED
        states.all { it == MessageState.READ } -> MessageState.READ
        MessageState.SENT !in states -> MessageState.DELIVERED
        else -> MessageState.SENT
    }
    messageQueries.setState(state, message)
}
