// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

import com.serigalan.sotto.model.Event
import com.serigalan.sotto.model.AttachmentState
import com.serigalan.sotto.model.MessageKind
import com.serigalan.sotto.model.MessageState
import com.serigalan.sotto.model.Quote
import com.serigalan.sotto.store.SottoDb

/** How far taking over a history is, for whoever waits for it. */
sealed interface HistoryStep {
    /** The main device is still putting it together. */
    data object Waiting : HistoryStep

    data class Loading(val percent: Int) : HistoryStep

    data class Reading(val messages: Int) : HistoryStep
}

/**
 * A message from a history: that of the main device for a new one, or a backup. People are rows of the database
 * here, since those of long ago may be known by no more than a number.
 */
class Past(
    val chat: Long,
    val author: Long,
    val sentAt: Long,
    val receivedAt: Long,
    /** What it says; its quote stands in [quote] instead. */
    val draft: Draft,
    val quote: Quote? = null,
    val unread: Boolean = false,
    val expiresAt: Long? = null,
    /** For a photo to be seen once: whether it was. */
    val viewed: Boolean = false,
    /** The times of its edits, in order. */
    val edits: List<Long> = emptyList(),
    val reactions: List<Reaction> = emptyList(),
    val votes: List<Vote> = emptyList(),
    val reached: List<Reached> = emptyList(),
) {
    class Reaction(val person: Long, val emoji: String, val at: Long)
    class Vote(val person: Long, val choices: List<Int>, val count: Long)
    class Reached(val person: Long, val state: MessageState, val at: Long, val sealed: Boolean)
}

/** Adds a message of a history. False when it is here already, so that a history can be read again after a break. */
fun SottoDb.restore(past: Past, now: Long): Boolean {
    val q = messageQueries
    if (past.expiresAt != null && past.expiresAt <= now) return false
    val draft = past.draft
    val here = q.namedIn(past.chat, past.author, past.sentAt).executeAsOneOrNull()
    if (here != null) {
        // Its files may be gone by now, and lie beside the history.
        val files = attachmentQueries.of(here).executeAsList()
        draft.files.forEachIndexed { i, file -> files.find { it.place == i.toLong() && it.state != AttachmentState.HERE && it.size == file.size }?.let { attachmentQueries.setLocal(file.localKey?.array, file.hash?.array, it.id) } }
        return false
    }
    val mine = past.author == self
    q.add(
        chat = past.chat, author = past.author, outgoing = mine, sent_at = past.sentAt, received_at = past.receivedAt,
        kind = if (draft.poll != null) MessageKind.POLL else MessageKind.TEXT, state = if (mine) MessageState.SENT else MessageState.RECEIVED,
        body = draft.text, details = detailsOf(draft).copy(quote = past.quote), unread = past.unread && !mine, timer = draft.timer,
        expires_at = past.expiresAt, viewed = if (draft.viewOnce) (if (past.viewed) 1 else 0) else null,
    )
    val id = lastMessage()
    addFiles(id, draft, if (past.viewed) AttachmentState.GONE else AttachmentState.OFFERED)
    for (edit in past.edits) q.addRevision(id, edit)
    past.edits.lastOrNull()?.let { q.setText(draft.text, q.byId(id).executeAsOne().details, it, id) }
    for (reaction in past.reactions) q.react(id, reaction.person, reaction.emoji, reaction.at)
    for (vote in past.votes) q.vote(id, vote.person, vote.count, vote.choices.joinToString(","))
    for (reached in past.reached) {
        q.expect(id, reached.person, MessageState.WAITING)
        q.setSent(if (reached.state == MessageState.FAILED) MessageState.FAILED else MessageState.SENT, reached.sealed, id, reached.person)
        if (reached.state == MessageState.DELIVERED) q.setDelivered(reached.at, id, reached.person)
        if (reached.state == MessageState.READ) q.setSeen(reached.at, id, reached.person)
    }
    if (mine) settle(id)
    chatQueries.touch(past.sentAt, past.chat)
    return true
}

/** Adds news of a chat from a history, unless they are here already. */
fun SottoDb.restore(chat: Long, author: Long, event: Event, at: Long, unread: Boolean, now: Long): Boolean {
    if (messageQueries.eventAt(chat, at).executeAsOne() > 0) return false
    addEvent(chat, author, event, at, now, unread)
    return true
}

/** Signal keeps files for 45 days. So those of the last weeks of a history are fetched right away, before it is too late. */
fun SottoDb.fetchRecentFiles(now: Long) {
    for (file in attachmentQueries.offeredSince(LOAD_AT_ONCE, now - KEPT_BY_SIGNAL).executeAsList()) todo(Work.LoadFile(file), now, once = true)
}

/** For how long after it was sent a file can be had from Signal. */
const val KEPT_BY_SIGNAL = 45 * 24 * 3_600_000L
