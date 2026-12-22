// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.AccountKeys
import com.serigalan.sotto.core.Ask
import com.serigalan.sotto.core.BlockedList
import com.serigalan.sotto.core.CallCopy
import com.serigalan.sotto.core.CallLinkCopy
import com.serigalan.sotto.core.Choices
import com.serigalan.sotto.core.ContactGone
import com.serigalan.sotto.core.ContactsCopy
import com.serigalan.sotto.core.DeletedForMe
import com.serigalan.sotto.core.Edited
import com.serigalan.sotto.core.OnceOpened
import com.serigalan.sotto.core.ReadAgain
import com.serigalan.sotto.core.ReadCopy
import com.serigalan.sotto.core.RequestAnswered
import com.serigalan.sotto.core.SentCopy
import com.serigalan.sotto.core.SyncContent
import com.serigalan.sotto.core.VerifiedCopy
import com.serigalan.sotto.core.ViewedCopy
import java.util.Base64
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.whispersystems.signalservice.internal.push.AddressableMessage
import org.whispersystems.signalservice.internal.push.AttachmentPointer
import org.whispersystems.signalservice.internal.push.ConversationIdentifier
import org.whispersystems.signalservice.internal.push.SyncMessage
import org.whispersystems.signalservice.internal.push.Verified

/** What our other devices are told. */
internal class SyncToWire(private val wire: ToWire) {
    fun write(content: SyncContent): SyncMessage = when (content) {
        is SentCopy -> SyncMessage(sent = sent(content))
        is ReadCopy -> SyncMessage(read = content.marks.map { SyncMessage.Read(senderAci = it.author, senderAciBinary = aciBytes(it.author), timestamp = it.sentAt) })
        is ViewedCopy -> SyncMessage(viewed = content.marks.map { SyncMessage.Viewed(senderAci = it.author, senderAciBinary = aciBytes(it.author), timestamp = it.sentAt) })
        is OnceOpened -> content.mark.let {
            SyncMessage(viewOnceOpen = SyncMessage.ViewOnceOpen(senderAci = it.author, senderAciBinary = aciBytes(it.author), timestamp = it.sentAt))
        }
        is RequestAnswered -> SyncMessage(
            messageRequestResponse = SyncMessage.MessageRequestResponse(
                threadAci = content.aci, threadAciBinary = content.aci?.let(::aciBytes), groupId = content.group?.let(::bytes),
                type = when (content.answer) {
                    RequestAnswered.Answer.ACCEPT -> SyncMessage.MessageRequestResponse.Type.ACCEPT
                    RequestAnswered.Answer.DELETE -> SyncMessage.MessageRequestResponse.Type.DELETE
                    RequestAnswered.Answer.BLOCK -> SyncMessage.MessageRequestResponse.Type.BLOCK
                    RequestAnswered.Answer.BLOCK_AND_DELETE -> SyncMessage.MessageRequestResponse.Type.BLOCK_AND_DELETE
                    RequestAnswered.Answer.OTHER -> SyncMessage.MessageRequestResponse.Type.UNKNOWN
                },
            ),
        )
        is BlockedList -> SyncMessage(
            blocked = SyncMessage.Blocked(
                numbers = content.numbers, acis = content.acis, groupIds = content.groups.map(::bytes), acisBinary = content.acis.map(::aciBytes),
                blockedE164s = content.numbers.map { SyncMessage.Blocked.BlockedE164(e164 = it) },
                blockedAcis = content.acis.map { SyncMessage.Blocked.BlockedAci(aciBinary = aciBytes(it)) },
                blockedGroups = content.groups.map { SyncMessage.Blocked.BlockedGroup(groupId = bytes(it)) },
            ),
        )
        is ContactGone -> SyncMessage(deleteContact = SyncMessage.DeleteContact(serviceId = content.aci?.let(::aciBytes)))
        is ReadAgain -> SyncMessage(
            fetchLatest = SyncMessage.FetchLatest(
                when (content.what) {
                    ReadAgain.What.PROFILE -> SyncMessage.FetchLatest.Type.LOCAL_PROFILE
                    ReadAgain.What.STORAGE -> SyncMessage.FetchLatest.Type.STORAGE_MANIFEST
                },
            ),
        )
        is AccountKeys -> SyncMessage(keys = SyncMessage.Keys(accountEntropyPool = content.pool, mediaRootBackupKey = content.mediaKey?.wire()))
        is Choices -> SyncMessage(
            configuration = SyncMessage.Configuration(readReceipts = content.readReceipts, typingIndicators = content.typing, linkPreviews = content.linkPreviews),
        )
        is DeletedForMe -> SyncMessage(deleteForMe = deleted(content))
        is VerifiedCopy -> SyncMessage(
            verified = Verified(
                destinationAci = content.aci, destinationAciBinary = aciBytes(content.aci), identityKey = content.key.wire(),
                state = if (content.verified) Verified.State.VERIFIED else Verified.State.DEFAULT,
            ),
        )
        is ContactsCopy -> SyncMessage(contacts = SyncMessage.Contacts(AttachmentPointer.ADAPTER.decode(content.remote.array), complete = true))
        is Ask -> SyncMessage(
            request = SyncMessage.Request(
                when (content.what) {
                    Ask.What.CONTACTS -> SyncMessage.Request.Type.CONTACTS
                    Ask.What.BLOCKED -> SyncMessage.Request.Type.BLOCKED
                    Ask.What.CONFIGURATION -> SyncMessage.Request.Type.CONFIGURATION
                    Ask.What.KEYS -> SyncMessage.Request.Type.KEYS
                },
            ),
        )
        is CallCopy -> SyncMessage(callEvent = call(content))
        is CallLinkCopy -> SyncMessage(
            callLinkUpdate = SyncMessage.CallLinkUpdate(content.rootKey.wire(), content.adminKey?.wire(), SyncMessage.CallLinkUpdate.Type.UPDATE),
        )
    }

    private fun bytes(base64: String): ByteString = Base64.getDecoder().decode(base64).toByteString()

    private fun sent(copy: SentCopy): SyncMessage.Sent {
        val content = copy.content
        return SyncMessage.Sent(
            destinationServiceId = copy.to, destinationServiceIdBinary = copy.to?.let(::addressBytes), timestamp = copy.sentAt,
            message = if (content is Edited) null else wire.chat(content, copy.sentAt),
            editMessage = (content as? Edited)?.let { wire.edit(it, copy.sentAt) },
            expirationStartTimestamp = copy.timerSince,
            // Signal Desktop takes receipts and votes only from people in this list.
            unidentifiedStatus = copy.reached.map { (to, sealed) ->
                SyncMessage.Sent.UnidentifiedDeliveryStatus(destinationServiceId = to, destinationServiceIdBinary = addressBytes(to), unidentified = sealed)
            },
            isRecipientUpdate = copy.update,
        )
    }

    private fun deleted(content: DeletedForMe): SyncMessage.DeleteForMe {
        fun chat(gone: DeletedForMe.Gone): ConversationIdentifier {
            val group = gone.group
            // One name only: these fields exclude each other.
            return if (group != null) ConversationIdentifier(threadGroupId = bytes(group)) else ConversationIdentifier(threadServiceIdBinary = gone.person?.let(::addressBytes))
        }
        val (some, all) = content.chats.partition { it.marks != null }
        return SyncMessage.DeleteForMe(
            messageDeletes = some.map { gone ->
                val messages = gone.marks.orEmpty().map { AddressableMessage(authorServiceIdBinary = aciBytes(it.author), sentTimestamp = it.sentAt) }
                SyncMessage.DeleteForMe.MessageDeletes(chat(gone), messages)
            },
            localOnlyConversationDeletes = all.map { SyncMessage.DeleteForMe.LocalOnlyConversationDelete(chat(it)) },
        )
    }

    private fun call(copy: CallCopy) = SyncMessage.CallEvent(
        conversationId = copy.aci?.let(::aciBytes) ?: copy.group?.let(::bytes) ?: copy.room?.wire(), callId = copy.callId, timestamp = copy.at,
        type = when {
            copy.room != null -> SyncMessage.CallEvent.Type.AD_HOC_CALL
            copy.group != null -> SyncMessage.CallEvent.Type.GROUP_CALL
            copy.video -> SyncMessage.CallEvent.Type.VIDEO_CALL
            else -> SyncMessage.CallEvent.Type.AUDIO_CALL
        },
        direction = if (copy.outgoing) SyncMessage.CallEvent.Direction.OUTGOING else SyncMessage.CallEvent.Direction.INCOMING,
        event = when (copy.accepted) {
            true -> SyncMessage.CallEvent.Event.ACCEPTED
            false -> SyncMessage.CallEvent.Event.NOT_ACCEPTED
            null -> SyncMessage.CallEvent.Event.OBSERVED
        },
    )
}
