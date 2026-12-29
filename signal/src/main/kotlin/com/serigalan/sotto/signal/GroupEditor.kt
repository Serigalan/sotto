// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.Bytes
import com.serigalan.sotto.core.Change
import com.serigalan.sotto.core.Clock
import com.serigalan.sotto.core.GroupEdit
import com.serigalan.sotto.core.GroupEditing
import com.serigalan.sotto.core.GroupLinkResult
import com.serigalan.sotto.core.GroupPreview
import com.serigalan.sotto.core.GroupRef
import com.serigalan.sotto.core.GroupResult
import com.serigalan.sotto.core.Told
import com.serigalan.sotto.core.Work
import com.serigalan.sotto.core.addEvent
import com.serigalan.sotto.core.adopt
import com.serigalan.sotto.core.chatOf
import com.serigalan.sotto.core.get
import com.serigalan.sotto.core.self
import com.serigalan.sotto.core.todo
import com.serigalan.sotto.model.Event
import com.serigalan.sotto.model.GroupNews
import com.serigalan.sotto.model.Standing
import com.serigalan.sotto.store.Store
import java.io.IOException
import java.security.SecureRandom
import java.util.Base64
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.signal.libsignal.protocol.ServiceId
import org.signal.libsignal.zkgroup.InvalidInputException
import org.signal.libsignal.zkgroup.groups.ClientZkGroupCipher
import org.signal.libsignal.zkgroup.groups.GroupMasterKey
import org.signal.libsignal.zkgroup.groups.GroupSecretParams
import org.signal.libsignal.zkgroup.profiles.ClientZkProfileOperations
import org.signal.libsignal.zkgroup.profiles.ProfileKey
import org.signal.storageservice.storage.protos.groups.AccessControl
import org.signal.storageservice.storage.protos.groups.AccessControl.AccessRequired
import org.signal.storageservice.storage.protos.groups.Group
import org.signal.storageservice.storage.protos.groups.GroupAttributeBlob
import org.signal.storageservice.storage.protos.groups.GroupChange
import org.signal.storageservice.storage.protos.groups.GroupChange.Actions
import org.signal.storageservice.storage.protos.groups.GroupInviteLink
import org.signal.storageservice.storage.protos.groups.Member
import org.signal.storageservice.storage.protos.groups.MemberBanned
import org.signal.storageservice.storage.protos.groups.MemberPendingAdminApproval
import org.signal.storageservice.storage.protos.groups.MemberPendingProfileKey

/** Changes groups on the server and tells their members, who then read them anew. */
internal class GroupEditor(private val service: Service, private val groups: GroupServer, private val store: Store, private val clock: Clock, private val worked: () -> Unit) : GroupEditing {

    /** Someone as the server is to see them: encrypted for the group. */
    private class Person(val row: Long, val id: ServiceId, val key: ProfileKey?)

    private suspend fun person(row: Long): Person? = store.read {
        val person = personQueries.byId(row).executeAsOneOrNull() ?: return@read null
        val aci = person.aci
        val pni = person.pni
        val id = if (aci != null) ServiceId.Aci.parseFromString(aci) else if (pni != null) ServiceId.Pni.parseFromString("PNI:$pni") else return@read null
        Person(row, id, person.profile_key?.let(::ProfileKey))
    }

    private suspend fun self(): Person = store.read { Person(self, ServiceId.Aci.parseFromString(this[Account.ACI]!!), this[Account.PROFILE_KEY]?.let { ProfileKey(it.array) }) }

    /** Encrypts what goes into one group. */
    private inner class Pen(private val secret: GroupSecretParams) {
        private val cipher = ClientZkGroupCipher(secret)

        fun id(person: Person): ByteString = cipher.encrypt(person.id).serialize().toByteString()
        fun title(text: String) = blob(GroupAttributeBlob(title = text))
        fun about(text: String) = blob(GroupAttributeBlob(descriptionText = text))
        fun timer(seconds: Long) = blob(GroupAttributeBlob(disappearingMessagesDuration = seconds.toInt()))
        private fun blob(blob: GroupAttributeBlob) = cipher.encryptBlob(blob.encode()).toByteString()

        /** Shows the server that someone has the profile they have, without saying who it is. Null when it is not known. */
        suspend fun proof(person: Person): Reply<ByteString?> {
            val aci = person.id as? ServiceId.Aci ?: return Reply.Ok(null)
            val credential = when (val reply = service.credential(aci, person.key ?: return Reply.Ok(null), groups.parameters)) {
                is Reply.Ok -> reply.value
                is Reply.Later -> return reply
                is Reply.No -> return Reply.Ok(null)
            }
            return Reply.Ok(ClientZkProfileOperations(groups.parameters).createProfileKeyCredentialPresentation(secret, credential).serialize().toByteString())
        }
    }

    override suspend fun edit(group: String, edit: GroupEdit): GroupResult {
        val secret = groups.secretOf(group) ?: return GroupResult.FAILED
        val pen = Pen(secret)
        repeat(TRIES) {
            val now = groups.get(secret).or {
                if (!outAlready(it) || (edit !is GroupEdit.Leave && edit != GroupEdit.Withdraw)) return result(it)
                left(group, told = false)
                return GroupResult.DONE
            }.group ?: return GroupResult.FAILED
            val actions = actions(edit, now, GroupReader(secret), pen).or { return result(it) } ?: return GroupResult.DONE
            when (val reply = groups.change(secret, actions.copy(version = now.version + 1))) {
                is Reply.Ok -> {
                    finish(group, now.version + 1, reply.value)
                    if (edit is GroupEdit.Leave || edit == GroupEdit.Withdraw) left(group, told = edit is GroupEdit.Leave)
                    return GroupResult.DONE
                }
                // Someone else was faster: once more with what is there now.
                is Reply.No -> if (reply.status != CONFLICT) return result(reply)
                is Reply.Later -> return result(reply)
            }
        }
        return GroupResult.FAILED
    }

    /** The server shows a group only to its members, and to those who may become some. */
    private fun outAlready(reply: Reply<kotlin.Nothing>) = reply is Reply.No && (reply.status == 403 || reply.status == 404)

    private fun result(reply: Reply<kotlin.Nothing>) = when {
        reply is Reply.Later -> GroupResult.OFFLINE
        reply is Reply.No && reply.status == 403 -> GroupResult.NOT_ALLOWED
        else -> GroupResult.FAILED
    }

    /** Takes over the new state here, and tells everyone it concerns, those included who are no longer in the group. */
    private suspend fun finish(id: String, revision: Int, change: GroupChange?) {
        val before = concerned(id)
        if (groups.read(id, Told(store.read { self }, revision.toLong())) is Reply.No) {
            // We are out of it, but whoever hears from us has to know that there is something new to read.
            store.write { grpQueries.setRevision(revision.toLong(), id) }
        }
        val people = (before + concerned(id)).distinct()
        store.write {
            val chat = chatQueries.byGroup(id).executeAsOne().id
            val now = clock.now()
            chatQueries.touch(now, chat)
            if (people.isNotEmpty()) todo(Work.Say(chat, now, Change.GroupNews(change?.encode()?.let { Bytes(it).base64() }), people), now)
        }
        worked()
    }

    /** Once out of a group we can no longer read that we are. */
    private suspend fun left(id: String, told: Boolean) = store.write {
        val now = clock.now()
        grpQueries.setStanding(Standing.GONE, id)
        grpQueries.dropMember(id, self)
        if (told) addEvent(chatQueries.byGroup(id).executeAsOne().id, self, Event.Group(GroupNews.LEFT, self, listOf(self)), now, now)
    }

    private suspend fun concerned(id: String): List<Long> = store.read { grpQueries.members(id).executeAsList().filter { (it.aci != null || it.pni != null) && it.person != self }.map { it.person } }

    /** What the server has to do for [edit]; null when that is so already. */
    private suspend fun actions(edit: GroupEdit, now: Group, reader: GroupReader, pen: Pen): Reply<Actions?> {
        fun ok(actions: Actions) = Reply.Ok(actions)
        suspend fun of(row: Long) = person(row)
        return when (edit) {
            is GroupEdit.Rename -> ok(Actions(modifyTitle = Actions.ModifyTitleAction(pen.title(edit.title))))
            is GroupEdit.Describe -> ok(Actions(modifyDescription = Actions.ModifyDescriptionAction(pen.about(edit.text))))
            is GroupEdit.Timer -> ok(Actions(modifyDisappearingMessageTimer = Actions.ModifyDisappearingMessageTimerAction(pen.timer(edit.seconds))))
            is GroupEdit.OnlyAdminsWrite -> ok(Actions(modify_announcements_only = Actions.ModifyAnnouncementsOnlyAction(edit.on)))
            is GroupEdit.Add -> add(edit.people.mapNotNull { of(it) }, now, reader, pen)
            is GroupEdit.Remove -> Reply.Ok(of(edit.person)?.let { remove(it, now, reader, pen) })
            is GroupEdit.SetAdmin -> Reply.Ok(of(edit.person)?.let { Actions(modifyMemberRoles = listOf(Actions.ModifyMemberRoleAction(pen.id(it), if (edit.admin) Member.Role.ADMINISTRATOR else Member.Role.DEFAULT))) })
            is GroupEdit.Approve -> Reply.Ok(of(edit.person)?.let { Actions(promoteMembersPendingAdminApproval = listOf(Actions.PromoteMemberPendingAdminApprovalAction(pen.id(it), Member.Role.DEFAULT))) })
            is GroupEdit.Link -> {
                val access = if (!edit.open) AccessRequired.UNSATISFIABLE else if (edit.asks) AccessRequired.ADMINISTRATOR else AccessRequired.ANY
                // The first time a link needs something nobody can guess.
                val password = if (edit.open && now.inviteLinkPassword.size == 0) Actions.ModifyInviteLinkPasswordAction(password()) else null
                ok(Actions(modifyAddFromInviteLinkAccess = Actions.ModifyAddFromInviteLinkAccessControlAction(access), modifyInviteLinkPassword = password))
            }
            GroupEdit.NewLink -> ok(Actions(modifyInviteLinkPassword = Actions.ModifyInviteLinkPasswordAction(password())))
            is GroupEdit.Leave -> {
                val heir = edit.heir?.let { of(it) }?.let { Actions.ModifyMemberRoleAction(pen.id(it), Member.Role.ADMINISTRATOR) }
                ok(Actions(deleteMembers = listOf(Actions.DeleteMemberAction(pen.id(self()))), modifyMemberRoles = listOfNotNull(heir)))
            }
            GroupEdit.AcceptInvitation -> accept(now, reader, pen)
            GroupEdit.Withdraw -> Reply.Ok(withdraw(now, reader, pen))
        }
    }

    private fun password(): ByteString = ByteArray(16).also(SecureRandom()::nextBytes).toByteString()

    private suspend fun add(people: List<Person>, now: Group, reader: GroupReader, pen: Pen): Reply<Actions?> {
        val there = now.members.mapNotNull { reader.person(it.userId) } + now.membersPendingProfileKey.mapNotNull { it.member?.let { m -> reader.person(m.userId) } }
        val new = people.filter { it.id !in there }
        if (new.isEmpty()) return Reply.Ok(null)
        val members = ArrayList<Actions.AddMemberAction>()
        val invited = ArrayList<Actions.AddMemberPendingProfileKeyAction>()
        val me = pen.id(self())
        for (person in new) {
            val proof = pen.proof(person).or { return it }
            if (proof != null) members += Actions.AddMemberAction(Member(role = Member.Role.DEFAULT, presentation = proof))
            else invited += Actions.AddMemberPendingProfileKeyAction(MemberPendingProfileKey(member = Member(userId = pen.id(person), role = Member.Role.DEFAULT), addedByUserId = me))
        }
        // Whoever was removed once and is wanted again must not be kept out by that.
        val banned = now.members_banned.mapNotNull { reader.person(it.userId) }
        val pardoned = new.filter { it.id in banned }.map { Actions.DeleteMemberBannedAction(pen.id(it)) }
        return Reply.Ok(Actions(addMembers = members, addMembersPendingProfileKey = invited, delete_members_banned = pardoned))
    }

    private fun remove(person: Person, now: Group, reader: GroupReader, pen: Pen): Actions? {
        val id = pen.id(person)
        val banned = if (now.members_banned.any { reader.person(it.userId) == person.id }) emptyList() else listOf(Actions.AddMemberBannedAction(MemberBanned(userId = id)))
        return when {
            now.members.any { reader.person(it.userId) == person.id } -> Actions(deleteMembers = listOf(Actions.DeleteMemberAction(id)), add_members_banned = banned)
            now.membersPendingAdminApproval.any { reader.person(it.userId) == person.id } ->
                Actions(deleteMembersPendingAdminApproval = listOf(Actions.DeleteMemberPendingAdminApprovalAction(id)), add_members_banned = banned)
            now.membersPendingProfileKey.any { it.member?.let { m -> reader.person(m.userId) } == person.id } -> Actions(deleteMembersPendingProfileKey = listOf(Actions.DeleteMemberPendingProfileKeyAction(id)))
            else -> null
        }
    }

    /** We may have been invited by our account or by our number; the second is answered in another way. */
    private suspend fun accept(now: Group, reader: GroupReader, pen: Pen): Reply<Actions?> {
        val me = self()
        val proof = pen.proof(me).or { return it } ?: return Reply.No(0, "no proof of our own profile")
        val byAccount = now.membersPendingProfileKey.any { it.member?.let { m -> reader.person(m.userId) } == me.id }
        return Reply.Ok(
            if (byAccount) Actions(promoteMembersPendingProfileKey = listOf(Actions.PromoteMemberPendingProfileKeyAction(presentation = proof)))
            else Actions(promote_members_pending_pni_aci_profile_key = listOf(Actions.PromoteMemberPendingPniAciProfileKeyAction(presentation = proof))),
        )
    }

    private suspend fun withdraw(now: Group, reader: GroupReader, pen: Pen): Actions? {
        val me = self()
        val pni = store.read { this[Account.PNI] }?.let { ServiceId.Pni.parseFromString("PNI:$it") }
        val invited = now.membersPendingProfileKey.mapNotNull { it.member }.firstOrNull { m -> reader.person(m.userId).let { it == me.id || (pni != null && it == pni) } }
        return when {
            invited != null -> Actions(deleteMembersPendingProfileKey = listOf(Actions.DeleteMemberPendingProfileKeyAction(invited.userId)))
            now.membersPendingAdminApproval.any { reader.person(it.userId) == me.id } -> Actions(deleteMembersPendingAdminApproval = listOf(Actions.DeleteMemberPendingAdminApprovalAction(pen.id(me))))
            else -> null
        }
    }

    override suspend fun create(title: String, people: List<Long>, timer: Long): Long? {
        val master = ByteArray(32).also(SecureRandom()::nextBytes)
        val secret = GroupSecretParams.deriveFromMasterKey(GroupMasterKey(master))
        val pen = Pen(secret)
        val me = self()
        val members = arrayListOf(Member(role = Member.Role.ADMINISTRATOR, presentation = pen.proof(me).orNull() ?: return null))
        val invited = ArrayList<MemberPendingProfileKey>()
        for (person in people.mapNotNull { person(it) }) {
            val proof = pen.proof(person).or { return null }
            if (proof != null) members += Member(role = Member.Role.DEFAULT, presentation = proof)
            else invited += MemberPendingProfileKey(member = Member(userId = pen.id(person), role = Member.Role.DEFAULT), addedByUserId = pen.id(me))
        }
        val group = Group(
            publicKey = secret.publicParams.serialize().toByteString(), title = pen.title(title), disappearingMessagesTimer = pen.timer(timer),
            accessControl = AccessControl(attributes = AccessRequired.MEMBER, members = AccessRequired.MEMBER, addFromInviteLink = AccessRequired.UNSATISFIABLE, memberLabel = AccessRequired.MEMBER),
            members = members, membersPendingProfileKey = invited,
        )
        if (groups.create(secret, group) !is Reply.Ok) return null
        return enter(GroupRef(groupId(master)!!, Bytes(master), 0), Event.Group(GroupNews.CREATED))
    }

    /** Has the chat of a group that is new to this phone, and tells its members. */
    private suspend fun enter(ref: GroupRef, event: Event?, change: GroupChange? = null): Long {
        val chat = store.write { chatOf(ref) }
        finish(ref.id, ref.revision.toInt(), change)
        store.write { if (event != null) addEvent(chat, self, event, clock.now(), clock.now()) }
        return chat
    }

    override suspend fun link(group: String): String? {
        val row = store.read { grpQueries.byId(group).executeAsOneOrNull() }?.takeIf { it.link_open } ?: return null
        val contents = GroupInviteLink.GroupInviteLinkContentsV1(row.master_key.toByteString(), row.link_password?.toByteString() ?: return null)
        return LINK + Base64.getUrlEncoder().withoutPadding().encodeToString(GroupInviteLink(contentsV1 = contents).encode())
    }

    private class Key(val master: ByteArray, val password: ByteArray)

    private fun parse(link: String): Key? = try {
        val part = link.trim().substringAfter("signal.group/#", "").ifEmpty { throw IOException("no group link") }
        GroupInviteLink.ADAPTER.decode(Base64.getUrlDecoder().decode(part)).contentsV1?.takeIf { it.groupMasterKey.size == 32 }?.let { Key(it.groupMasterKey.toByteArray(), it.inviteLinkPassword.toByteArray()) }
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    override suspend fun look(link: String): GroupLinkResult {
        val key = parse(link) ?: return GroupLinkResult.Not.NO_LINK
        val id = groupId(key.master) ?: return GroupLinkResult.Not.NO_LINK
        val chat = store.read { grpQueries.byId(id).executeAsOneOrNull()?.takeIf { it.standing.isIn }?.let { chatQueries.byGroup(id).executeAsOne().id } }
        val secret = GroupSecretParams.deriveFromMasterKey(GroupMasterKey(key.master))
        val info = groups.look(secret, key.password).or { return if (chat != null) GroupLinkResult.Joined(chat) else refused(it) }
        val reader = GroupReader(secret)
        val preview = GroupPreview(
            reader.blob(info.title)?.title.orEmpty(), reader.blob(info.description)?.descriptionText.orEmpty(), info.memberCount,
            asks = info.addFromInviteLink == AccessRequired.ADMINISTRATOR, waiting = info.pendingAdminApproval, chat = chat,
        )
        return GroupLinkResult.Found(preview)
    }

    private fun refused(reply: Reply<kotlin.Nothing>) = when {
        reply is Reply.Later -> GroupLinkResult.Not.OFFLINE
        reply is Reply.No && reply.why == "banned" -> GroupLinkResult.Not.BANNED
        else -> GroupLinkResult.Not.NOT_ACTIVE
    }

    override suspend fun join(link: String): GroupLinkResult {
        val key = parse(link) ?: return GroupLinkResult.Not.NO_LINK
        val secret = try {
            GroupSecretParams.deriveFromMasterKey(GroupMasterKey(key.master))
        } catch (_: InvalidInputException) {
            return GroupLinkResult.Not.NO_LINK
        }
        val pen = Pen(secret)
        repeat(TRIES) {
            val info = groups.look(secret, key.password).or { return refused(it) }
            val proof = pen.proof(self()).or { return refused(it) } ?: return GroupLinkResult.Not.OFFLINE
            val asks = info.addFromInviteLink == AccessRequired.ADMINISTRATOR
            val actions = if (asks) Actions(version = info.version + 1, addMembersPendingAdminApproval = listOf(Actions.AddMemberPendingAdminApprovalAction(MemberPendingAdminApproval(presentation = proof))))
            else Actions(version = info.version + 1, addMembers = listOf(Actions.AddMemberAction(Member(role = Member.Role.DEFAULT, presentation = proof), joinFromInviteLink = true)))
            when (val reply = groups.change(secret, actions, key.password)) {
                is Reply.Ok -> {
                    val ref = GroupRef(groupId(key.master)!!, Bytes(key.master), (info.version + 1).toLong())
                    if (!asks) return GroupLinkResult.Joined(enter(ref, null, reply.value))
                    // Nobody lets us read the group yet; what the link tells has to do.
                    val chat = store.write {
                        chatOf(ref).also {
                            grpQueries.setState(-1, GroupReader(secret).blob(info.title)?.title.orEmpty(), "", false, false, false, null, false, false, Standing.ASKING, null, ref.id)
                            chatQueries.touch(clock.now(), it)
                        }
                    }
                    return GroupLinkResult.Joined(chat)
                }
                is Reply.No -> if (reply.status != CONFLICT) return refused(reply)
                is Reply.Later -> return refused(reply)
            }
        }
        return GroupLinkResult.Not.OFFLINE
    }

    private companion object {
        const val LINK = "https://signal.group/#"
        const val CONFLICT = 409
        const val TRIES = 4
    }
}
