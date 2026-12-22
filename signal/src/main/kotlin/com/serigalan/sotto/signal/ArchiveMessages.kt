// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.LONG_TEXT
import com.serigalan.sotto.core.self
import com.serigalan.sotto.model.AttachmentKind
import com.serigalan.sotto.model.AttachmentState
import com.serigalan.sotto.model.ContactCard
import com.serigalan.sotto.model.Details
import com.serigalan.sotto.model.Mention
import com.serigalan.sotto.model.MessageState
import com.serigalan.sotto.model.Other
import com.serigalan.sotto.model.Quote as KeptQuote
import com.serigalan.sotto.model.TextStyle
import com.serigalan.sotto.store.Attachment
import com.serigalan.sotto.store.Delivery
import com.serigalan.sotto.store.Message
import com.serigalan.sotto.store.Reaction as KeptReaction
import com.serigalan.sotto.store.SottoDb
import com.serigalan.sotto.store.Vote
import java.security.MessageDigest
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.signal.archive.proto.BodyRange
import org.signal.archive.proto.ChatItem
import org.signal.archive.proto.ChatUpdateMessage
import org.signal.archive.proto.ContactAttachment
import org.signal.archive.proto.ContactMessage
import org.signal.archive.proto.DirectStoryReplyMessage
import org.signal.archive.proto.FilePointer
import org.signal.archive.proto.LinkPreview
import org.signal.archive.proto.MessageAttachment
import org.signal.archive.proto.Poll
import org.signal.archive.proto.Quote
import org.signal.archive.proto.Reaction
import org.signal.archive.proto.SendStatus
import org.signal.archive.proto.SimpleChatUpdate
import org.signal.archive.proto.StandardMessage
import org.signal.archive.proto.Text
import org.signal.archive.proto.ViewOnceMessage
import org.whispersystems.signalservice.internal.push.AttachmentPointer

/** The messages of a history that is written; [numbers] knows the people in it. */
internal class ArchiveMessages(private val db: SottoDb, private val now: Long, private val goal: ArchiveFor, private val numbers: ToArchive) {
    private val self = db.self
    private val events = EventsToArchive(db, numbers)

    /** See [ToArchive.files]. */
    val files = LinkedHashMap<String, String>()

    /** What hangs on the messages of one page, asked for at once. */
    private inner class Page(ids: List<Long>) {
        val messages = db.messageQueries.allOf(ids).executeAsList().associateBy { it.id }
        val files: Map<Long, List<Attachment>> = db.attachmentQueries.allIn(ids).executeAsList().groupBy { it.message }
        val edits: Map<Long, List<Long>> = db.messageQueries.revisionsIn(ids).executeAsList().groupBy({ it.message }, { it.sent_at })
        val reactions: Map<Long, List<KeptReaction>> = db.messageQueries.reactionsIn(ids).executeAsList().groupBy { it.message }
        val deliveries: Map<Long, List<Delivery>> = db.messageQueries.deliveriesIn(ids).executeAsList().groupBy { it.message }
        val votes: Map<Long, List<Vote>> = db.messageQueries.votesIn(ids).executeAsList().groupBy { it.message }
    }

    /** The messages with these numbers, each with its chat. What cannot be said in this format is left out. */
    fun items(ids: List<Long>): List<Pair<Long, ChatItem>> {
        val page = Page(ids)
        return ids.mapNotNull { id -> page.messages[id]?.let { row -> item(row, page)?.let { row.chat to it } } }
    }

    private fun item(row: Message, page: Page): ChatItem? {
        val ends = row.expires_at
        // What disappears within a day is of no use in a backup, and Signal does not take it.
        if (ends != null && ends <= now + (if (goal == ArchiveFor.DEVICE) 0 else SOON)) return null
        val author = numbers.person(row.author)
        val event = row.details.event
        if (event != null) {
            val update = events.update(row, event) ?: return null
            return ChatItem(chatId = row.chat, authorId = author, dateSent = row.sent_at, directionless = ChatItem.DirectionlessMessageDetails(), updateMessage = update)
        }
        if (row.details.other == Other.NEWER) return ChatItem(
            chatId = row.chat, authorId = author, dateSent = row.sent_at, directionless = ChatItem.DirectionlessMessageDetails(),
            updateMessage = ChatUpdateMessage(simpleUpdate = SimpleChatUpdate(SimpleChatUpdate.Type.UNSUPPORTED_PROTOCOL_MESSAGE)),
        )
        val bare = ChatItem(
            chatId = row.chat, authorId = author, dateSent = row.sent_at,
            expiresInMs = (row.timer * 1000).takeIf { it > 0 }, expireStartDate = if (ends != null && row.timer > 0) ends - row.timer * 1000 else null,
            incoming = if (row.outgoing) null else ChatItem.IncomingMessageDetails(dateReceived = row.received_at, read = !row.unread),
            outgoing = if (row.outgoing) ChatItem.OutgoingMessageDetails(sendStatus = page.deliveries[row.id]?.map(::status) ?: listOfNotNull(status(row)), dateReceived = row.received_at) else null,
        )
        val item = said(bare, row, page) ?: return null
        val edits = page.edits[row.id].orEmpty().filter { it > row.sent_at }
        val last = item.standardMessage
        if (edits.isEmpty() || last == null) return item
        // Others may refer to any version. What the earlier ones said is not kept, so they say what the last one does.
        val earlier = item.copy(standardMessage = last.copy(reactions = emptyList()))
        return item.copy(dateSent = edits.last(), revisions = (listOf(row.sent_at) + edits.dropLast(1)).map { earlier.copy(dateSent = it) })
    }

    private fun said(bare: ChatItem, row: Message, page: Page): ChatItem? {
        val details = row.details
        val reactions = page.reactions[row.id].orEmpty().mapIndexed { i, r -> Reaction(r.emoji, numbers.person(r.person), r.sent_at, i + 1L) }
        val (texts, files) = page.files[row.id].orEmpty().partition { it.content_type == LONG_TEXT }
        // A text that is here as a whole stands in the message itself.
        val long = texts.firstOrNull()?.takeIf { it.state != AttachmentState.HERE }
        details.poll?.let { poll ->
            val votes = page.votes[row.id].orEmpty().map { vote -> vote to vote.choices.split(',').mapNotNull(String::toIntOrNull) }
            val options = poll.options.mapIndexed { i, option -> Poll.PollOption(option, votes.filter { i in it.second }.map { (vote, _) -> Poll.PollOption.PollVote(numbers.person(vote.person), vote.count.toInt()) }) }
            return bare.copy(poll = Poll(row.body, poll.several, options, poll.ended, reactions))
        }
        if (row.viewed != null) return bare.copy(viewOnceMessage = ViewOnceMessage(files.firstOrNull()?.takeIf { row.viewed == 0L }?.let(::file), reactions))
        details.cards.firstOrNull()?.let { return bare.copy(contactMessage = ContactMessage(card(it), reactions)) }
        val text = text(row.body, details, long != null)
        return when (details.other) {
            Other.STORY_REPLY -> bare.copy(directStoryReplyMessage = DirectStoryReplyMessage(textReply = DirectStoryReplyMessage.TextReply(text ?: return null), reactions = reactions))
            // What a sticker or a payment was made of is not kept here.
            Other.STICKER, Other.PAYMENT, Other.GIFT, Other.NEWER -> null
            null -> if (text == null && files.isEmpty()) null else bare.copy(
                standardMessage = StandardMessage(
                    // A quote of something that has no words here, such as a sticker, is no quote to others.
                    quote = details.quote?.takeIf { it.text.isNotEmpty() || it.file != null }?.let(::quote), text = text, attachments = files.map(::file), longText = long?.let(::pointer), reactions = reactions,
                    linkPreview = listOfNotNull(details.link?.let { LinkPreview(it.url, it.title, description = it.about) }),
                ),
            )
        }
    }

    private fun text(body: String, details: Details, long: Boolean): Text? {
        if (body.isEmpty()) return null
        val styles = details.styles.map { span ->
            val style = when (span.style) {
                TextStyle.BOLD -> BodyRange.Style.BOLD
                TextStyle.ITALIC -> BodyRange.Style.ITALIC
                TextStyle.SPOILER -> BodyRange.Style.SPOILER
                TextStyle.STRIKETHROUGH -> BodyRange.Style.STRIKETHROUGH
                TextStyle.MONOSPACE -> BodyRange.Style.MONOSPACE
            }
            BodyRange(span.start, span.length, style = style)
        }
        return Text(if (long) shortened(body, BESIDE_LONG_TEXT) else shortened(body, LONGEST), styles + mentions(details.mentions))
    }

    private fun mentions(mentions: List<Mention>) = mentions.mapNotNull { m -> numbers.aci(m.person)?.let { BodyRange(m.start, m.length, mentionAci = it) } }

    private fun quote(quote: KeptQuote) = Quote(
        targetSentTimestamp = quote.sentAt.takeIf { it > 0 }, authorId = numbers.person(quote.author),
        text = quote.text.ifEmpty { null }?.let { Text(shortened(it, BESIDE_LONG_TEXT), mentions(quote.mentions)) },
        attachments = listOfNotNull(quote.file?.let { kind ->
            Quote.QuotedAttachment(
                contentType = when (kind) {
                    AttachmentKind.PHOTO -> "image/jpeg"
                    AttachmentKind.VOICE -> "audio/aac"
                    AttachmentKind.FILE -> "application/octet-stream"
                },
            )
        }),
        type = if (quote.poll) Quote.Type.POLL else Quote.Type.NORMAL,
    )

    private fun card(card: ContactCard) = ContactAttachment(
        name = ContactAttachment.Name(givenName = card.name), number = card.numbers.map { ContactAttachment.Phone(it, ContactAttachment.Phone.Type.MOBILE) },
    )

    private fun file(row: Attachment) = MessageAttachment(
        pointer = pointer(row), wasDownloaded = row.state == AttachmentState.HERE,
        flag = when {
            row.kind == AttachmentKind.VOICE -> MessageAttachment.Flag.VOICE_MESSAGE
            (remote(row)?.flags ?: 0) and AttachmentPointer.Flags.GIF.value != 0 -> MessageAttachment.Flag.GIF
            (remote(row)?.flags ?: 0) and AttachmentPointer.Flags.BORDERLESS.value != 0 -> MessageAttachment.Flag.BORDERLESS
            else -> MessageAttachment.Flag.NONE
        },
        clientUuid = remote(row)?.clientUuid?.takeIf { it.size == 16 },
    )

    private fun remote(row: Attachment): AttachmentPointer? = row.remote?.let(AttachmentPointer.ADAPTER::decode)

    /** Where a file is: beside the history, on Signal's servers, or nowhere any more. */
    private fun pointer(row: Attachment): FilePointer {
        val remote = remote(row)
        val local = row.file_key?.takeIf { row.state == AttachmentState.HERE && row.file_ != null }
        val hash = row.file_hash?.toByteString()
        val digest = remote?.digest?.takeIf { it.size == 32 }
        val key = remote?.key?.takeIf { it.size == 64 } ?: local?.toByteString()
        val cdn = remote?.cdnKey?.ifEmpty { null }.takeIf { row.state != AttachmentState.GONE }
        if (goal == ArchiveFor.FOLDER && local != null && hash != null) files[localName(row.file_hash!!, local)] = row.file_!!
        val place = if (key == null || (hash == null && digest == null) || (local == null && cdn == null)) FilePointer.LocatorInfo() else FilePointer.LocatorInfo(
            key = key, plaintextHash = hash, encryptedDigest = digest.takeIf { hash == null }, size = row.size.toInt(),
            transitCdnKey = cdn, transitCdnNumber = cdn?.let { remote?.cdnNumber ?: 0 }, transitTierUploadTimestamp = cdn?.let { remote?.uploadTimestamp?.takeIf { it > 0 } },
            localKey = local?.takeIf { goal == ArchiveFor.FOLDER && hash != null }?.toByteString(),
        )
        return FilePointer(
            contentType = row.content_type, fileName = row.name, width = row.width?.toInt(), height = row.height?.toInt(), caption = remote?.caption, blurHash = remote?.blurHash,
            incrementalMac = remote?.incrementalMac?.takeIf { it.size > 0 && (remote.chunkSize ?: 0) > 0 }, incrementalMacChunkSize = remote?.chunkSize?.takeIf { it > 0 && (remote.incrementalMac?.size ?: 0) > 0 },
            audioDurationSeconds = row.duration?.let { it / 1000f }, locatorInfo = place,
        )
    }

    private fun status(row: Delivery) = SendStatus(
        recipientId = numbers.person(row.person), timestamp = row.read_at ?: row.delivered_at ?: 0,
        pending = if (row.state == MessageState.WAITING) SendStatus.Pending() else null, sent = if (row.state == MessageState.SENT || row.state == MessageState.RECEIVED) SendStatus.Sent(row.was_sealed) else null,
        delivered = if (row.state == MessageState.DELIVERED) SendStatus.Delivered(row.was_sealed) else null, read = if (row.state == MessageState.READ) SendStatus.Read(row.was_sealed) else null,
        failed = if (row.state == MessageState.FAILED) SendStatus.Failed(SendStatus.Failed.FailureReason.NETWORK) else null,
    )

    /** A message of which only the state as a whole is known, such as a note to oneself. */
    private fun status(row: Message): SendStatus? {
        val person = db.chatQueries.byId(row.chat).executeAsOne().person ?: return null
        val state = if (person == self) MessageState.READ else row.state
        return status(Delivery(row.id, person, state, false, null, row.received_at.takeIf { state == MessageState.READ }))
    }

    companion object {
        private const val SOON = 24 * 3_600_000L

        /** As many bytes as Signal takes for the text of a message in a history, and beside a file with the whole of it. */
        private const val LONGEST = 128 * 1024
        private const val BESIDE_LONG_TEXT = 2048

        /** The beginning of a text that has at most so many bytes. */
        private fun shortened(text: String, most: Int): String {
            if (text.length * 3 <= most || text.encodeToByteArray().size <= most) return text
            var bytes = 0
            var end = 0
            while (end < text.length) {
                val point = text.codePointAt(end)
                bytes += if (point < 0x80) 1 else if (point < 0x800) 2 else if (point < 0x10000) 3 else 4
                if (bytes > most) break
                end += Character.charCount(point)
            }
            return text.substring(0, end)
        }

        /** The name a file has beside a history. */
        fun localName(hash: ByteArray, key: ByteArray): String =
            MessageDigest.getInstance("SHA-256").run { update(hash); digest(key) }.joinToString("") { "%02x".format(it) }
    }
}
