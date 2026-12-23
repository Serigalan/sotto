// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.words

import com.serigalan.sotto.core.LONG_TEXT
import com.serigalan.sotto.core.spelled
import com.serigalan.sotto.model.AttachmentKind
import com.serigalan.sotto.model.AttachmentState
import com.serigalan.sotto.model.ContactCard
import com.serigalan.sotto.model.TextStyle
import com.serigalan.sotto.store.Attachment
import com.serigalan.sotto.store.Message_row
import com.serigalan.sotto.store.SottoDb
import com.serigalan.sotto.ui.CardUi
import com.serigalan.sotto.ui.FileUi
import com.serigalan.sotto.ui.Mark
import com.serigalan.sotto.ui.MessageUi
import com.serigalan.sotto.ui.OnceUi
import com.serigalan.sotto.ui.PhotoUi
import com.serigalan.sotto.ui.PollUi
import com.serigalan.sotto.ui.Presence
import com.serigalan.sotto.ui.PreviewUi
import com.serigalan.sotto.ui.QuoteUi
import com.serigalan.sotto.ui.R
import com.serigalan.sotto.ui.Span
import com.serigalan.sotto.ui.TextUi
import com.serigalan.sotto.ui.VoiceUi
import com.serigalan.sotto.ui.findCallLink
import com.serigalan.sotto.ui.findPlace
import com.serigalan.sotto.ui.hostOf

/** Makes of the messages of a page what is shown of them; what hangs on them is read for all at once. */
internal class MessageParts(private val db: SottoDb, ids: List<Long>, private val group: Boolean, private val words: Words, private val names: Names) {
    private val reactions = db.messageQueries.reactionsIn(ids).executeAsList().groupBy({ it.message }, { it.emoji })
    private val files = db.attachmentQueries.allIn(ids).executeAsList().filter { it.content_type != LONG_TEXT }.groupBy { it.message }
    private val votes = db.messageQueries.votesIn(ids).executeAsList().groupBy { it.message }

    fun message(row: Message_row): MessageUi {
        val spelled = spelled(row.body, row.details.styles, row.details.mentions, names::mentioned)
        val spans = spelled.styles.map { Span(it.start, it.start + it.length, markOf(it.style)) } + spelled.names.map { Span(it.start, it.start + it.length, Mark.BOLD) }
        val once = once(row)
        val files = if (once != null) emptyList() else files[row.id].orEmpty()
        val poll = poll(row)
        val text = if (poll == null && spelled.text.isNotEmpty()) TextUi(spelled.text, spans) else null
        return MessageUi(
            id = row.id,
            mine = row.outgoing,
            author = if (group && !row.outgoing) names.of(row.author) else null,
            quote = row.details.quote?.let { QuoteUi(names.of(it.author), quoted(it, words, names)) },
            photos = files.filter { it.kind == AttachmentKind.PHOTO }.map(::photo),
            once = once,
            voice = files.firstOrNull { it.kind == AttachmentKind.VOICE }?.let { VoiceUi(it.id, it.duration?.let(words.times::length).orEmpty(), presence(it)) },
            files = files.filter { it.kind == AttachmentKind.FILE }.map { FileUi(it.id, it.name ?: words.file(it.kind), words.about(it.content_type, it.name, it.size), presence(it)) },
            poll = poll,
            cards = row.details.cards.map { CardUi(it.name.ifEmpty { words.text(R.string.contact) }, it.numbers, personOf(it) != null) },
            text = text,
            link = row.details.link?.let { PreviewUi(it.url, it.title, it.about, hostOf(it.url)) },
            place = text?.let { findPlace(it.text) },
            call = text?.let { findCallLink(it.text) },
            note = row.details.other?.let(words::other),
            reactions = counted(reactions[row.id].orEmpty()),
            time = words.times.clock(row.sent_at),
            edited = row.edited_at != null,
            sent = if (row.outgoing) sentOf(row.state) else null,
        )
    }

    private fun once(row: Message_row): OnceUi? {
        val viewed = row.viewed ?: return null
        val video = files[row.id]?.firstOrNull()?.content_type?.startsWith("video/") == true
        return if (row.outgoing) OnceUi.OURS else if (viewed == 1L) OnceUi.VIEWED else if (video) OnceUi.VIDEO else OnceUi.PHOTO
    }

    private fun photo(file: Attachment) = PhotoUi(file.id, file.width?.toInt() ?: 0, file.height?.toInt() ?: 0, presence(file), words.size(file.size))

    private fun poll(row: Message_row): PollUi? {
        val poll = row.details.poll ?: return null
        val chosen = votes[row.id].orEmpty().map { vote -> vote.person to vote.choices.split(',').mapNotNull(String::toIntOrNull) }
        val options = poll.options.mapIndexed { i, text -> PollUi.Option(text, chosen.count { i in it.second }, chosen.any { it.first == names.self && i in it.second }) }
        return PollUi(row.body, options, poll.several, poll.ended, chosen.count { it.second.isNotEmpty() })
    }

    private fun personOf(card: ContactCard): Long? = db.personOf(card, words)

    private fun markOf(style: TextStyle): Mark = when (style) {
        TextStyle.BOLD -> Mark.BOLD
        TextStyle.ITALIC -> Mark.ITALIC
        TextStyle.SPOILER -> Mark.SPOILER
        TextStyle.STRIKETHROUGH -> Mark.STRIKETHROUGH
        TextStyle.MONOSPACE -> Mark.MONOSPACE
    }
}

/** Whoever a contact card is of, if they are known on Signal. */
fun SottoDb.personOf(card: ContactCard, words: Words): Long? = card.numbers.firstNotNullOfOrNull { number ->
    words.e164(number)?.let { personQueries.byNumber(it).executeAsOneOrNull() }?.takeIf { it.aci != null }?.id
}

internal fun presence(file: Attachment): Presence = when (file.state) {
    AttachmentState.OFFERED -> Presence.OFFERED
    AttachmentState.LOADING -> Presence.LOADING
    AttachmentState.HERE -> Presence.HERE
    AttachmentState.GONE -> Presence.GONE
}
