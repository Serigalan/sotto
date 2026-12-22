// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

import com.serigalan.sotto.model.Mention
import com.serigalan.sotto.store.Message
import com.serigalan.sotto.store.SottoDb

/** The other way round from filing: what is kept here, as the wire names it. */
internal fun SottoDb.draftOf(message: Message): Draft {
    val details = message.details
    val files = attachmentQueries.of(message.id).executeAsList()
    // All of a long text is in a file; the message itself only has its beginning, for those who cannot load it.
    val long = files.any { it.content_type == LONG_TEXT }
    return Draft(
        text = if (long) message.body.beginning() else message.body,
        styles = details.styles,
        mentions = named(details.mentions),
        quote = details.quote?.let { Quoted(aciOf(it.author), it.sentAt, it.text, named(it.mentions), it.file, it.poll) },
        files = files.mapNotNull { file ->
            file.remote?.let { Attached(file.kind, file.content_type, file.name, file.size, file.width, file.height, file.duration, Bytes(it)) }
        },
        link = details.link,
        cards = details.cards,
        poll = details.poll,
        viewOnce = message.viewed != null,
        timer = message.timer,
        timerVersion = chatQueries.byId(message.chat).executeAsOne().takeIf { it.person != null }?.timer_version,
    )
}

/** The type of the file a long text is in. */
const val LONG_TEXT = "text/x-signal-plain"

/** How many bytes of text a message itself may have. */
const val MOST_TEXT = 2048

/** As much of a text as a message itself may have, without cutting a character in two. */
internal fun String.beginning(): String {
    var bytes = 0
    var at = 0
    while (at < length) {
        val point = codePointAt(at)
        bytes += if (point < 0x80) 1 else if (point < 0x800) 2 else if (point < 0x10000) 3 else 4
        if (bytes > MOST_TEXT) break
        at += Character.charCount(point)
    }
    return substring(0, at)
}

/** Someone without an ACI cannot be named on the wire; the text then keeps its mark. */
private fun SottoDb.named(mentions: List<Mention>) = mentions.mapNotNull { m -> aciOrNull(m.person)?.let { Named(m.start, m.length, it) } }

/** The group of a chat as messages name it; null for a chat with one person. */
internal fun SottoDb.groupRef(chat: Long, change: Bytes? = null): GroupRef? {
    val id = chatQueries.byId(chat).executeAsOne().grp ?: return null
    val group = grpQueries.byId(id).executeAsOne()
    return GroupRef(id, Bytes(group.master_key), group.revision.coerceAtLeast(0), change)
}

/** What a [Change] is on the wire. Null when the message it is about is gone. */
internal fun SottoDb.contentOf(chat: Long, change: Change): ChatContent? {
    val group = groupRef(chat)
    return when (change) {
        is Change.Edit -> messageQueries.byId(change.message).executeAsOneOrNull()?.let { Edited(group, change.target, draftOf(it)) }
        is Change.React -> Reacted(group, change.author, change.target, change.emoji, change.gone)
        is Change.Delete -> Deleted(group, change.target, change.author)
        is Change.Vote -> Voted(group, change.author, change.target, change.choices, change.count)
        is Change.ClosePoll -> PollClosed(group, change.target)
        is Change.SetTimer -> TimerSet(group, change.seconds, change.version)
        Change.ShowKey -> KeyShown(group)
        is Change.GroupNews -> groupRef(chat, change.change?.let(Bytes::ofBase64))?.let(::GroupChanged)
    }
}
