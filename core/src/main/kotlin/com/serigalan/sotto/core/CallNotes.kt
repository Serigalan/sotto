// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

import com.serigalan.sotto.model.CallResult
import com.serigalan.sotto.model.Event
import com.serigalan.sotto.store.Message_row
import com.serigalan.sotto.store.SottoDb
import com.serigalan.sotto.store.Store

/** How far back a call is looked for that may be noted already. */
private const val LATEST = 60L

/** The entry for the call with this number in a chat, if there is one. */
internal fun SottoDb.noted(chat: Long, number: Long): Message_row? =
    messageQueries.newest(chat, LATEST).executeAsList().find { (it.details.event as? Event.Call)?.id == number }

/** The chat a call belongs to; calls with a link have none. */
internal fun SottoDb.chatOf(partner: Partner): Long? = when (partner) {
    is Partner.Person -> chatWith(partner.person)
    is Partner.Group -> chatQueries.byGroup(partner.id).executeAsOneOrNull()?.id
    is Partner.Link -> null
}

/**
 * Notes a call in its chat, begun [by] someone or by us. Each call has one entry, however many devices tell of it.
 */
internal suspend fun noteCall(store: Store, notices: Notices, partner: Partner, by: Long?, result: CallResult, number: Long?, at: Long, now: Long) {
    val new = store.write { noteCall(partner, by, result, number, at, now) }
    if (new != null && result == CallResult.MISSED) notices.arrived(new)
}

/** The entry if there is something new to tell with it, or null. */
internal fun SottoDb.noteCall(partner: Partner, by: Long?, result: CallResult, number: Long?, at: Long, now: Long): Long? {
    val chat = chatOf(partner) ?: return null
    val old = number?.let { noted(chat, it) }
    if (old != null) {
        val event = old.details.event as Event.Call
        if (result <= event.result) return null
        messageQueries.setDetails(old.details.copy(event = event.copy(result = result)), old.id)
        if (result == CallResult.MISSED) messageQueries.setUnread(old.id) else if (old.unread) messageQueries.setRead(now, old.id)
        return old.id
    }
    return addEvent(chat, by ?: self, Event.Call(group = partner is Partner.Group, result = result, id = number), at, now, unread = result == CallResult.MISSED)
}
