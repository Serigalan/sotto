// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.self
import com.serigalan.sotto.model.CallResult
import com.serigalan.sotto.model.Event
import com.serigalan.sotto.model.GroupNews
import com.serigalan.sotto.store.Message
import com.serigalan.sotto.store.SottoDb
import org.signal.archive.proto.ChatUpdateMessage
import org.signal.archive.proto.ExpirationTimerChatUpdate
import org.signal.archive.proto.GenericGroupUpdate
import org.signal.archive.proto.GroupAdminStatusUpdate
import org.signal.archive.proto.GroupCall
import org.signal.archive.proto.GroupChangeChatUpdate
import org.signal.archive.proto.GroupChangeChatUpdate.Update
import org.signal.archive.proto.GroupCreationUpdate
import org.signal.archive.proto.GroupDescriptionUpdate
import org.signal.archive.proto.GroupExpirationTimerUpdate
import org.signal.archive.proto.GroupInviteLinkResetUpdate
import org.signal.archive.proto.GroupJoinRequestUpdate
import org.signal.archive.proto.GroupMemberAddedUpdate
import org.signal.archive.proto.GroupMemberJoinedUpdate
import org.signal.archive.proto.GroupMemberLeftUpdate
import org.signal.archive.proto.GroupMemberRemovedUpdate
import org.signal.archive.proto.GroupNameUpdate
import org.signal.archive.proto.GroupUnknownInviteeUpdate
import org.signal.archive.proto.IndividualCall
import org.signal.archive.proto.PollTerminateUpdate
import org.signal.archive.proto.SelfInvitedOtherUserToGroupUpdate
import org.signal.archive.proto.SelfInvitedToGroupUpdate
import org.signal.archive.proto.SimpleChatUpdate

/** The news of chats in a history that is written; [ArchiveEvents] reads them. */
internal class EventsToArchive(private val db: SottoDb, private val numbers: ToArchive) {
    private val self = db.self

    /** Null for what cannot be said in this format. */
    fun update(row: Message, event: Event): ChatUpdateMessage? = when (event) {
        is Event.Call -> if (event.group) ChatUpdateMessage(groupCall = groupCall(row, event)) else ChatUpdateMessage(individualCall = call(row, event))
        is Event.Timer -> if (isGroup(row)) group(Update(groupExpirationTimerUpdate = GroupExpirationTimerUpdate(event.seconds * 1000, numbers.aci(row.author))))
        else ChatUpdateMessage(expirationTimerChange = ExpirationTimerChatUpdate(event.seconds * 1000))
        Event.NewKey -> ChatUpdateMessage(simpleUpdate = SimpleChatUpdate(SimpleChatUpdate.Type.IDENTITY_UPDATE))
        is Event.PollEnded -> db.messageQueries.pollBefore(row.chat, event.question, row.sent_at).executeAsOneOrNull()?.let { ChatUpdateMessage(pollTerminate = PollTerminateUpdate(it, event.question)) }
        is Event.Group -> updates(row, event).takeIf { it.isNotEmpty() }?.let { group(*it.toTypedArray()) }
    }

    private fun group(vararg updates: Update) = ChatUpdateMessage(groupChange = GroupChangeChatUpdate(updates.toList()))

    private val kinds = HashMap<Long, Boolean>()
    private fun isGroup(row: Message) = kinds.getOrPut(row.chat) { db.chatQueries.byId(row.chat).executeAsOne().grp != null }

    private fun call(row: Message, event: Event.Call) = IndividualCall(
        callId = event.id, type = if (event.video) IndividualCall.Type.VIDEO_CALL else IndividualCall.Type.AUDIO_CALL, startedCallTimestamp = row.sent_at, read = !row.unread,
        direction = if (event.result == CallResult.PLACED) IndividualCall.Direction.OUTGOING else IndividualCall.Direction.INCOMING,
        state = when (event.result) {
            CallResult.MISSED, CallResult.NOTED -> IndividualCall.State.MISSED
            CallResult.DECLINED -> IndividualCall.State.NOT_ACCEPTED
            CallResult.ANSWERED, CallResult.PLACED -> IndividualCall.State.ACCEPTED
        },
    )

    private fun groupCall(row: Message, event: Event.Call) = GroupCall(
        callId = event.id, startedCallRecipientId = numbers.person(row.author), startedCallTimestamp = row.sent_at, read = !row.unread,
        state = when (event.result) {
            CallResult.NOTED -> GroupCall.State.GENERIC
            CallResult.MISSED -> GroupCall.State.MISSED
            CallResult.DECLINED -> GroupCall.State.DECLINED
            CallResult.ANSWERED -> GroupCall.State.JOINED
            CallResult.PLACED -> GroupCall.State.OUTGOING_RING
        },
    )

    private fun updates(row: Message, event: Event.Group): List<Update> {
        val by = event.by?.let(numbers::aci)
        val people = event.people.mapNotNull(numbers::aci)
        return when (event.what) {
            GroupNews.CREATED -> listOf(Update(groupCreationUpdate = GroupCreationUpdate(by)))
            GroupNews.NAMED -> listOf(Update(groupNameUpdate = GroupNameUpdate(by, event.text?.ifEmpty { null })))
            GroupNews.DESCRIBED -> listOf(Update(groupDescriptionUpdate = GroupDescriptionUpdate(by, about(row))))
            GroupNews.ADDED -> people.map { Update(groupMemberAddedUpdate = GroupMemberAddedUpdate(by, it)) }
            GroupNews.JOINED -> people.map { Update(groupMemberJoinedUpdate = GroupMemberJoinedUpdate(it)) }
            GroupNews.LEFT -> people.map { Update(groupMemberLeftUpdate = GroupMemberLeftUpdate(it)) }
            GroupNews.REMOVED -> people.map { Update(groupMemberRemovedUpdate = GroupMemberRemovedUpdate(by, it)) }
            GroupNews.INVITED -> when {
                self in event.people -> listOf(Update(selfInvitedToGroupUpdate = SelfInvitedToGroupUpdate(by)))
                event.by == self -> people.map { Update(selfInvitedOtherUserToGroupUpdate = SelfInvitedOtherUserToGroupUpdate(it)) }
                else -> listOf(Update(groupUnknownInviteeUpdate = GroupUnknownInviteeUpdate(by, event.people.size.coerceAtLeast(1))))
            }
            GroupNews.ASKED -> people.map { Update(groupJoinRequestUpdate = GroupJoinRequestUpdate(it)) }
            GroupNews.MADE_ADMIN, GroupNews.NO_ADMIN -> people.map { Update(groupAdminStatusUpdate = GroupAdminStatusUpdate(by, it, event.what == GroupNews.MADE_ADMIN)) }
            GroupNews.LINK_CHANGED -> listOf(Update(groupInviteLinkResetUpdate = GroupInviteLinkResetUpdate(by)))
            GroupNews.SETTINGS_CHANGED, GroupNews.UPDATED -> listOf(Update(genericGroupUpdate = GenericGroupUpdate(by)))
        }
    }

    /** Only that it was changed is kept, not how; the text there is now is the closest to it. */
    private fun about(row: Message): String? = db.chatQueries.byId(row.chat).executeAsOne().grp?.let { db.grpQueries.byId(it).executeAsOne().about.ifEmpty { null } }
}
