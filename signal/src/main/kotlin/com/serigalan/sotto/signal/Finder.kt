// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.FindResult
import com.serigalan.sotto.core.FindResult.Not
import com.serigalan.sotto.core.Finding
import com.serigalan.sotto.core.PNI
import com.serigalan.sotto.core.Wanted
import com.serigalan.sotto.core.person
import com.serigalan.sotto.store.Store
import java.nio.ByteBuffer
import java.util.Base64
import java.util.UUID
import org.signal.libsignal.protocol.ServiceId
import org.signal.libsignal.usernames.BaseUsernameException
import org.signal.libsignal.usernames.Username
import org.signal.libsignal.zkgroup.profiles.ProfileKey

/** Finds people by phone number or username. */
internal class Finder(private val service: Service, private val store: Store) : Finding {

    override suspend fun find(wanted: Wanted): FindResult = when (wanted) {
        is Wanted.Number -> byNumber(wanted.number)
        is Wanted.Username -> try {
            byName(Username(wanted.name))
        } catch (_: BaseUsernameException) {
            Not.WRONG
        }
        is Wanted.Link -> byLink(wanted.code)
    }

    private fun failed(reply: Reply<kotlin.Nothing>): FindResult = when {
        reply is Reply.Later -> if (reply.millis != null) Not.TOO_OFTEN else Not.OFFLINE
        reply is Reply.No && reply.status == 404 -> Not.NOBODY
        else -> Not.OFFLINE
    }

    private suspend fun byNumber(number: String): FindResult {
        // Signal tells the account behind a number only to those who have the profile key of its owner already.
        val known = store.read { personQueries.withProfileKey().executeAsList() }.associate { ServiceId.Aci.parseFromString(it.aci) to ProfileKey(it.profile_key) }
        val (aci, pni) = service.byNumber(number, known).or { return failed(it) }
        if (aci == null && pni == null) return Not.NOBODY
        return FindResult.Found(store.write { person(aci?.toServiceIdString(), pni?.toServiceIdString()?.removePrefix(PNI), number).also { personQueries.setGone(false, 0, it) } })
    }

    private suspend fun byName(name: Username): FindResult {
        val aci = service.byUsername(name).or { return failed(it) } ?: return Not.NOBODY
        return FindResult.Found(store.write { person(aci.toServiceIdString()).also { personQueries.setUsername(name.username, it) } })
    }

    private suspend fun byLink(code: String): FindResult {
        val (entropy, handle) = UsernameLinks.read(code) ?: return Not.WRONG
        val name = service.byUsernameLink(handle, entropy).or { return failed(it) } ?: return Not.NOBODY
        return byName(name)
    }
}

/** What a link to a username holds: 32 bytes that open the name, and 16 under which the server keeps it. */
internal object UsernameLinks {
    fun write(entropy: ByteArray, handle: UUID): ByteArray =
        entropy + ByteBuffer.allocate(16).putLong(handle.mostSignificantBits).putLong(handle.leastSignificantBits).array()

    fun read(code: String): Pair<ByteArray, UUID>? {
        val bytes = try {
            Base64.getUrlDecoder().decode(code)
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (bytes.size != 48) return null
        return bytes.copyOf(32) to ByteBuffer.wrap(bytes, 32, 16).let { UUID(it.long, it.long) }
    }
}
