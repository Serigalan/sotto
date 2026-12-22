// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Attached
import com.serigalan.sotto.core.CallSignal
import com.serigalan.sotto.core.CallSignals
import com.serigalan.sotto.core.ChatContent
import com.serigalan.sotto.core.Content
import com.serigalan.sotto.core.Deleted
import com.serigalan.sotto.core.Draft
import com.serigalan.sotto.core.Edited
import com.serigalan.sotto.core.GroupCallNews
import com.serigalan.sotto.core.GroupChanged
import com.serigalan.sotto.core.GroupRef
import com.serigalan.sotto.core.KeyShown
import com.serigalan.sotto.core.MembersErased
import com.serigalan.sotto.core.Named
import com.serigalan.sotto.core.Nothing
import com.serigalan.sotto.core.PollClosed
import com.serigalan.sotto.core.Quoted
import com.serigalan.sotto.core.Reacted
import com.serigalan.sotto.core.Receipt
import com.serigalan.sotto.core.TimerSet
import com.serigalan.sotto.core.Typing
import com.serigalan.sotto.core.Unopened
import com.serigalan.sotto.core.Voted
import com.serigalan.sotto.core.Written
import com.serigalan.sotto.model.AttachmentKind
import com.serigalan.sotto.model.ContactCard
import com.serigalan.sotto.model.LinkPreview
import com.serigalan.sotto.model.Other
import com.serigalan.sotto.model.Poll
import com.serigalan.sotto.model.TextSpan
import com.serigalan.sotto.model.TextStyle
import okio.ByteString.Companion.toByteString
import org.whispersystems.signalservice.internal.push.AttachmentPointer
import org.whispersystems.signalservice.internal.push.BodyRange
import org.whispersystems.signalservice.internal.push.CallMessage
import org.whispersystems.signalservice.internal.push.Content as WireContent
import org.whispersystems.signalservice.internal.push.DataMessage
import org.whispersystems.signalservice.internal.push.ReceiptMessage
import org.whispersystems.signalservice.internal.push.TypingMessage

/** Turns what came over the wire into [Content]. Whatever Sotto has no use for becomes null. */
internal object FromWire {
    /** The version of messages this app understands: polls. Newer ones are shown as such. */
    private const val UNDERSTOOD = 8
    private const val TIMER_FLAG = 2
    private const val KEY_FLAG = 4

    fun read(content: WireContent): Content? = when {
        content.dataMessage != null -> chat(content.dataMessage!!)
        content.editMessage != null -> content.editMessage!!.let { edit ->
            val data = edit.dataMessage ?: return null
            Edited(group(data), edit.targetSentTimestamp ?: return null, draft(data))
        }
        content.syncMessage != null -> SyncFromWire.read(content.syncMessage!!)
        content.receiptMessage != null -> content.receiptMessage!!.let { receipt ->
            val kind = when (receipt.type) {
                ReceiptMessage.Type.READ -> Receipt.Kind.READ
                ReceiptMessage.Type.VIEWED -> Receipt.Kind.VIEWED
                else -> Receipt.Kind.DELIVERED
            }
            Receipt(kind, receipt.timestamp)
        }
        content.typingMessage != null -> content.typingMessage!!.let {
            Typing(it.groupId?.base64(), it.action != TypingMessage.Action.STOPPED)
        }
        content.callMessage != null -> calls(content.callMessage!!)
        content.decryptionErrorMessage != null -> Unopened(content.decryptionErrorMessage!!.kept())
        content.nullMessage != null -> Nothing
        else -> null
    }

    private fun group(data: DataMessage): GroupRef? = data.groupV2?.let { groupRef(it.masterKey, it.revision, it.groupChange) }

    fun chat(data: DataMessage): ChatContent? {
        // A group that cannot be made out must not end up in the chat with its sender.
        val group = if (data.groupV2 != null) group(data) ?: return null else null
        val flags = data.flags ?: 0
        val reaction = data.reaction
        val vote = data.pollVote
        val erased = data.groupV2?.deleteData?.memberAcis.orEmpty().mapNotNull { aciOf(it, null) }
        return when {
            group != null && erased.isNotEmpty() -> MembersErased(group, erased)
            reaction != null -> Reacted(
                group, aciOf(reaction.targetAuthorAciBinary, reaction.targetAuthorAci) ?: return null,
                reaction.targetSentTimestamp ?: return null, reaction.emoji ?: return null, reaction.remove == true,
            )
            data.delete != null -> Deleted(group, data.delete!!.targetSentTimestamp ?: return null)
            data.adminDelete != null -> data.adminDelete!!.let {
                Deleted(group, it.targetSentTimestamp ?: return null, aciOf(it.targetAuthorAciBinary, null) ?: return null)
            }
            vote != null -> Voted(
                group, aciOf(vote.targetAuthorAciBinary, null) ?: return null, vote.targetSentTimestamp ?: return null,
                vote.optionIndexes, (vote.voteCount ?: 0).toLong(),
            )
            data.pollTerminate != null -> PollClosed(group, data.pollTerminate!!.targetSentTimestamp ?: return null)
            flags and TIMER_FLAG != 0 -> TimerSet(group, seconds(data), data.expireTimerVersion?.toLong())
            flags and KEY_FLAG != 0 -> KeyShown(group)
            data.groupCallUpdate != null && group != null -> GroupCallNews(group, data.groupCallUpdate!!.eraId)
            data.pinMessage != null || data.unpinMessage != null -> null
            else -> {
                val draft = draft(data)
                val empty = draft.text.isEmpty() && draft.files.isEmpty() && draft.cards.isEmpty() && draft.poll == null && draft.other == null
                when {
                    !empty -> Written(group, draft)
                    group != null -> GroupChanged(group)
                    else -> null
                }
            }
        }
    }

    private fun seconds(data: DataMessage) = (data.expireTimer ?: 0).toLong() and 0xFFFF_FFFFL

    fun draft(data: DataMessage): Draft {
        val poll = data.pollCreate
        val preview = data.preview.firstOrNull { !it.url.isNullOrEmpty() }
        return Draft(
            text = poll?.question ?: data.body.orEmpty(),
            styles = styles(data.bodyRanges),
            mentions = mentions(data.bodyRanges),
            quote = data.quote?.let(::quote),
            files = data.attachments.map(::file),
            link = preview?.let { LinkPreview(it.url!!, it.title?.ifEmpty { null }, it.description?.ifEmpty { null }) },
            cards = data.contact.map(::card),
            poll = poll?.let { Poll(it.options, it.allowMultiple == true) },
            viewOnce = data.isViewOnce == true,
            other = other(data),
            timer = seconds(data),
            timerVersion = data.expireTimerVersion?.toLong(),
        )
    }

    private fun other(data: DataMessage): Other? = when {
        (data.requiredProtocolVersion ?: 0) > UNDERSTOOD -> Other.NEWER
        data.sticker != null -> Other.STICKER
        data.payment != null -> Other.PAYMENT
        data.giftBadge != null -> Other.GIFT
        data.storyContext != null -> Other.STORY_REPLY
        else -> null
    }

    private fun quote(quote: DataMessage.Quote): Quoted? = Quoted(
        author = aciOf(quote.authorAciBinary, quote.authorAci) ?: return null,
        sentAt = quote.id ?: return null,
        text = quote.text.orEmpty(),
        mentions = mentions(quote.bodyRanges),
        file = quote.attachments.firstOrNull()?.let { kind(it.contentType.orEmpty(), voice = false) },
        poll = quote.type == DataMessage.Quote.Type.POLL,
    )

    fun styles(ranges: List<BodyRange>): List<TextSpan> = ranges.mapNotNull { range ->
        val style = when (range.style) {
            BodyRange.Style.BOLD -> TextStyle.BOLD
            BodyRange.Style.ITALIC -> TextStyle.ITALIC
            BodyRange.Style.SPOILER -> TextStyle.SPOILER
            BodyRange.Style.STRIKETHROUGH -> TextStyle.STRIKETHROUGH
            BodyRange.Style.MONOSPACE -> TextStyle.MONOSPACE
            else -> return@mapNotNull null
        }
        TextSpan(range.start ?: 0, range.length ?: 0, style)
    }

    fun mentions(ranges: List<BodyRange>): List<Named> = ranges.mapNotNull { range ->
        aciOf(range.mentionAciBinary, range.mentionAci)?.let { Named(range.start ?: 0, range.length ?: 0, it) }
    }

    fun kind(contentType: String, voice: Boolean): AttachmentKind = when {
        voice -> AttachmentKind.VOICE
        contentType.startsWith("image/") -> AttachmentKind.PHOTO
        else -> AttachmentKind.FILE
    }

    fun file(pointer: AttachmentPointer): Attached {
        val type = pointer.contentType?.ifEmpty { null } ?: "application/octet-stream"
        return Attached(
            kind = kind(type, voice = (pointer.flags ?: 0) and AttachmentPointer.Flags.VOICE_MESSAGE.value != 0),
            contentType = type, name = pointer.fileName?.ifEmpty { null }, size = (pointer.size ?: 0).toLong() and 0xFFFF_FFFFL,
            width = pointer.width?.toLong()?.takeIf { it > 0 }, height = pointer.height?.toLong()?.takeIf { it > 0 },
            duration = pointer.audioDurationSeconds?.let { (it * 1000).toLong() }?.takeIf { it > 0 },
            remote = pointer.encode().toByteString().kept(),
        )
    }

    private fun card(contact: DataMessage.Contact): ContactCard {
        val name = contact.name
        val parts = listOf(name?.prefix, name?.givenName, name?.middleName, name?.familyName, name?.suffix)
        val whole = parts.filter { !it.isNullOrBlank() }.joinToString(" ").ifEmpty { contact.organization.orEmpty() }
        return ContactCard(whole, contact.number.mapNotNull { it.value_?.ifBlank { null } })
    }

    private fun calls(message: CallMessage): CallSignals? {
        val signals = ArrayList<CallSignal>()
        message.offer?.let { signals += CallSignal(CallSignal.Kind.OFFER, it.id ?: 0, it.opaque?.kept(), video = it.type == CallMessage.Offer.Type.OFFER_VIDEO_CALL) }
        message.answer?.let { signals += CallSignal(CallSignal.Kind.ANSWER, it.id ?: 0, it.opaque?.kept()) }
        for (ice in message.iceUpdate) signals += CallSignal(CallSignal.Kind.ICE, ice.id ?: 0, ice.opaque?.kept())
        message.hangup?.let { signals += CallSignal(CallSignal.Kind.HANGUP, it.id ?: 0, hangup = CallSignal.Hangup.entries.getOrElse(it.type?.value ?: 0) { CallSignal.Hangup.NORMAL }, device = it.deviceId) }
        message.busy?.let { signals += CallSignal(CallSignal.Kind.BUSY, it.id ?: 0) }
        message.opaque?.let { signals += CallSignal(CallSignal.Kind.OPAQUE, 0, it.data_?.kept(), urgent = it.urgency == CallMessage.Opaque.Urgency.HANDLE_IMMEDIATELY) }
        return if (signals.isEmpty()) null else CallSignals(signals, message.destinationDeviceId)
    }
}
