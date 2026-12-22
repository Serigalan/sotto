// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.person
import com.serigalan.sotto.core.restore
import com.serigalan.sotto.core.self
import com.serigalan.sotto.model.CallResult
import com.serigalan.sotto.model.Event
import com.serigalan.sotto.model.GroupNews
import com.serigalan.sotto.store.SottoDb
import okio.ByteString
import org.signal.archive.proto.ChatItem
import org.signal.archive.proto.ChatUpdateMessage
import org.signal.archive.proto.GroupCall
import org.signal.archive.proto.GroupChangeChatUpdate
import org.signal.archive.proto.IndividualCall
import org.signal.archive.proto.SimpleChatUpdate

/** The news of chats in a history. Of the many kinds there are, those are kept that say something to people. */
internal class ArchiveEvents(private val db: SottoDb, private val now: Long, private val people: Map<Long, Long>) {

    /** True when something was added. */
    fun take(chat: Long, author: Long, item: ChatItem, update: ChatUpdateMessage): Boolean {
        var added = false
        fun add(event: Event, at: Long = item.dateSent, by: Long = author, unread: Boolean = false) {
            if (db.restore(chat, by, event, at, unread, now)) added = true
        }
        val call = update.individualCall
        val groupCall = update.groupCall
        when {
            update.simpleUpdate?.type == SimpleChatUpdate.Type.IDENTITY_UPDATE -> add(Event.NewKey)
            update.expirationTimerChange != null -> add(Event.Timer(update.expirationTimerChange!!.expiresInMs / 1000))
            update.pollTerminate != null -> add(Event.PollEnded(update.pollTerminate!!.question))
            call != null -> {
                val result = resultOf(call)
                add(Event.Call(call.type == IndividualCall.Type.VIDEO_CALL, group = false, result, call.callId), unread = result == CallResult.MISSED && !call.read)
            }
            groupCall != null -> {
                val result = resultOf(groupCall)
                add(Event.Call(group = true, result = result, id = groupCall.callId), by = people[groupCall.startedCallRecipientId] ?: author, unread = result == CallResult.MISSED && !groupCall.read)
            }
            // The changes of one moment come one after the other.
            else -> together(update.groupChange?.updates.orEmpty().mapNotNull { change(it) }).forEachIndexed { i, (event, by) -> add(event, item.dateSent + i, by ?: author) }
        }
        return added
    }

    /** Several people to whom the same happened stand in one line. */
    private fun together(changes: List<Pair<Event, Long?>>): List<Pair<Event, Long?>> {
        val all = ArrayList<Pair<Event, Long?>>()
        for ((event, by) in changes) {
            val before = all.lastOrNull()?.first as? Event.Group
            if (before != null && event is Event.Group && event.people.isNotEmpty() && before.what == event.what && (before.by == event.by || event.by in event.people)) {
                all[all.lastIndex] = before.copy(people = (before.people + event.people).distinct()) to all.last().second
            } else all += event to by
        }
        return all
    }

    private fun resultOf(call: IndividualCall): CallResult = when {
        call.direction == IndividualCall.Direction.OUTGOING -> CallResult.PLACED
        call.state == IndividualCall.State.NOT_ACCEPTED -> CallResult.DECLINED
        call.state == IndividualCall.State.MISSED || call.state == IndividualCall.State.MISSED_NOTIFICATION_PROFILE -> CallResult.MISSED
        else -> CallResult.ANSWERED
    }

    private fun resultOf(call: GroupCall): CallResult = when (call.state) {
        GroupCall.State.OUTGOING_RING -> CallResult.PLACED
        GroupCall.State.DECLINED -> CallResult.DECLINED
        GroupCall.State.MISSED, GroupCall.State.MISSED_NOTIFICATION_PROFILE -> CallResult.MISSED
        GroupCall.State.JOINED, GroupCall.State.ACCEPTED -> CallResult.ANSWERED
        else -> CallResult.NOTED
    }

    private fun who(id: ByteString?): Long? = aciOf(id, null)?.let { db.person(it) }

    /** What changed in a group, and who did it if that is known. */
    private fun change(update: GroupChangeChatUpdate.Update): Pair<Event, Long?>? {
        fun news(what: GroupNews, by: Long?, person: ByteString? = null, text: String? = null) = Event.Group(what, by, listOfNotNull(who(person)), text) to by
        with(update) {
            groupCreationUpdate?.let { return news(GroupNews.CREATED, who(it.updaterAci)) }
            groupNameUpdate?.let { return news(GroupNews.NAMED, who(it.updaterAci), text = it.newGroupName.orEmpty()) }
            groupDescriptionUpdate?.let { return news(GroupNews.DESCRIBED, who(it.updaterAci)) }
            groupAdminStatusUpdate?.let { return news(if (it.wasAdminStatusGranted) GroupNews.MADE_ADMIN else GroupNews.NO_ADMIN, who(it.updaterAci), it.memberAci) }
            groupMemberLeftUpdate?.let { return news(GroupNews.LEFT, who(it.aci), it.aci) }
            groupMemberRemovedUpdate?.let { return news(GroupNews.REMOVED, who(it.removerAci), it.removedAci) }
            groupMemberJoinedUpdate?.let { return news(GroupNews.JOINED, who(it.newMemberAci), it.newMemberAci) }
            groupMemberJoinedByLinkUpdate?.let { return news(GroupNews.JOINED, who(it.newMemberAci), it.newMemberAci) }
            groupInvitationAcceptedUpdate?.let { return news(GroupNews.JOINED, who(it.newMemberAci), it.newMemberAci) }
            groupMemberAddedUpdate?.let { return news(GroupNews.ADDED, who(it.updaterAci), it.newMemberAci) }
            groupJoinRequestUpdate?.let { return news(GroupNews.ASKED, who(it.requestorAci), it.requestorAci) }
            groupJoinRequestApprovalUpdate?.let { return if (it.wasApproved) news(GroupNews.ADDED, who(it.updaterAci), it.requestorAci) else null }
            groupExpirationTimerUpdate?.let { return Event.Timer(it.expiresInMs / 1000) to who(it.updaterAci) }
            selfInvitedToGroupUpdate?.let { return Event.Group(GroupNews.INVITED, who(it.inviterAci), listOf(db.self)) to who(it.inviterAci) }
            selfInvitedOtherUserToGroupUpdate?.let { return if (aciOf(it.inviteeServiceId, null) == null) null else news(GroupNews.INVITED, db.self, it.inviteeServiceId) }
            genericGroupUpdate?.let { return news(GroupNews.UPDATED, who(it.updaterAci)) }
            groupInviteLinkEnabledUpdate?.let { return news(GroupNews.LINK_CHANGED, who(it.updaterAci)) }
            groupInviteLinkDisabledUpdate?.let { return news(GroupNews.LINK_CHANGED, who(it.updaterAci)) }
            groupInviteLinkResetUpdate?.let { return news(GroupNews.LINK_CHANGED, who(it.updaterAci)) }
            groupAnnouncementOnlyChangeUpdate?.let { return news(GroupNews.SETTINGS_CHANGED, who(it.updaterAci)) }
            groupMembershipAccessLevelChangeUpdate?.let { return news(GroupNews.SETTINGS_CHANGED, who(it.updaterAci)) }
            groupAttributesAccessLevelChangeUpdate?.let { return news(GroupNews.SETTINGS_CHANGED, who(it.updaterAci)) }
        }
        return null
    }
}
