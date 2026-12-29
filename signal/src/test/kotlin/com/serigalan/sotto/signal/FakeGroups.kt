// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Bytes
import com.serigalan.sotto.core.Clock
import com.serigalan.sotto.core.Vouched
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.signal.libsignal.protocol.ServiceId
import org.signal.libsignal.zkgroup.GenericServerSecretParams
import org.signal.libsignal.zkgroup.ServerSecretParams
import org.signal.libsignal.zkgroup.auth.AuthCredentialPresentation
import org.signal.libsignal.zkgroup.auth.ServerZkAuthOperations
import org.signal.libsignal.zkgroup.calllinks.CallLinkAuthCredentialPresentation
import org.signal.libsignal.zkgroup.calllinks.CallLinkAuthCredentialResponse
import org.signal.libsignal.zkgroup.calllinks.CallLinkPublicParams
import org.signal.libsignal.zkgroup.calllinks.CreateCallLinkCredentialRequest
import org.signal.libsignal.zkgroup.groups.GroupPublicParams
import org.signal.libsignal.zkgroup.groups.UuidCiphertext
import org.signal.libsignal.zkgroup.groupsend.GroupSendDerivedKeyPair
import org.signal.libsignal.zkgroup.groupsend.GroupSendEndorsementsResponse
import org.signal.libsignal.zkgroup.groupsend.GroupSendFullToken
import org.signal.libsignal.zkgroup.profiles.ClientZkProfileOperations
import org.signal.libsignal.zkgroup.profiles.ExpiringProfileKeyCredential
import org.signal.libsignal.zkgroup.profiles.ProfileKey
import org.signal.libsignal.zkgroup.profiles.ProfileKeyCredentialPresentation
import org.signal.libsignal.zkgroup.profiles.ServerZkProfileOperations
import org.signal.storageservice.storage.protos.groups.AccessControl.AccessRequired
import org.signal.storageservice.storage.protos.groups.ExternalGroupCredential
import org.signal.storageservice.storage.protos.groups.Group
import org.signal.storageservice.storage.protos.groups.GroupChange
import org.signal.storageservice.storage.protos.groups.GroupChangeResponse
import org.signal.storageservice.storage.protos.groups.GroupJoinInfo
import org.signal.storageservice.storage.protos.groups.GroupResponse
import org.signal.storageservice.storage.protos.groups.Member

/**
 * The server for groups. Like the real one it only ever sees encrypted names and titles, checks the proofs it is
 * shown, and lets only members and admins do what they may.
 */
internal class FakeGroups(private val clock: Clock) {
    private val secret = ServerSecretParams.generate()
    val parameters = secret.publicParams
    private val groups = ConcurrentHashMap<ByteString, Group>()

    /** Done once before the next change is looked at, as if someone else had been faster. */
    var meanwhile: (() -> Unit)? = null

    private val web = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = synchronized(groups) { answer(request) }
        }
        start()
    }
    val address: String get() = web.url("/").toString().removeSuffix("/")

    fun passes(aci: String, pni: String): String {
        val today = Instant.ofEpochMilli(clock.now()).truncatedTo(ChronoUnit.DAYS)
        val id = ServiceId.Aci.parseFromString(aci)
        val number = ServiceId.Pni.parseFromString("PNI:$pni")
        val passes = (0..6L).map { today.plus(it, ChronoUnit.DAYS) }.map { day ->
            """{"redemptionTime":${day.epochSecond},"credential":"${Base64.getEncoder().encodeToString(ServerZkAuthOperations(secret).issueAuthCredentialWithPniZkc(id, number, day).serialize())}"}"""
        }
        val forLinks = (0..6L).map { today.plus(it, ChronoUnit.DAYS) }.map { day ->
            """{"redemptionTime":${day.epochSecond},"credential":"${Base64.getEncoder().encodeToString(CallLinkAuthCredentialResponse.issueCredential(id, day, generic).serialize())}"}"""
        }
        return """{"credentials":[${passes.joinToString(",")}],"callLinkAuthCredentials":[${forLinks.joinToString(",")}]}"""
    }

    /** What the chat server hands out for a profile it knows. */
    fun credential(aci: ServiceId.Aci, key: ProfileKey): ExpiringProfileKeyCredential {
        val operations = ClientZkProfileOperations(parameters)
        val context = operations.createProfileKeyCredentialRequestContext(aci, key)
        val now = Instant.ofEpochMilli(clock.now())
        val response = ServerZkProfileOperations(secret).issueExpiringProfileKeyCredential(context.request, aci, key.getCommitment(aci), now.truncatedTo(ChronoUnit.DAYS).plus(7, ChronoUnit.DAYS))
        return operations.receiveExpiringProfileKeyCredential(context, response, now)
    }

    /** What call links are proved with. */
    val generic: GenericServerSecretParams = GenericServerSecretParams.generate()

    /** The calls behind links, by their public side: the name as it was given, whether one has to be let in, and who is there. */
    class LinkCall(val room: Bytes, val public: CallLinkPublicParams, val admin: Bytes, var asks: Boolean) {
        var name = ""
        val inside = LinkedHashMap<String, UuidCiphertext>()
    }

    val links = HashMap<Bytes, LinkCall>()

    /** Who someone is to the call behind a link, if their pass is good. */
    fun whoIs(pass: Bytes, public: CallLinkPublicParams): UuidCiphertext =
        CallLinkAuthCredentialPresentation(pass.array).apply { verify(Instant.ofEpochMilli(clock.now()), generic, public) }.userId

    fun linkTicket(wish: String, aci: String): String {
        val day = Instant.ofEpochMilli(clock.now()).truncatedTo(ChronoUnit.DAYS)
        val request = CreateCallLinkCredentialRequest(Base64.getDecoder().decode(wish))
        val response = request.issueCredential(ServiceId.Aci.parseFromString(aci), day, generic)
        return """{"redemptionTime":${day.epochSecond},"credential":"${Base64.getEncoder().encodeToString(response.serialize())}"}"""
    }

    /** The word of the server for everyone in a call, as RingRTC hands it on to one of them. */
    fun vouch(call: LinkCall, me: String): Vouched {
        val end = Instant.ofEpochMilli(clock.now()).truncatedTo(ChronoUnit.DAYS).plus(2, ChronoUnit.DAYS)
        val all = call.inside.entries.toList()
        val answer = GroupSendEndorsementsResponse.issue(all.map { it.value }, GroupSendDerivedKeyPair.forExpiration(end, secret))
        val words = answer.receive(all.map { it.value }, call.inside.getValue(me), Instant.ofEpochMilli(clock.now()), parameters).endorsements
        return Vouched(end.toEpochMilli(), all.zip(words).filter { it.first.key != me }.associate { (one, word) -> one.key to Bytes(word.serialize()) })
    }

    /** Whoever writes to many at once has to show the word of this server for all of them. */
    fun check(token: GroupSendFullToken, to: Collection<ServiceId>) =
        token.verify(to, Instant.ofEpochMilli(clock.now()), GroupSendDerivedKeyPair.forExpiration(token.expiration, secret))

    private fun word(group: Group): ByteString {
        val end = Instant.ofEpochMilli(clock.now()).truncatedTo(ChronoUnit.DAYS).plus(2, ChronoUnit.DAYS)
        return GroupSendEndorsementsResponse.issue(group.members.map { UuidCiphertext(it.userId.toByteArray()) }, GroupSendDerivedKeyPair.forExpiration(end, secret)).serialize().toByteString()
    }

    private fun ok(bytes: ByteArray) = MockResponse.Builder().body(Buffer().write(bytes)).build()
    private fun no(code: Int, why: String? = null) = MockResponse.Builder().code(code).apply { if (why != null) setHeader("X-Signal-Forbidden-Reason", why) }.build()

    private fun bytes(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun answer(request: RecordedRequest): MockResponse {
        val (name, proof) = String(Base64.getDecoder().decode(request.headers["Authorization"]!!.removePrefix("Basic "))).split(':').map(::bytes)
        val params = GroupPublicParams(name)
        val presentation = AuthCredentialPresentation(proof)
        ServerZkAuthOperations(secret).verifyAuthCredentialPresentation(params, presentation, Instant.ofEpochMilli(clock.now()))
        val who = presentation.uuidCiphertext.serialize().toByteString()
        val number = presentation.pniCiphertext?.serialize()?.toByteString()
        fun invited(group: Group) = group.membersPendingProfileKey.any { it.member?.userId == who || it.member?.userId == number }
        val group = groups[name.toByteString()]
        val member = group?.members?.find { it.userId == who }
        val path = request.url.encodedPath
        val link = request.url.queryParameter("inviteLinkPassword")
        return when {
            request.method == "PUT" -> {
                if (group != null) return no(409)
                val new = Group.ADAPTER.decode(request.body!!)
                groups[name.toByteString()] = new.copy(members = new.members.map { shown(it, params, 0) })
                ok(GroupResponse(new).encode())
            }
            group == null -> no(404)
            path == "/v2/groups/token" -> if (member == null) no(403) else ok(ExternalGroupCredential("proof").encode())
            path.startsWith("/v2/groups/join/") -> when {
                group.members_banned.any { it.userId == who } -> no(403, "banned")
                path.substringAfterLast('/') != url(group.inviteLinkPassword) || group.accessControl?.addFromInviteLink !in OPEN -> no(403)
                else -> ok(
                    GroupJoinInfo(
                        title = group.title, memberCount = group.members.size, addFromInviteLink = group.accessControl!!.addFromInviteLink, version = group.version,
                        pendingAdminApproval = group.membersPendingAdminApproval.any { it.userId == who },
                    ).encode(),
                )
            }
            request.method == "GET" -> if (member == null && !invited(group)) no(403) else ok(GroupResponse(group, if (member != null) word(group) else ByteString.EMPTY).encode())
            else -> {
                meanwhile?.let { it.also { meanwhile = null }() }
                val now = groups.getValue(name.toByteString())
                val actions = GroupChange.Actions.ADAPTER.decode(request.body!!)
                if (actions.version != now.version + 1) return no(409)
                if (member == null && link != url(now.inviteLinkPassword) && !invited(now)) return no(403)
                val admins = actions.modifyMemberRoles.isNotEmpty() || actions.deleteMembers.any { it.deletedUserId != who } || actions.modifyAddFromInviteLinkAccess != null || actions.promoteMembersPendingAdminApproval.isNotEmpty()
                if (admins && member?.role != Member.Role.ADMINISTRATOR) return no(403)
                groups[name.toByteString()] = apply(actions, now, params, number).copy(version = actions.version)
                ok(GroupChangeResponse(GroupChange(actions = actions.copy(sourceUserId = who).encode().toByteString(), serverSignature = ByteArray(64).toByteString())).encode())
            }
        }
    }

    /** Checks the proof someone brought along, and keeps what follows from it. */
    private fun shown(member: Member, params: GroupPublicParams, version: Int): Member {
        val presentation = ProfileKeyCredentialPresentation(member.presentation.toByteArray())
        ServerZkProfileOperations(secret).verifyProfileKeyCredentialPresentation(params, presentation, Instant.ofEpochMilli(clock.now()))
        return Member(presentation.uuidCiphertext.serialize().toByteString(), member.role, presentation.profileKeyCiphertext.serialize().toByteString(), joinedAtVersion = version)
    }

    private fun apply(a: GroupChange.Actions, g: Group, params: GroupPublicParams, number: ByteString?): Group {
        val asked = a.addMembersPendingAdminApproval.mapNotNull { it.added }.map { p -> shown(Member(presentation = p.presentation), params, a.version).let { p.copy(userId = it.userId, profileKey = it.profileKey, presentation = ByteString.EMPTY) } }
        val promoted = a.promoteMembersPendingProfileKey.map { shown(Member(role = Member.Role.DEFAULT, presentation = it.presentation), params, a.version) }
        // Whoever was invited by number comes with the account, and the number is no longer waited for.
        val byNumber = a.promote_members_pending_pni_aci_profile_key.map { shown(Member(role = Member.Role.DEFAULT, presentation = it.presentation), params, a.version) }
        val letIn = a.promoteMembersPendingAdminApproval.map { p -> g.membersPendingAdminApproval.first { it.userId == p.userId }.let { Member(it.userId, p.role, it.profileKey, joinedAtVersion = a.version) } }
        val gone = a.deleteMembers.map { it.deletedUserId }
        val access = g.accessControl!!
        return g.copy(
            title = a.modifyTitle?.title ?: g.title, description = a.modifyDescription?.description ?: g.description,
            disappearingMessagesTimer = a.modifyDisappearingMessageTimer?.timer ?: g.disappearingMessagesTimer, announcements_only = a.modify_announcements_only?.announcements_only ?: g.announcements_only,
            accessControl = access.copy(addFromInviteLink = a.modifyAddFromInviteLinkAccess?.addFromInviteLinkAccess ?: access.addFromInviteLink),
            inviteLinkPassword = a.modifyInviteLinkPassword?.inviteLinkPassword ?: g.inviteLinkPassword,
            members = (g.members.filter { it.userId !in gone } + a.addMembers.map { shown(it.added!!, params, a.version) } + promoted + byNumber + letIn)
                .map { m -> a.modifyMemberRoles.find { it.userId == m.userId }?.let { m.copy(role = it.role) } ?: m },
            membersPendingProfileKey = g.membersPendingProfileKey.filter { p -> p.member!!.userId !in a.deleteMembersPendingProfileKey.map { it.deletedUserId } && promoted.none { it.userId == p.member!!.userId } && (byNumber.isEmpty() || p.member!!.userId != number) } + a.addMembersPendingProfileKey.map { it.added!! },
            membersPendingAdminApproval = g.membersPendingAdminApproval.filter { p -> letIn.none { it.userId == p.userId } && p.userId !in a.deleteMembersPendingAdminApproval.map { it.deletedUserId } } + asked,
            members_banned = g.members_banned.filter { b -> b.userId !in a.delete_members_banned.map { it.deletedUserId } } + a.add_members_banned.map { it.added!! },
        )
    }

    private fun url(bytes: ByteString) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes.toByteArray())

    private companion object {
        val OPEN = setOf(AccessRequired.ANY, AccessRequired.ADMINISTRATOR)
    }
}
