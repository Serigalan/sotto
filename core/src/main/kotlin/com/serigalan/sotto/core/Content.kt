// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

import com.serigalan.sotto.model.AttachmentKind
import com.serigalan.sotto.model.ContactCard
import com.serigalan.sotto.model.LinkPreview
import com.serigalan.sotto.model.Other
import com.serigalan.sotto.model.Poll
import com.serigalan.sotto.model.TextSpan

/**
 * What goes from device to device, in Sotto's own words. The module `signal` turns it into Signal's wire format
 * and back, so nothing else needs to know that format. People are named by their ACI here.
 */
sealed interface Content

/** A group as a message names it; [id] follows from [masterKey]. */
data class GroupRef(val id: String, val masterKey: Bytes, val revision: Long, val change: Bytes? = null)

/** Part of a chat: with the group if there is one, else with whoever is at the other end. */
sealed interface ChatContent : Content {
    val group: GroupRef?
}

/** What a message says. */
data class Draft(
    val text: String = "",
    val styles: List<TextSpan> = emptyList(),
    val mentions: List<Named> = emptyList(),
    val quote: Quoted? = null,
    val files: List<Attached> = emptyList(),
    val link: LinkPreview? = null,
    val cards: List<ContactCard> = emptyList(),
    val poll: Poll? = null,
    val viewOnce: Boolean = false,
    val other: Other? = null,
    /** Seconds after which it disappears, and the version of that choice in a chat with one person. */
    val timer: Long = 0,
    val timerVersion: Long? = null,
)

/** Someone mentioned at a place of a text. */
data class Named(val start: Int, val length: Int, val aci: String)

data class Quoted(
    val author: String,
    val sentAt: Long,
    val text: String = "",
    val mentions: List<Named> = emptyList(),
    val file: AttachmentKind? = null,
    val poll: Boolean = false,
)

/** A file of a message; [remote] is where Signal keeps it, readable for the module `signal` only. */
data class Attached(
    val kind: AttachmentKind,
    val contentType: String,
    val name: String?,
    val size: Long,
    val width: Long? = null,
    val height: Long? = null,
    val duration: Long? = null,
    val remote: Bytes,
    /** What the file itself comes to, where that is known beforehand. */
    val hash: Bytes? = null,
    /** With what it can be opened where it lies beside a backup. */
    val localKey: Bytes? = null,
    /** Nobody has it any more. */
    val gone: Boolean = false,
)

data class Written(override val group: GroupRef?, val draft: Draft) : ChatContent

/** A new text for the message of the same author sent at [target]. */
data class Edited(override val group: GroupRef?, val target: Long, val draft: Draft) : ChatContent

data class Reacted(override val group: GroupRef?, val author: String, val target: Long, val emoji: String, val gone: Boolean) : ChatContent

/** Deleted for everyone, by its author or, with [author], by an admin of the group. */
data class Deleted(override val group: GroupRef?, val target: Long, val author: String? = null) : ChatContent

/** An admin removed people from a group together with everything they wrote there. */
data class MembersErased(override val group: GroupRef, val people: List<String>) : ChatContent

data class Voted(override val group: GroupRef?, val author: String, val target: Long, val choices: List<Int>, val count: Long) : ChatContent

data class PollClosed(override val group: GroupRef?, val target: Long) : ChatContent

data class TimerSet(override val group: GroupRef?, val seconds: Long, val version: Long?) : ChatContent

/** Only tells the sender's profile key. */
data class KeyShown(override val group: GroupRef?) : ChatContent

/** Something about the group changed; [GroupRef.change] may say what. */
data class GroupChanged(override val group: GroupRef) : ChatContent

data class GroupCallNews(override val group: GroupRef, val era: String?) : ChatContent

data class Typing(val group: String?, val started: Boolean) : Content

data class Receipt(val kind: Kind, val times: List<Long>) : Content {
    enum class Kind { DELIVERED, READ, VIEWED }
}

/** A signal for the calling engine; the bytes are its own. */
data class CallSignal(
    val kind: Kind, val callId: Long, val data: Bytes? = null, val video: Boolean = false, val hangup: Hangup = Hangup.NORMAL,
    /** With a hangup: which device of ours or theirs is meant. */
    val device: Int? = null,
    /** With what phones in a call of several say: that it cannot wait, such as ringing. */
    val urgent: Boolean = false,
) {
    enum class Kind { OFFER, ANSWER, ICE, HANGUP, BUSY, OPAQUE }

    /** In the order of their numbers on the wire. */
    enum class Hangup { NORMAL, ACCEPTED, DECLINED, BUSY, NEED_PERMISSION }
}

/** Several signals in one message, such as routes of a call. */
data class CallSignals(val signals: List<CallSignal>, val forDevice: Int?) : Content

/** Asks for a message again that could not be opened; the bytes are libsignal's. */
data class Unopened(val error: Bytes) : Content

/** Makes devices agree on a new session and says nothing. */
data object Nothing : Content

/** Between the devices of one account. */
sealed interface SyncContent : Content

/** Names a message on every device. */
data class Mark(val author: String, val sentAt: Long)

/** Another device of ours sent [content] to [to], or to the group it names. */
data class SentCopy(
    val to: String?,
    val sentAt: Long,
    val content: ChatContent,
    /** The addresses of those who got it, and whether sealed. */
    val reached: Map<String, Boolean>,
    /** Since when a disappearing message runs. */
    val timerSince: Long? = null,
    val update: Boolean = false,
) : SyncContent

data class ReadCopy(val marks: List<Mark>) : SyncContent
data class ViewedCopy(val marks: List<Mark>) : SyncContent
data class OnceOpened(val mark: Mark) : SyncContent

/** A message request was answered; [aci] or [group] names the chat. */
data class RequestAnswered(val aci: String?, val group: String?, val answer: Answer) : SyncContent {
    enum class Answer { ACCEPT, DELETE, BLOCK, BLOCK_AND_DELETE, OTHER }
}

data class BlockedList(val acis: List<String>, val numbers: List<String>, val groups: List<String>) : SyncContent

/** A contact was removed on another device of ours. */
data class ContactGone(val aci: String?) : SyncContent

/** Something of the account is to be read from the server again. */
data class ReadAgain(val what: What) : SyncContent {
    enum class What { PROFILE, STORAGE }
}

data class AccountKeys(val pool: String, val mediaKey: Bytes?) : SyncContent
data class Choices(val readReceipts: Boolean?, val typing: Boolean?, val linkPreviews: Boolean?) : SyncContent

/** Messages or whole chats were deleted on another device of ours, only for ourselves. */
data class DeletedForMe(val chats: List<Gone>) : SyncContent {
    /** The chat, by the address of a person or by group, and its messages; a null list means all of it. */
    data class Gone(val person: String?, val group: String?, val marks: List<Mark>?)
}

data class VerifiedCopy(val aci: String, val key: Bytes, val verified: Boolean) : SyncContent

/** The contacts of the main device, as a file. */
data class ContactsCopy(val remote: Bytes) : SyncContent

/** Asks the main device for something. */
data class Ask(val what: What) : SyncContent {
    enum class What { CONTACTS, BLOCKED, CONFIGURATION, KEYS }
}

/** What happened to a call on another device: with someone, by account, with a group, by id, or with a link. */
data class CallCopy(val callId: Long, val aci: String?, val group: String?, val room: Bytes?, val video: Boolean, val outgoing: Boolean, val accepted: Boolean?, val at: Long) : SyncContent

data class CallLinkCopy(val rootKey: Bytes, val adminKey: Bytes?) : SyncContent

/** Who sent something, and from which device. */
data class Sender(val aci: String, val device: Int, val number: String? = null)

/** An opened envelope. */
class Letter(
    val from: Sender,
    val sentAt: Long,
    val serverAt: Long,
    val content: Content,
    /** Came without the server learning who sent it. */
    val sealed: Boolean,
    /** How long it lay on the server until we could be reached, in milliseconds. */
    val waited: Long = 0,
    val profileKey: Bytes? = null,
)
