// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Clock
import com.serigalan.sotto.core.Work
import com.serigalan.sotto.core.todo
import com.serigalan.sotto.model.Owner
import com.serigalan.sotto.store.Store
import org.signal.libsignal.protocol.ServiceId
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.zkgroup.profiles.ProfileKey

/** Names of people, as they give them themselves. */
internal class Profiles(private val service: Service, private val store: Store, private val clock: Clock) {

    suspend fun read(person: Long): Reply<Unit> {
        val row = store.read { personQueries.byId(person).executeAsOneOrNull() } ?: return Reply.Ok(Unit)
        val aci = row.aci ?: return Reply.Ok(Unit)
        val key = ProfileKey(row.profile_key ?: return Reply.Ok(Unit))
        return when (val reply = service.profile(ServiceId.Aci.parseFromString(aci), key, Access.Key(key.deriveAccessKey()))) {
            is Reply.Ok -> {
                store.write {
                    personQueries.setProfile(reply.value.name, reply.value.about.ifEmpty { null }, clock.now(), person)
                    // A profile also tells the key of its owner, so a changed one is noticed before the next message.
                    Keyring(this, Owner.ACI, clock.now()).saveIdentity(SignalProtocolAddress(aci, 1), reply.value.identity)
                }
                Reply.Ok(Unit)
            }
            is Reply.Later -> reply
            is Reply.No -> {
                store.write { personQueries.setRead(clock.now(), person) }
                reply
            }
        }
    }

    /** Puts everyone on the list whose profile was not read for a while. */
    suspend fun refresh() = store.write {
        for (person in personQueries.withOldProfile(clock.now() - OLD, AT_ONCE).executeAsList()) todo(Work.ReadProfile(person), clock.now(), once = true)
    }

    private companion object {
        const val OLD = 14 * 24 * 3_600_000L
        const val AT_ONCE = 500L
    }
}
