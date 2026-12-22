// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

import com.serigalan.sotto.model.Event
import com.serigalan.sotto.model.GroupNews
import com.serigalan.sotto.model.Role
import com.serigalan.sotto.model.Standing
import com.serigalan.sotto.store.SottoDb

/** A contact as the account keeps it for all its devices. */
class KnownContact(
    val aci: String?,
    val pni: String?,
    val number: String?,
    val name: String?,
    val nickname: String?,
    val profileName: String?,
    val username: String?,
    val profileKey: Bytes?,
    val accepted: Boolean,
    val hidden: Boolean,
    val blocked: Boolean,
    val verified: Boolean,
    val archived: Boolean,
    val markedUnread: Boolean,
    val mutedUntil: Long,
    val gone: Boolean,
)

class KnownGroup(val group: GroupRef, val blocked: Boolean, val archived: Boolean, val markedUnread: Boolean, val mutedUntil: Long)

/** A link to a call; when it was deleted, only that is known. */
class KnownLink(val key: Bytes, val admin: Bytes?, val deletedAt: Long)

/** What the account keeps about itself; the pins are people by ACI and groups by id, in order. */
class KnownAccount(
    val givenName: String,
    val familyName: String,
    val username: String?,
    val usernameLink: Bytes?,
    val profileKey: Bytes?,
    val readReceipts: Boolean,
    val typing: Boolean,
    val notesArchived: Boolean,
    val notesMarkedUnread: Boolean,
    val pins: List<Pin>,
) {
    sealed interface Pin {
        data class Person(val aci: String) : Pin
        data class Group(val id: String) : Pin
    }
}

/** Takes over what the account keeps about someone. */
fun SottoDb.adopt(contact: KnownContact): Long? {
    if (contact.aci == null && contact.pni == null && contact.number == null) return null
    val person = person(contact.aci, contact.pni, contact.number)
    if (person == this[Account.SELF]) return person
    // What was changed here and is not saved there yet is newer than what stands there.
    val changed = isShared(Shared.person(person))
    personQueries.setContact(contact.name, contact.nickname, contact.accepted && !contact.hidden, person)
    if (!contact.profileName.isNullOrEmpty() && personQueries.byId(person).executeAsOne().profile_name.isNullOrEmpty()) {
        personQueries.setProfile(contact.profileName, null, 0, person)
    }
    if (!contact.username.isNullOrEmpty()) personQueries.setUsername(contact.username, person)
    contact.profileKey?.let { learnProfileKey(person, it) }
    if (!changed) {
        personQueries.setBlocked(contact.blocked, person)
        personQueries.setVerified(contact.verified, person)
    }
    if (contact.gone) personQueries.setGone(true, 0, person)
    val chat = chatQueries.byPerson(person).executeAsOneOrNull()?.id ?: if (contact.aci != null) chatWith(person) else return person
    if (!changed) adoptFlags(chat, contact.archived, contact.markedUnread, contact.mutedUntil)
    if (contact.accepted) chatQueries.setRequest(false, chat)
    return person
}

fun SottoDb.adopt(known: KnownGroup, now: Long): Long {
    val chat = chatOf(known.group)
    if (!isShared(Shared.group(known.group.id))) {
        grpQueries.setBlocked(known.blocked, known.group.id)
        adoptFlags(chat, known.archived, known.markedUnread, known.mutedUntil)
    }
    if (grpQueries.byId(known.group.id).executeAsOne().revision < 0) todo(Work.ReadGroup(known.group.id), now, once = true)
    return chat
}

fun SottoDb.adopt(link: KnownLink, now: Long) {
    val name = link.key.base64()
    if (isShared(Shared.link(name))) return
    val row = callLinkQueries.linkByKey(name).executeAsOneOrNull()
    if (link.deletedAt > 0) {
        if (row != null && row.deleted_at == 0L) callLinkQueries.deleteLink(link.deletedAt, name)
        return
    }
    if (row == null) callLinkQueries.addLink(name, link.admin?.array, now) else if (link.admin != null) callLinkQueries.setAdmin(link.admin.array, name)
    if (row == null || row.expires_at == 0L) todo(Work.ReadLink(name), now, once = true)
}

private fun SottoDb.adoptFlags(chat: Long, archived: Boolean, markedUnread: Boolean, mutedUntil: Long) {
    val row = chatQueries.byId(chat).executeAsOne()
    if (row.archived != archived) chatQueries.setArchived(archived, chat)
    if (row.marked_unread != markedUnread) chatQueries.setMarkedUnread(markedUnread, chat)
    if (row.muted_until != mutedUntil) chatQueries.setMuted(mutedUntil, chat)
}

fun SottoDb.adopt(account: KnownAccount) {
    val me = self
    account.profileKey?.let {
        this[Account.PROFILE_KEY] = it
        learnProfileKey(me, it)
    }
    if (isShared(Shared.ACCOUNT)) return
    this[Account.GIVEN_NAME] = account.givenName
    this[Account.FAMILY_NAME] = account.familyName
    this[Account.USERNAME] = account.username.orEmpty()
    this[Account.USERNAME_LINK] = account.usernameLink
    val before = personQueries.byId(me).executeAsOne()
    personQueries.setProfile(listOf(account.givenName, account.familyName).filter { it.isNotBlank() }.joinToString(" "), before.about, before.profile_at, me)
    personQueries.setUsername(account.username?.ifEmpty { null }, me)
    this[Choice.READ_RECEIPTS] = account.readReceipts
    this[Choice.TYPING] = account.typing
    val notes = chatWith(me)
    adoptFlags(notes, account.notesArchived, account.notesMarkedUnread, 0)
    val pinned = account.pins.mapNotNull { pin ->
        when (pin) {
            is KnownAccount.Pin.Person -> personQueries.byAci(pin.aci).executeAsOneOrNull()?.let { chatWith(it.id) }
            is KnownAccount.Pin.Group -> chatQueries.byGroup(pin.id).executeAsOneOrNull()?.id
        }
    }
    for (chat in chatQueries.pins().executeAsList()) if (chat !in pinned) chatQueries.setPinned(null, chat)
    pinned.forEachIndexed { i, chat -> chatQueries.setPinned(i + 1L, chat) }
}

/** A group as the server knows it. */
class GroupState(
    val revision: Long,
    val title: String,
    val about: String,
    val timer: Long,
    val onlyAdminsWrite: Boolean,
    val adminsEdit: Boolean,
    val adminsAdd: Boolean,
    val linkPassword: Bytes?,
    val linkOpen: Boolean,
    val linkAsks: Boolean,
    val members: List<GroupMember>,
)

class GroupMember(val aci: String?, val pni: String?, val role: Role, val profileKey: Bytes? = null, val addedBy: String? = null, val at: Long = 0)

/**
 * Takes over the state of a group and notes in its chat what is new. [by] is who changed it, if that is known, or who
 * brought us into it the first time; of all else nothing is noted then, since everything is new.
 */
fun SottoDb.adopt(id: String, state: GroupState, by: Long?, now: Long) {
    val old = grpQueries.byId(id).executeAsOne()
    if (old.revision >= state.revision) return
    val before = grpQueries.members(id).executeAsList().associate { it.person to it.role }
    val me = self
    val after = LinkedHashMap<Long, GroupMember>()
    for (member in state.members) {
        val person = if (member.aci == this[Account.ACI] || (member.pni != null && member.pni == this[Account.PNI])) me else person(member.aci, member.pni)
        member.profileKey?.let { if (person != me && learnProfileKey(person, it)) todo(Work.ReadProfile(person), now, once = true) }
        // Someone can be invited by the number and be in with the account; being in counts.
        if (after[person]?.role?.isIn != true) after[person] = member
    }
    val mine = after[me]
    val standing = when (mine?.role) {
        Role.ADMIN -> Standing.ADMIN
        Role.MEMBER -> Standing.MEMBER
        Role.INVITED -> Standing.INVITED
        Role.ASKING -> Standing.ASKING
        Role.BANNED, null -> Standing.GONE
    }
    grpQueries.setState(
        state.revision, state.title, state.about, state.onlyAdminsWrite, state.adminsEdit, state.adminsAdd, state.linkPassword?.array,
        state.linkOpen, state.linkAsks, standing, mine?.addedBy?.takeIf { standing == Standing.INVITED }?.let { person(it) }, id,
    )
    grpQueries.clearMembers(id)
    for ((person, member) in after) grpQueries.putMember(id, person, member.role, member.addedBy?.let { person(it) }, member.at)
    val chat = chatQueries.byGroup(id).executeAsOneOrNull() ?: return
    if (old.revision < 0) {
        if (chat.timer != state.timer) chatQueries.setTimer(state.timer, chat.timer_version, chat.id)
        // Someone put us into it just now, or it was made on another device of ours. Otherwise it is only new to this phone.
        if (by == me) chatQueries.touch(now, chat.id)
        else if (by != null && (standing.isIn || standing == Standing.INVITED)) {
            addEvent(chat.id, by, Event.Group(if (standing.isIn) GroupNews.ADDED else GroupNews.INVITED, by, listOf(me)), now, now, unread = true)
        }
        return
    }
    // Whoever left must not read what is written from now on: the group gets a new key of ours.
    val left = before.filter { it.value.isIn && after[it.key]?.role?.isIn != true }.keys
    if (left.isNotEmpty()) grpQueries.setDistribution(null, 0, id)
    val joined = after.filter { it.value.role.isIn && before[it.key]?.isIn != true }.keys
    val news = ArrayList<Event>()
    fun note(what: GroupNews, people: Collection<Long>, text: String? = null) { news += Event.Group(what, by, people.toList(), text) }
    if (old.title != state.title) note(GroupNews.NAMED, emptyList(), state.title)
    if (old.about != state.about) note(GroupNews.DESCRIBED, emptyList())
    val alone = joined.filter { it == by || by == null }
    if (alone.isNotEmpty()) note(GroupNews.JOINED, alone)
    if (joined.size > alone.size) note(GroupNews.ADDED, joined - alone.toSet())
    val went = left.filter { it == by || by == null }
    if (went.isNotEmpty()) note(GroupNews.LEFT, went)
    if (left.size > went.size) note(GroupNews.REMOVED, left - went.toSet())
    val raised = after.filter { it.value.role == Role.ADMIN && before[it.key] == Role.MEMBER }.keys
    if (raised.isNotEmpty()) note(GroupNews.MADE_ADMIN, raised)
    val lowered = after.filter { it.value.role == Role.MEMBER && before[it.key] == Role.ADMIN }.keys
    if (lowered.isNotEmpty()) note(GroupNews.NO_ADMIN, lowered)
    val asking = after.filter { it.value.role == Role.ASKING && before[it.key] != Role.ASKING }.keys
    if (asking.isNotEmpty() && standing == Standing.ADMIN) note(GroupNews.ASKED, asking)
    if (chat.timer != state.timer) {
        chatQueries.setTimer(state.timer, chat.timer_version, chat.id)
        news += Event.Timer(state.timer)
    }
    // Events of one change come one after the other.
    news.forEachIndexed { i, event -> addEvent(chat.id, by ?: me, event, now + i, now) }
}
