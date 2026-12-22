// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

import com.serigalan.sotto.model.CallResult
import com.serigalan.sotto.model.MessageState
import com.serigalan.sotto.model.Owner
import com.serigalan.sotto.store.Chat
import com.serigalan.sotto.store.SottoDb

/** Files what another device of ours did. */
internal class FilingSync(private val db: SottoDb, private val now: Long, private val after: After, private val filing: Filing) {
    private val messages = db.messageQueries
    private val chats = db.chatQueries

    fun file(content: SyncContent, letter: Letter) {
        when (content) {
            is SentCopy -> sent(content)
            is ReadCopy -> read(content.marks, letter.sentAt)
            is ViewedCopy -> Unit
            is OnceOpened -> message(content.mark)?.let {
                messages.setViewed(it.id)
                db.attachmentQueries.goneIn(it.id)
                after.tell { notices -> notices.filesGone() }
            }
            is RequestAnswered -> answered(content)
            is BlockedList -> blocked(content)
            is ReadAgain -> when (content.what) {
                ReadAgain.What.PROFILE -> filing.todo(Work.ReadProfile(db.self))
                ReadAgain.What.STORAGE -> filing.todo(Work.ReadStorage)
            }
            is AccountKeys -> {
                db[Account.POOL] = content.pool
                if (content.mediaKey != null) db[Account.MEDIA_KEY] = content.mediaKey
                filing.todo(Work.ReadStorage)
            }
            is Choices -> {
                content.readReceipts?.let { db[Choice.READ_RECEIPTS] = it }
                content.typing?.let { db[Choice.TYPING] = it }
            }
            is DeletedForMe -> content.chats.forEach(::deleted)
            is ContactGone -> content.aci?.let { aci ->
                val person = db.person(aci)
                db.personQueries.setContact(null, null, false, person)
                db.personQueries.setKnown(false, person)
            }
            is VerifiedCopy -> verified(content)
            is CallCopy -> called(content)
            is CallLinkCopy -> keepLink(content)
            is Ask -> if (db.isMain) filing.todo(
                when (content.what) {
                    Ask.What.CONTACTS -> Work.TellContacts
                    Ask.What.BLOCKED -> Work.Tell(News.Blocked)
                    Ask.What.CONFIGURATION -> Work.Tell(News.Settings)
                    Ask.What.KEYS -> Work.Tell(News.Keys)
                },
                once = true,
            )
            is ContactsCopy -> Unit
        }
    }

    /** Another device compared a safety number. That is only worth something for the key it was compared with. */
    private fun verified(copy: VerifiedCopy) {
        val known = db.keysQueries.identityOf(Owner.ACI, copy.aci).executeAsOneOrNull()
        if (known == null) db.keysQueries.putIdentity(Owner.ACI, copy.aci, copy.key.array, now, approved = true)
        else if (!known.key.contentEquals(copy.key.array)) return
        else if (copy.verified) db.keysQueries.approve(copy.aci)
        db.personQueries.setVerified(copy.verified, db.person(copy.aci))
    }

    /** A call was begun, answered or declined on another device. */
    private fun called(copy: CallCopy) {
        val accepted = copy.accepted ?: return
        val partner = copy.aci?.let { Partner.Person(db.person(it)) } ?: copy.group?.let { Partner.Group(it) } ?: return
        val result = if (copy.outgoing) CallResult.PLACED else if (accepted) CallResult.ANSWERED else CallResult.DECLINED
        db.noteCall(partner, (partner as? Partner.Person)?.person.takeIf { !copy.outgoing }, result, copy.callId, copy.at, now)
        db.chatOf(partner)?.let { chat -> after.tell { it.readElsewhere(chat) } }
    }

    private fun keepLink(copy: CallLinkCopy) {
        db.keepLink(copy.rootKey, copy.adminKey, now)
        filing.todo(Work.ReadLink(copy.rootKey.base64()), once = true)
    }

    private fun message(mark: Mark) = messages.named(db.person(mark.author), mark.sentAt).executeAsOneOrNull()

    private fun sent(copy: SentCopy) {
        val said = filing.place(copy.content.group, db.self, copy.sentAt, copy) ?: return
        val known = messages.named(db.self, copy.sentAt).executeAsOneOrNull()
        if (known != null && copy.content is Written) {
            // Tells about more people it reached.
            for ((address, sealed) in copy.reached) {
                val person = db.personAt(address)
                messages.expect(known.id, person, MessageState.WAITING)
                messages.setSent(MessageState.SENT, sealed, known.id, person)
            }
            db.settle(known.id)
            return
        }
        filing.fileChat(said, copy.content)
    }

    private fun read(marks: List<Mark>, at: Long) {
        val seen = HashSet<Long>()
        for (mark in marks) {
            val message = message(mark) ?: continue
            if (message.unread) messages.setRead(at, message.id)
            seen += message.chat
        }
        for (chat in seen) {
            chats.setMarkedUnread(false, chat)
            after.tell { it.readElsewhere(chat) }
        }
    }

    private fun answered(content: RequestAnswered) {
        val chat = when {
            content.group != null -> chats.byGroup(content.group).executeAsOneOrNull()
            content.aci != null -> chats.byPerson(db.person(content.aci)).executeAsOneOrNull()
            else -> null
        } ?: return
        db.answer(chat, content.answer, after)
    }

    private fun blocked(list: BlockedList) {
        val people = list.acis.mapTo(HashSet()) { db.person(it) } + list.numbers.map { db.person(null, number = it) }
        for (person in db.personQueries.blocked().executeAsList()) if (person !in people) db.personQueries.setBlocked(false, person)
        for (person in people) db.personQueries.setBlocked(true, person)
        for (group in db.grpQueries.blocked().executeAsList()) if (group !in list.groups) db.grpQueries.setBlocked(false, group)
        for (group in list.groups) db.grpQueries.setBlocked(true, group)
    }

    private fun deleted(gone: DeletedForMe.Gone) {
        val chat = when {
            gone.group != null -> chats.byGroup(gone.group).executeAsOneOrNull()
            gone.person != null -> chats.byPerson(db.personAt(gone.person)).executeAsOneOrNull()
            else -> null
        } ?: return
        if (gone.marks == null) {
            messages.clear(chat.id)
            chats.hide(chat.id)
        } else for (mark in gone.marks) message(mark)?.takeIf { it.chat == chat.id }?.let { messages.drop(it.id) }
        after.tell { it.filesGone() }
        after.tell { it.readElsewhere(chat.id) }
    }
}

/** Applies an answer to a message request, wherever it was given. */
internal fun SottoDb.answer(chat: Chat, answer: RequestAnswered.Answer, after: After) {
    val block = answer == RequestAnswered.Answer.BLOCK || answer == RequestAnswered.Answer.BLOCK_AND_DELETE
    val delete = answer == RequestAnswered.Answer.DELETE || answer == RequestAnswered.Answer.BLOCK_AND_DELETE
    if (answer == RequestAnswered.Answer.OTHER) return
    chatQueries.setRequest(false, chat.id)
    val person = chat.person
    val group = chat.grp
    if (person != null) {
        personQueries.setKnown(answer == RequestAnswered.Answer.ACCEPT, person)
        personQueries.setBlocked(block, person)
    } else if (group != null) grpQueries.setBlocked(block, group)
    if (delete) {
        messageQueries.clear(chat.id)
        chatQueries.hide(chat.id)
        after.tell { it.filesGone() }
    }
}
