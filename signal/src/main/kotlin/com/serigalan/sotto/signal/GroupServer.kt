// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.Bytes
import com.serigalan.sotto.core.Clock
import com.serigalan.sotto.core.GroupMember
import com.serigalan.sotto.core.GroupState
import com.serigalan.sotto.core.adopt
import com.serigalan.sotto.core.get
import com.serigalan.sotto.model.Role
import com.serigalan.sotto.model.Standing
import com.serigalan.sotto.store.Store
import java.io.IOException
import java.util.Base64
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Request
import okio.ByteString
import org.signal.libsignal.protocol.ServiceId
import org.signal.libsignal.zkgroup.InvalidInputException
import org.signal.libsignal.zkgroup.VerificationFailedException
import org.signal.libsignal.zkgroup.auth.AuthCredentialWithPni
import org.signal.libsignal.zkgroup.auth.AuthCredentialWithPniResponse
import org.signal.libsignal.zkgroup.auth.ClientZkAuthOperations
import org.signal.libsignal.zkgroup.groups.ClientZkGroupCipher
import org.signal.libsignal.zkgroup.groups.GroupMasterKey
import org.signal.libsignal.zkgroup.groups.GroupSecretParams
import org.signal.libsignal.zkgroup.groups.ProfileKeyCiphertext
import org.signal.libsignal.zkgroup.groups.UuidCiphertext
import org.signal.storageservice.storage.protos.groups.AccessControl.AccessRequired
import org.signal.storageservice.storage.protos.groups.Group
import org.signal.storageservice.storage.protos.groups.GroupAttributeBlob
import org.signal.storageservice.storage.protos.groups.GroupResponse
import org.signal.storageservice.storage.protos.groups.Member

/**
 * Groups as Signal keeps them: encrypted with a key only the members have, so that the server learns neither the
 * name of a group nor who is in it. We prove that we belong to it without saying who we are.
 */
internal class GroupServer(private val service: Service, private val http: Http, private val store: Store, private val clock: Clock, private val base: String = Servers.STORAGE) {
    private val lock = Mutex()
    private val passes = HashMap<Long, AuthCredentialWithPni>()

    @Serializable
    private class Passes(val credentials: List<Pass> = emptyList())

    @Serializable
    private class Pass(val redemptionTime: Long, val credential: String)

    /** Reads a group and notes what is new in its chat. */
    suspend fun read(id: String, by: Long?): Reply<Unit> {
        val key = store.read { grpQueries.byId(id).executeAsOneOrNull()?.master_key } ?: return Reply.Ok(Unit)
        val secret = GroupSecretParams.deriveFromMasterKey(GroupMasterKey(key))
        val login = when (val reply = login(secret)) {
            is Reply.Ok -> reply.value
            is Reply.Later -> return reply
            is Reply.No -> return reply
        }
        val reply = try {
            http.call(Request.Builder().url("$base/v2/groups/").header("Authorization", login).build()).reply { GroupResponse.ADAPTER.decode(it.body.bytes()) }
        } catch (_: IOException) {
            return Reply.Later()
        }
        return when (reply) {
            is Reply.Ok -> {
                val group = reply.value.group ?: return Reply.No(0, "no group")
                val state = GroupReader(secret).read(group)
                store.write { adopt(id, state, by, clock.now()) }
                Reply.Ok(Unit)
            }
            is Reply.Later -> reply
            is Reply.No -> {
                // Not a member, or the group is gone.
                if (reply.status == 403 || reply.status == 404) store.write { grpQueries.setStanding(Standing.GONE, id) }
                reply
            }
        }
    }

    /** Proves membership of the group behind [secret] for one request. */
    suspend fun login(secret: GroupSecretParams): Reply<String> {
        val pass = when (val reply = pass()) {
            is Reply.Ok -> reply.value
            is Reply.Later -> return reply
            is Reply.No -> return reply
        }
        val proof = ClientZkAuthOperations(Servers.groups).createAuthCredentialPresentation(secret, pass)
        val text = hex(secret.publicParams.serialize()) + ":" + hex(proof.serialize())
        return Reply.Ok("Basic " + Base64.getEncoder().encodeToString(text.encodeToByteArray()))
    }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    /** The pass of today. Signal hands them out for a week. */
    private suspend fun pass(): Reply<AuthCredentialWithPni> = lock.withLock {
        val today = clock.now() / DAY * DAY / 1000
        passes[today]?.let { return@withLock Reply.Ok(it) }
        val path = "/v1/certificate/auth/group?redemptionStartSeconds=$today&redemptionEndSeconds=${today + 7 * DAY / 1000}&v101=true"
        val json = when (val reply = service.ask("GET", path)) {
            is Reply.Ok -> reply.value.text
            is Reply.Later -> return@withLock reply
            is Reply.No -> return@withLock reply
        }
        class Who(val aci: String, val pni: String?, val salt: ByteArray?)

        val who = store.read { Who(this[Account.ACI]!!, this[Account.PNI], this[Account.SALT]?.array) }
        val aci = ServiceId.Aci.parseFromString(who.aci)
        val operations = ClientZkAuthOperations(Servers.groups)
        try {
            for (pass in JSON.decodeFromString(Passes.serializer(), json).credentials) {
                val response = AuthCredentialWithPniResponse(Base64.getDecoder().decode(pass.credential))
                passes[pass.redemptionTime] =
                    if (who.pni != null) operations.receiveAuthCredentialWithPniAsServiceId(aci, ServiceId.Pni.parseFromString("PNI:${who.pni}"), pass.redemptionTime, response)
                    else operations.receiveAuthCredentialWithoutPni(aci, who.salt ?: ByteArray(16), pass.redemptionTime, response)
            }
        } catch (_: VerificationFailedException) {
            return@withLock Reply.No(0, "bad pass")
        } catch (_: InvalidInputException) {
            return@withLock Reply.No(0, "bad pass")
        }
        passes[today]?.let { Reply.Ok(it) } ?: Reply.No(0, "no pass for today")
    }

    private companion object {
        const val DAY = 24 * 3_600_000L
        val JSON = Json { ignoreUnknownKeys = true }
    }
}

/** Decrypts a group. What cannot be read is left out: one odd entry must not hide the whole group. */
internal class GroupReader(secret: GroupSecretParams) {
    private val cipher = ClientZkGroupCipher(secret)

    fun read(group: Group): GroupState {
        val access = group.accessControl
        val link = access?.addFromInviteLink
        return GroupState(
            revision = group.version.toLong(), title = blob(group.title)?.title?.trim().orEmpty(), about = blob(group.description)?.descriptionText?.trim().orEmpty(),
            timer = blob(group.disappearingMessagesTimer)?.disappearingMessagesDuration?.toLong() ?: 0,
            onlyAdminsWrite = group.announcements_only,
            adminsEdit = access?.attributes == AccessRequired.ADMINISTRATOR, adminsAdd = access?.members == AccessRequired.ADMINISTRATOR,
            linkPassword = group.inviteLinkPassword.takeIf { it.size > 0 }?.kept(),
            linkOpen = link == AccessRequired.ANY || link == AccessRequired.ADMINISTRATOR, linkAsks = link == AccessRequired.ADMINISTRATOR,
            members = members(group),
        )
    }

    fun blob(bytes: ByteString): GroupAttributeBlob? {
        if (bytes.size == 0) return null
        return try {
            GroupAttributeBlob.ADAPTER.decode(cipher.decryptBlob(bytes.toByteArray()))
        } catch (_: VerificationFailedException) {
            null
        } catch (_: IOException) {
            null
        }
    }

    private fun members(group: Group): List<GroupMember> {
        val people = ArrayList<GroupMember>()
        for (member in group.members) {
            val id = person(member.userId) as? ServiceId.Aci ?: continue
            val role = if (member.role == Member.Role.ADMINISTRATOR) Role.ADMIN else Role.MEMBER
            people += GroupMember(id.toServiceIdString(), null, role, key(member.profileKey, id))
        }
        for (invited in group.membersPendingProfileKey) {
            val id = person(invited.member?.userId ?: continue) ?: continue
            val by = (person(invited.addedByUserId) as? ServiceId.Aci)?.toServiceIdString()
            val aci = (id as? ServiceId.Aci)?.toServiceIdString()
            people += GroupMember(aci, if (aci == null) id.toServiceIdString().removePrefix("PNI:") else null, Role.INVITED, null, by, invited.timestamp)
        }
        for (asking in group.membersPendingAdminApproval) {
            val id = person(asking.userId) as? ServiceId.Aci ?: continue
            people += GroupMember(id.toServiceIdString(), null, Role.ASKING, key(asking.profileKey, id), null, asking.timestamp)
        }
        return people
    }

    private fun person(encrypted: ByteString): ServiceId? = try {
        cipher.decrypt(UuidCiphertext(encrypted.toByteArray()))
    } catch (_: VerificationFailedException) {
        null
    } catch (_: InvalidInputException) {
        null
    }

    private fun key(encrypted: ByteString, id: ServiceId.Aci): Bytes? = try {
        if (encrypted.size == 0) null else Bytes(cipher.decryptProfileKey(ProfileKeyCiphertext(encrypted.toByteArray()), id).serialize())
    } catch (_: VerificationFailedException) {
        null
    } catch (_: InvalidInputException) {
        null
    }
}
