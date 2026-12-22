// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

import com.serigalan.sotto.model.Details
import com.serigalan.sotto.model.Event
import com.serigalan.sotto.model.MessageKind
import com.serigalan.sotto.model.MessageState
import com.serigalan.sotto.model.Standing
import com.serigalan.sotto.store.SottoDb

/** The chat with a person, added if need be. */
fun SottoDb.chatWith(person: Long): Long {
    chatQueries.byPerson(person).executeAsOneOrNull()?.let { return it.id }
    chatQueries.add(person, null)
    return chatQueries.lastId().executeAsOne()
}

/** The chat of a group, added if need be together with the group. */
fun SottoDb.chatOf(group: GroupRef): Long {
    chatQueries.byGroup(group.id).executeAsOneOrNull()?.let { return it.id }
    grpQueries.add(group.id, group.masterKey.array, Standing.UNKNOWN)
    chatQueries.add(null, group.id)
    return chatQueries.lastId().executeAsOne()
}

/** The last row added to the messages. */
internal fun SottoDb.lastMessage(): Long = messageQueries.lastId().executeAsOne()

/** News of a chat, such as a missed call; [author] is who caused it. */
fun SottoDb.addEvent(chat: Long, author: Long, event: Event, at: Long, now: Long, unread: Boolean = false): Long {
    messageQueries.add(
        chat, author, outgoing = author == self, sent_at = at, received_at = now, kind = MessageKind.EVENT, state = MessageState.RECEIVED,
        body = "", details = Details(event = event), unread = unread, timer = 0, expires_at = null, viewed = null,
    )
    val id = lastMessage()
    chatQueries.touch(at, chat)
    return id
}

/**
 * The safety number with someone changed. Their chat says so; true when the user had compared the old number, so
 * that the new one has to be accepted before anything is sent.
 */
fun SottoDb.noteNewKey(aci: String, now: Long): Boolean {
    val person = personQueries.byAci(aci).executeAsOneOrNull() ?: return false
    val chat = chatQueries.byPerson(person.id).executeAsOneOrNull()
    if (chat != null && chat.active_at > 0) addEvent(chat.id, person.id, Event.NewKey, now, now)
    if (person.verified) personQueries.setVerified(false, person.id)
    return person.verified
}
