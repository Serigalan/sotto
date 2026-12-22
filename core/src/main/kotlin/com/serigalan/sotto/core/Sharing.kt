// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

import com.serigalan.sotto.store.SottoDb

/** Names of what all devices of the account share, in the list of what it does not know yet. */
object Shared {
    /** Pins, and settings and names of the account itself. */
    const val ACCOUNT = "account"
    fun person(row: Long) = "$PERSON$row"
    fun group(id: String) = "$GROUP$id"
    fun link(key: String) = "$LINK$key"

    /** The row of the person, the id of the group or the key of the call link such a name is about. */
    fun personIn(what: String): Long? = if (what.startsWith(PERSON)) what.removePrefix(PERSON).toLongOrNull() else null
    fun groupIn(what: String): String? = if (what.startsWith(GROUP)) what.removePrefix(GROUP) else null

    fun linkIn(what: String): String? = if (what.startsWith(LINK)) what.removePrefix(LINK) else null

    private const val PERSON = "person:"
    private const val GROUP = "group:"
    private const val LINK = "link:"
}

/** The archive, the unread mark and the like of a chat were changed here; the other devices are to follow. */
fun SottoDb.shareChat(chat: Long, now: Long) {
    val row = chatQueries.byId(chat).executeAsOneOrNull() ?: return
    val group = row.grp
    share(if (group != null) Shared.group(group) else if (row.person == self) Shared.ACCOUNT else Shared.person(row.person!!), now)
}

fun SottoDb.share(what: String, now: Long) {
    unsavedQueries.note(what)
    todo(Work.WriteStorage, now, once = true)
}

/** Whether something was changed here and is not in the account's storage yet: then what stands there is old. */
internal fun SottoDb.isShared(what: String): Boolean = unsavedQueries.isNoted(what).executeAsOne() > 0
