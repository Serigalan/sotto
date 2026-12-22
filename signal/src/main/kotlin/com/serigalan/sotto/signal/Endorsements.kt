// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import java.time.Instant
import okio.Buffer
import org.signal.libsignal.protocol.ServiceId
import org.signal.libsignal.zkgroup.InvalidInputException
import org.signal.libsignal.zkgroup.ServerPublicParams
import org.signal.libsignal.zkgroup.VerificationFailedException
import org.signal.libsignal.zkgroup.groups.ClientZkGroupCipher
import org.signal.libsignal.zkgroup.groups.GroupSecretParams
import org.signal.libsignal.zkgroup.groups.UuidCiphertext
import org.signal.libsignal.zkgroup.groupsend.GroupSendEndorsement
import org.signal.libsignal.zkgroup.groupsend.GroupSendEndorsementsResponse
import org.signal.libsignal.zkgroup.groupsend.GroupSendFullToken
import org.signal.storageservice.storage.protos.groups.Group

/** The server's word, good for a day or two, that we are in a group with each of its members. */
internal class Endorsements(val until: Long, private val each: Map<ServiceId, GroupSendEndorsement>) {
    operator fun contains(id: ServiceId) = id in each

    /** What lets us write to all of [to] at once; null when the word for one of them is missing. */
    fun token(to: List<ServiceId>, secret: GroupSecretParams): GroupSendFullToken? {
        val all = to.map { each[it] ?: return null }
        return GroupSendEndorsement.combine(all).toFullToken(secret, Instant.ofEpochMilli(until))
    }

    /** One after another: the name in 17 bytes, the length of the word, and the word. */
    fun write(): ByteArray = Buffer().apply {
        for ((id, word) in each) write(id.toServiceIdFixedWidthBinary()).writeShort(word.serialize().size).write(word.serialize())
    }.readByteArray()

    companion object {
        fun read(bytes: ByteArray, until: Long): Endorsements {
            val from = Buffer().write(bytes)
            val each = HashMap<ServiceId, GroupSendEndorsement>()
            while (!from.exhausted()) {
                val id = ServiceId.parseFromFixedWidthBinary(from.readByteArray(17))
                each[id] = GroupSendEndorsement(from.readByteArray(from.readShort().toLong()))
            }
            return Endorsements(until, each)
        }

        /** Checks what the server sent along with a group. Null when it is not good for anything. */
        fun of(response: ByteArray, group: Group, me: ServiceId.Aci, secret: GroupSecretParams, parameters: ServerPublicParams, now: Long): Endorsements? = try {
            val cipher = ClientZkGroupCipher(secret)
            val members = group.members.map { UuidCiphertext(it.userId.toByteArray()) }
            val answer = GroupSendEndorsementsResponse(response)
            val words = answer.receive(members, cipher.encrypt(me), Instant.ofEpochMilli(now), parameters).endorsements
            val each = members.zip(words).associate { (id, word) -> cipher.decrypt(id) to word }.filterKeys { it != me }
            Endorsements(answer.expiration.toEpochMilli(), each)
        } catch (_: InvalidInputException) {
            null
        } catch (_: VerificationFailedException) {
            null
        }
    }
}
