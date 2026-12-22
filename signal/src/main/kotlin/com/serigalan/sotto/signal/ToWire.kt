// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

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
import com.serigalan.sotto.core.SyncContent
import com.serigalan.sotto.core.TimerSet
import com.serigalan.sotto.core.Typing
import com.serigalan.sotto.core.Unopened
import com.serigalan.sotto.core.Voted
import com.serigalan.sotto.core.Written
import com.serigalan.sotto.model.AttachmentKind
import com.serigalan.sotto.model.ContactCard
import com.serigalan.sotto.model.TextSpan
import com.serigalan.sotto.model.TextStyle
import java.util.Base64
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.whispersystems.signalservice.internal.push.AttachmentPointer
import org.whispersystems.signalservice.internal.push.BodyRange
import org.whispersystems.signalservice.internal.push.CallMessage
import org.whispersystems.signalservice.internal.push.Content as WireContent
import org.whispersystems.signalservice.internal.push.DataMessage
import org.whispersystems.signalservice.internal.push.EditMessage
import org.whispersystems.signalservice.internal.push.GroupContextV2
import org.whispersystems.signalservice.internal.push.NullMessage
import org.whispersystems.signalservice.internal.push.Preview
import org.whispersystems.signalservice.internal.push.ReceiptMessage
import org.whispersystems.signalservice.internal.push.TypingMessage

/** Turns [Content] into what goes over the wire. [profileKey] lets the recipients read our name. */
internal class ToWire(private val profileKey: ByteString?) {

    fun write(content: Content, sentAt: Long): WireContent = when (content) {
        is Edited -> WireContent(editMessage = edit(content, sentAt))
        is ChatContent -> WireContent(dataMessage = chat(content, sentAt))
        is SyncContent -> WireContent(syncMessage = SyncToWire(this).write(content))
        is Receipt -> WireContent(
            receiptMessage = ReceiptMessage(
                type = when (content.kind) {
                    Receipt.Kind.DELIVERED -> ReceiptMessage.Type.DELIVERY
                    Receipt.Kind.READ -> ReceiptMessage.Type.READ
                    Receipt.Kind.VIEWED -> ReceiptMessage.Type.VIEWED
                },
                timestamp = content.times,
            ),
        )
        is Typing -> WireContent(
            typingMessage = TypingMessage(
                timestamp = sentAt, action = if (content.started) TypingMessage.Action.STARTED else TypingMessage.Action.STOPPED,
                groupId = content.group?.let { Base64.getDecoder().decode(it).toByteString() },
            ),
        )
        is CallSignals -> WireContent(callMessage = calls(content))
        is Unopened -> WireContent(decryptionErrorMessage = content.error.wire())
        Nothing -> WireContent(nullMessage = NullMessage())
    }

    fun edit(content: Edited, sentAt: Long) =
        EditMessage(targetSentTimestamp = content.target, dataMessage = message(content.draft, content.group, sentAt))

    fun chat(content: ChatContent, sentAt: Long): DataMessage = when (content) {
        is Written -> message(content.draft, content.group, sentAt)
        is Edited -> message(content.draft, content.group, sentAt)
        is Reacted -> base(content.group, sentAt).copy(
            requiredProtocolVersion = DataMessage.ProtocolVersion.REACTIONS.value,
            reaction = DataMessage.Reaction(
                emoji = content.emoji, remove = content.gone, targetAuthorAci = content.author,
                targetAuthorAciBinary = aciBytes(content.author), targetSentTimestamp = content.target,
            ),
        )
        is Deleted -> base(content.group, sentAt).let { base ->
            val author = content.author
            if (author == null) base.copy(delete = DataMessage.Delete(targetSentTimestamp = content.target))
            else base.copy(adminDelete = DataMessage.AdminDelete(targetAuthorAciBinary = aciBytes(author), targetSentTimestamp = content.target))
        }
        is MembersErased -> base(content.group, sentAt).let { base ->
            base.copy(groupV2 = base.groupV2?.copy(deleteData = GroupContextV2.DeleteData(memberAcis = content.people.map(::aciBytes))))
        }
        is Voted -> base(content.group, sentAt).copy(
            pollVote = DataMessage.PollVote(aciBytes(content.author), content.target, content.choices, content.count.toInt()),
        )
        is PollClosed -> base(content.group, sentAt).copy(pollTerminate = DataMessage.PollTerminate(content.target))
        is TimerSet -> base(content.group, sentAt).copy(
            flags = DataMessage.Flags.EXPIRATION_TIMER_UPDATE.value, expireTimer = content.seconds.toInt(), expireTimerVersion = content.version?.toInt(),
        )
        is KeyShown -> base(content.group, sentAt).copy(flags = DataMessage.Flags.PROFILE_KEY_UPDATE.value)
        is GroupChanged -> base(content.group, sentAt)
        is GroupCallNews -> base(content.group, sentAt).copy(groupCallUpdate = DataMessage.GroupCallUpdate(content.era))
    }

    private fun base(group: GroupRef?, sentAt: Long) = DataMessage(
        timestamp = sentAt, profileKey = profileKey,
        groupV2 = group?.let { GroupContextV2(masterKey = it.masterKey.wire(), revision = it.revision.toInt(), groupChange = it.change?.wire()) },
    )

    private fun message(draft: Draft, group: GroupRef?, sentAt: Long): DataMessage {
        val poll = draft.poll
        val version = when {
            poll != null -> DataMessage.ProtocolVersion.POLLS
            draft.mentions.isNotEmpty() -> DataMessage.ProtocolVersion.MENTIONS
            draft.viewOnce -> DataMessage.ProtocolVersion.VIEW_ONCE
            else -> DataMessage.ProtocolVersion.INITIAL
        }
        return base(group, sentAt).copy(
            // Signal looks at the text first: a poll that has one is taken for a plain message.
            body = draft.text.takeIf { poll == null && it.isNotEmpty() },
            bodyRanges = ranges(draft.styles, draft.mentions),
            quote = draft.quote?.let(::quote),
            attachments = draft.files.map { AttachmentPointer.ADAPTER.decode(it.remote.array) },
            preview = listOfNotNull(draft.link?.let { Preview(url = it.url, title = it.title, description = it.about) }),
            contact = draft.cards.map(::card),
            pollCreate = poll?.let { DataMessage.PollCreate(draft.text, it.several, it.options) },
            isViewOnce = draft.viewOnce.takeIf { it },
            expireTimer = draft.timer.toInt().takeIf { it > 0 },
            expireTimerVersion = draft.timerVersion?.toInt(),
            requiredProtocolVersion = version.value,
        )
    }

    private fun quote(quote: Quoted) = DataMessage.Quote(
        id = quote.sentAt, authorAci = quote.author, authorAciBinary = aciBytes(quote.author), text = quote.text,
        bodyRanges = ranges(emptyList(), quote.mentions),
        attachments = listOfNotNull(
            quote.file?.let {
                val type = when (it) {
                    AttachmentKind.PHOTO -> "image/jpeg"
                    AttachmentKind.VOICE -> "audio/aac"
                    AttachmentKind.FILE -> "application/octet-stream"
                }
                DataMessage.Quote.QuotedAttachment(contentType = type)
            },
        ),
        type = if (quote.poll) DataMessage.Quote.Type.POLL else DataMessage.Quote.Type.NORMAL,
    )

    private fun ranges(styles: List<TextSpan>, mentions: List<Named>): List<BodyRange> =
        styles.map {
            val style = when (it.style) {
                TextStyle.BOLD -> BodyRange.Style.BOLD
                TextStyle.ITALIC -> BodyRange.Style.ITALIC
                TextStyle.SPOILER -> BodyRange.Style.SPOILER
                TextStyle.STRIKETHROUGH -> BodyRange.Style.STRIKETHROUGH
                TextStyle.MONOSPACE -> BodyRange.Style.MONOSPACE
            }
            BodyRange(start = it.start, length = it.length, style = style)
        } + mentions.map { BodyRange(start = it.start, length = it.length, mentionAci = it.aci) }

    private fun card(card: ContactCard) = DataMessage.Contact(
        name = DataMessage.Contact.Name(givenName = card.name),
        number = card.numbers.map { DataMessage.Contact.Phone(value_ = it, type = DataMessage.Contact.Phone.Type.MOBILE) },
    )

    private fun calls(content: CallSignals): CallMessage {
        val ice = content.signals.filter { it.kind == CallSignal.Kind.ICE }
        val other = content.signals.firstOrNull { it.kind != CallSignal.Kind.ICE }
        return CallMessage(
            offer = other?.takeIf { it.kind == CallSignal.Kind.OFFER }?.let {
                CallMessage.Offer(it.callId, if (it.video) CallMessage.Offer.Type.OFFER_VIDEO_CALL else CallMessage.Offer.Type.OFFER_AUDIO_CALL, it.data?.wire())
            },
            answer = other?.takeIf { it.kind == CallSignal.Kind.ANSWER }?.let { CallMessage.Answer(it.callId, it.data?.wire()) },
            iceUpdate = ice.map { CallMessage.IceUpdate(it.callId, it.data?.wire()) },
            hangup = other?.takeIf { it.kind == CallSignal.Kind.HANGUP }?.let { CallMessage.Hangup(it.callId, CallMessage.Hangup.Type.fromValue(it.hangup.ordinal), it.device) },
            busy = other?.takeIf { it.kind == CallSignal.Kind.BUSY }?.let { CallMessage.Busy(it.callId) },
            opaque = other?.takeIf { it.kind == CallSignal.Kind.OPAQUE }?.let {
                CallMessage.Opaque(it.data?.wire(), if (it.urgent) CallMessage.Opaque.Urgency.HANDLE_IMMEDIATELY else CallMessage.Opaque.Urgency.DROPPABLE)
            },
            destinationDeviceId = content.forDevice,
        )
    }
}
