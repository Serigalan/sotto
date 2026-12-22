// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.Bytes
import com.serigalan.sotto.core.Clock
import com.serigalan.sotto.core.ProfileEditing
import com.serigalan.sotto.core.ProfileResult
import com.serigalan.sotto.core.changedProfile
import com.serigalan.sotto.core.changedUsername
import com.serigalan.sotto.core.get
import com.serigalan.sotto.store.Store
import org.signal.libsignal.net.Profile
import org.signal.libsignal.usernames.BaseUsernameException
import org.signal.libsignal.usernames.Username
import org.signal.libsignal.zkgroup.profiles.ProfileKey

/** Changes what others see of us. What this app does not show, such as a picture, stays as it is. */
internal class ProfileEditor(private val service: Service, private val store: Store, private val clock: Clock, private val worked: () -> Unit) : ProfileEditing {

    override suspend fun rename(given: String, family: String) = change { it.copy(givenName = given, familyName = family) }

    override suspend fun describe(about: String) = change { it.copy(about = about, aboutEmoji = if (about.isEmpty()) "" else it.aboutEmoji) }

    private suspend fun change(edit: (Profile) -> Profile): ProfileResult {
        val key = store.read { this[Account.PROFILE_KEY] } ?: return ProfileResult.FAILED
        val new = service.changeProfile(ProfileKey(key.array), edit).or { return failed(it) }
        store.write { changedProfile(clock.now(), new.givenName, new.familyName, new.about) }
        worked()
        return ProfileResult.DONE
    }

    private fun failed(reply: Reply<kotlin.Nothing>) = if (reply is Reply.Later) ProfileResult.OFFLINE else ProfileResult.FAILED

    override suspend fun setUsername(name: String, number: String): ProfileResult {
        val wanted = try {
            if (number.isEmpty()) Username.candidatesFrom(name, SHORTEST, LONGEST) else listOf(Username.fromParts(name, number, SHORTEST, LONGEST))
        } catch (_: BaseUsernameException) {
            return ProfileResult.WRONG
        }
        val free = when (val reply = service.reserveUsername(wanted)) {
            is Reply.Ok -> reply.value
            is Reply.Later -> return ProfileResult.OFFLINE
            is Reply.No -> return if (reply.status == TAKEN) ProfileResult.TAKEN else ProfileResult.FAILED
        }
        val link = free.generateLink()
        val handle = when (val reply = service.takeUsername(free, link.encryptedUsername)) {
            is Reply.Ok -> reply.value
            is Reply.Later -> return ProfileResult.OFFLINE
            is Reply.No -> return if (reply.status == TAKEN) ProfileResult.TAKEN else ProfileResult.FAILED
        }
        store.write { changedUsername(clock.now(), free.username, Bytes(UsernameLinks.write(link.entropy, handle))) }
        worked()
        return ProfileResult.DONE
    }

    override suspend fun dropUsername(): ProfileResult {
        service.dropUsername().or { return failed(it) }
        store.write { changedUsername(clock.now(), null, null) }
        worked()
        return ProfileResult.DONE
    }

    companion object {
        const val TAKEN = 409
        private const val SHORTEST = 3
        private const val LONGEST = 32
    }
}
