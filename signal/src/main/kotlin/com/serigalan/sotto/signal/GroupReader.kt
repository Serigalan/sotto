// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Bytes
import com.serigalan.sotto.core.GroupMember
import com.serigalan.sotto.core.GroupState
import com.serigalan.sotto.model.Role
import java.io.IOException
import okio.ByteString
import org.signal.libsignal.protocol.ServiceId
import org.signal.libsignal.zkgroup.InvalidInputException
import org.signal.libsignal.zkgroup.VerificationFailedException
import org.signal.libsignal.zkgroup.groups.ClientZkGroupCipher
import org.signal.libsignal.zkgroup.groups.GroupSecretParams
import org.signal.libsignal.zkgroup.groups.ProfileKeyCiphertext
import org.signal.libsignal.zkgroup.groups.UuidCiphertext
import org.signal.storageservice.storage.protos.groups.AccessControl.AccessRequired
import org.signal.storageservice.storage.protos.groups.Group
import org.signal.storageservice.storage.protos.groups.GroupAttributeBlob
import org.signal.storageservice.storage.protos.groups.Member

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
            people += GroupMember(id.toServiceIdString(), null, role, key(member.profileKey, id), since = member.joinedAtVersion.toLong())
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

    fun person(encrypted: ByteString): ServiceId? = try {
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
