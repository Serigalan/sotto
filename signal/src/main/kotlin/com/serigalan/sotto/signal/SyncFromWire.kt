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
import com.serigalan.sotto.core.Mark
import com.serigalan.sotto.core.OnceOpened
import com.serigalan.sotto.core.ReadAgain
import com.serigalan.sotto.core.ReadCopy
import com.serigalan.sotto.core.RequestAnswered
import com.serigalan.sotto.core.SentCopy
import com.serigalan.sotto.core.SyncContent
import com.serigalan.sotto.core.VerifiedCopy
import com.serigalan.sotto.core.ViewedCopy
import okio.ByteString.Companion.toByteString
import org.whispersystems.signalservice.internal.push.AddressableMessage
import org.whispersystems.signalservice.internal.push.ConversationIdentifier
import org.whispersystems.signalservice.internal.push.SyncMessage
import org.whispersystems.signalservice.internal.push.Verified

/** What other devices of the account say. */
internal object SyncFromWire {
    fun read(sync: SyncMessage): SyncContent? = when {
        sync.sent != null -> sent(sync.sent!!)
        sync.read.isNotEmpty() -> ReadCopy(sync.read.mapNotNull { mark(aciOf(it.senderAciBinary, it.senderAci), it.timestamp) })
        sync.viewed.isNotEmpty() -> ViewedCopy(sync.viewed.mapNotNull { mark(aciOf(it.senderAciBinary, it.senderAci), it.timestamp) })
        sync.viewOnceOpen != null -> sync.viewOnceOpen!!.let { open -> mark(aciOf(open.senderAciBinary, open.senderAci), open.timestamp)?.let(::OnceOpened) }
        sync.messageRequestResponse != null -> answered(sync.messageRequestResponse!!)
        sync.blocked != null -> blocked(sync.blocked!!)
        sync.fetchLatest != null -> when (sync.fetchLatest!!.type) {
            SyncMessage.FetchLatest.Type.LOCAL_PROFILE -> ReadAgain(ReadAgain.What.PROFILE)
            SyncMessage.FetchLatest.Type.STORAGE_MANIFEST -> ReadAgain(ReadAgain.What.STORAGE)
            else -> null
        }
        sync.keys != null -> sync.keys!!.accountEntropyPool?.let { AccountKeys(it, sync.keys!!.mediaRootBackupKey?.kept()) }
        sync.configuration != null -> sync.configuration!!.let { Choices(it.readReceipts, it.typingIndicators, it.linkPreviews) }
        sync.usernameChange != null -> ReadAgain(ReadAgain.What.PROFILE)
        sync.deleteContact != null -> ContactGone(aciOf(sync.deleteContact!!.serviceId, null))
        sync.deleteForMe != null -> deleted(sync.deleteForMe!!)
        sync.verified != null -> sync.verified!!.let {
            VerifiedCopy(aciOf(it.destinationAciBinary, it.destinationAci) ?: return null, it.identityKey?.kept() ?: return null, it.state == Verified.State.VERIFIED)
        }
        sync.contacts != null -> sync.contacts!!.blob?.let { ContactsCopy(it.encode().toByteString().kept()) }
        sync.request != null -> when (sync.request!!.type) {
            SyncMessage.Request.Type.CONTACTS -> Ask(Ask.What.CONTACTS)
            SyncMessage.Request.Type.BLOCKED -> Ask(Ask.What.BLOCKED)
            SyncMessage.Request.Type.CONFIGURATION -> Ask(Ask.What.CONFIGURATION)
            SyncMessage.Request.Type.KEYS -> Ask(Ask.What.KEYS)
            else -> null
        }
        sync.callEvent != null -> call(sync.callEvent!!)
        sync.callLinkUpdate != null -> sync.callLinkUpdate!!.let { link -> link.rootKey?.let { CallLinkCopy(it.kept(), link.adminPasskey?.kept()) } }
        else -> null
    }

    private fun mark(author: String?, at: Long?) = if (author != null && at != null) Mark(author, at) else null

    private fun sent(sent: SyncMessage.Sent): SentCopy? {
        val at = sent.timestamp ?: return null
        val edit = sent.editMessage
        val content = when {
            sent.message != null -> FromWire.chat(sent.message!!)
            edit?.dataMessage != null -> FromWire.read(org.whispersystems.signalservice.internal.push.Content(editMessage = edit)) as? Edited
            else -> null
        } ?: return null
        val reached = sent.unidentifiedStatus.mapNotNull { status ->
            addressOf(status.destinationServiceIdBinary, status.destinationServiceId)?.let { it to (status.unidentified == true) }
        }.toMap()
        return SentCopy(
            to = addressOf(sent.destinationServiceIdBinary, sent.destinationServiceId), sentAt = at, content = content, reached = reached,
            timerSince = sent.expirationStartTimestamp?.takeIf { it > 0 }, update = sent.isRecipientUpdate == true,
        )
    }

    private fun answered(answer: SyncMessage.MessageRequestResponse) = RequestAnswered(
        aci = aciOf(answer.threadAciBinary, answer.threadAci), group = answer.groupId?.takeIf { it.size > 0 }?.base64(),
        answer = when (answer.type) {
            SyncMessage.MessageRequestResponse.Type.ACCEPT -> RequestAnswered.Answer.ACCEPT
            SyncMessage.MessageRequestResponse.Type.DELETE -> RequestAnswered.Answer.DELETE
            SyncMessage.MessageRequestResponse.Type.BLOCK, SyncMessage.MessageRequestResponse.Type.BLOCK_AND_SPAM -> RequestAnswered.Answer.BLOCK
            SyncMessage.MessageRequestResponse.Type.BLOCK_AND_DELETE -> RequestAnswered.Answer.BLOCK_AND_DELETE
            else -> RequestAnswered.Answer.OTHER
        },
    )

    private fun blocked(list: SyncMessage.Blocked): BlockedList {
        val acis = list.blockedAcis.mapNotNull { aciOf(it.aciBinary, null) } + list.acisBinary.mapNotNull { aciOf(it, null) } + list.acis.mapNotNull { aciOf(null, it) }
        val groups = list.blockedGroups.mapNotNull { it.groupId?.base64() } + list.groupIds.map { it.base64() }
        return BlockedList(acis.distinct(), (list.blockedE164s.mapNotNull { it.e164 } + list.numbers).distinct(), groups.distinct())
    }

    private fun deleted(gone: SyncMessage.DeleteForMe): DeletedForMe {
        fun chat(id: ConversationIdentifier?, marks: List<Mark>?): DeletedForMe.Gone? {
            val person = addressOf(id?.threadServiceIdBinary, id?.threadServiceId)
            val group = id?.threadGroupId?.base64()
            return if (person == null && group == null) null else DeletedForMe.Gone(person, group, marks)
        }
        fun marks(messages: List<AddressableMessage>) = messages.mapNotNull { mark(aciOf(it.authorServiceIdBinary, it.authorServiceId), it.sentTimestamp) }
        return DeletedForMe(
            gone.messageDeletes.mapNotNull { chat(it.conversation, marks(it.messages)) } +
                gone.conversationDeletes.mapNotNull { chat(it.conversation, null) } +
                gone.localOnlyConversationDeletes.mapNotNull { chat(it.conversation, null) },
        )
    }

    private fun call(event: SyncMessage.CallEvent): CallCopy? = CallCopy(
        callId = event.callId ?: return null,
        aci = event.conversationId?.takeIf { event.type == SyncMessage.CallEvent.Type.AUDIO_CALL || event.type == SyncMessage.CallEvent.Type.VIDEO_CALL }?.let { aciOf(it, null) },
        group = event.conversationId?.takeIf { event.type == SyncMessage.CallEvent.Type.GROUP_CALL }?.base64(),
        room = event.conversationId?.takeIf { event.type == SyncMessage.CallEvent.Type.AD_HOC_CALL }?.kept(),
        video = event.type == SyncMessage.CallEvent.Type.VIDEO_CALL,
        outgoing = event.direction == SyncMessage.CallEvent.Direction.OUTGOING,
        accepted = when (event.event) {
            SyncMessage.CallEvent.Event.ACCEPTED -> true
            SyncMessage.CallEvent.Event.NOT_ACCEPTED -> false
            else -> null
        },
        at = event.timestamp ?: 0,
    )
}
