// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.Bytes
import com.serigalan.sotto.core.Clock
import com.serigalan.sotto.core.Key
import com.serigalan.sotto.core.MAIN_DEVICE
import com.serigalan.sotto.core.MainResult
import com.serigalan.sotto.core.Work
import com.serigalan.sotto.core.changedUsername
import com.serigalan.sotto.core.get
import com.serigalan.sotto.core.isMain
import com.serigalan.sotto.core.set
import com.serigalan.sotto.core.todo
import com.serigalan.sotto.store.Store
import java.io.IOException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.signal.libsignal.internal.await
import org.signal.libsignal.messagebackup.AccountEntropyPool
import org.signal.libsignal.net.Network
import org.signal.libsignal.net.Profile
import org.signal.libsignal.net.RegisterAccountResponse
import org.signal.libsignal.net.RegistrationException
import org.signal.libsignal.net.RegistrationLockException
import org.signal.libsignal.net.RegistrationOneTimePasswordRequiredException
import org.signal.libsignal.net.RegistrationRecoveryFailedException
import org.signal.libsignal.net.RegistrationService
import org.signal.libsignal.net.RetryLaterException
import org.signal.libsignal.net.SvrKey
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.SignedPublicPreKey
import org.signal.libsignal.protocol.ServiceId
import org.signal.libsignal.usernames.BaseUsernameException
import org.signal.libsignal.usernames.Username
import org.signal.libsignal.zkgroup.profiles.ProfileKey
import org.whispersystems.signalservice.internal.storage.protos.AccountRecord

/** How Signal answered to an account that was registered anew. */
internal sealed interface Registered {
    class Done(val pni: String?, val number: String?, val salt: ByteArray?) : Registered

    /** Registering needs what opens the lock of the account. */
    data object Locked : Registered
    data object NeedsCode : Registered

    /** What was to prove whose account it is did not. */
    data object Refused : Registered
    data class Later(val millis: Long? = null) : Registered
    data class No(val why: String) : Registered
}

/** What is said along with it. [recovery] stands in for a code that is sent to the phone number. */
internal class Claim(val recovery: ByteArray, val lock: String?, val access: ByteArray, val discoverable: Boolean, val code: Int?)

/** Registers an account on its first device. */
internal fun interface Registrar {
    suspend fun register(new: NewDevice, claim: Claim): Registered
}

internal class LibsignalRegistrar(private val network: () -> Network) : Registrar {
    override suspend fun register(new: NewDevice, claim: Claim): Registered = try {
        done(ask(new, claim))
    } catch (_: RegistrationLockException) {
        Registered.Locked
    } catch (_: RegistrationOneTimePasswordRequiredException) {
        Registered.NeedsCode
    } catch (_: RegistrationRecoveryFailedException) {
        Registered.Refused
    } catch (e: RegistrationException) {
        Registered.No(e.javaClass.simpleName)
    } catch (e: RetryLaterException) {
        Registered.Later(e.duration.toMillis())
    } catch (_: IOException) {
        Registered.Later()
    }

    private suspend fun ask(new: NewDevice, claim: Claim): RegisterAccountResponse {
        val abilities = Capabilities.OURS.filterValues { it }.keys
        val attributes = RegistrationService.AccountAttributes(claim.recovery, new.registration, new.pniRegistration, claim.lock, claim.access, false, abilities, claim.discoverable)
        val signed = new.signed.run { SignedPublicPreKey(id, keyPair.publicKey, signature) }
        val last = new.lastResort.run { SignedPublicPreKey(id, keyPair.publicKey, signature) }
        val pniKeys = new.pniKeys
        val number = new.number
        // There is no push service here: without a token for one the server knows that messages are fetched.
        return if (pniKeys == null || number == null) RegistrationService.reregisterAccountWithoutNumber(
            network(), ServiceId.Aci.parseFromString(new.aci), new.password, true, claim.code, attributes, null, new.aciKeys.publicKey.publicKey, signed, last,
        ).await() else RegistrationService.reregisterAccount(
            network(), number, new.password, true, attributes, null, new.aciKeys.publicKey.publicKey, pniKeys.publicKey.publicKey, signed,
            new.pniSigned!!.run { SignedPublicPreKey(id, keyPair.publicKey, signature) }, last, new.pniLastResort!!.run { SignedPublicPreKey(id, keyPair.publicKey, signature) },
        ).await()
    }

    private fun done(answer: RegisterAccountResponse) =
        Registered.Done(answer.pni?.toServiceIdString()?.removePrefix("PNI:"), answer.number?.ifEmpty { null }, answer.authCredentialSalt?.takeIf { it.isNotEmpty() })
}

/**
 * Makes this phone the main device of its account. Signal lets whoever has the recovery key register the account anew,
 * without a code by text message. The keys of the account stay as they are, so nobody's safety numbers change.
 */
internal class MainDevice(
    private val service: Service, private val registrar: Registrar, private val store: Store, private val clock: Clock,
    /** Does something while the old device is not connected: Signal is about to throw it out. */
    private val away: suspend (suspend () -> MainResult) -> MainResult,
    /** Something was put on the list of the core. */
    private val worked: () -> Unit,
) {
    private class Own(val pool: String?, val new: NewDevice, val profileKey: ByteArray, val discoverable: Boolean)

    private suspend fun own(): Own = store.read {
        val aci = this[Account.ACI]!!
        val pni = this[Account.PNI]
        val number = this[Account.NUMBER]
        val aciKeys = IdentityKeyPair(this[Account.ACI_KEYS]!!.array)
        val pniKeys = this[Account.PNI_KEYS]?.let { IdentityKeyPair(it.array) }
        val new = this[UNDER_WAY]?.let { NewDevice.of(it, aci, pni, number, aciKeys, pniKeys) } ?: NewDevice.make(aci, pni, number, aciKeys, pniKeys, clock.now())
        val record = this[AccountStorage.RECORD]?.let { AccountRecord.ADAPTER.decode(it.array) }
        Own(this[Account.POOL]?.takeIf(AccountEntropyPool::isValid), new, this[Account.PROFILE_KEY]!!.array, record?.unlistedPhoneNumber != true)
    }

    /** Whether it was tried and nobody knows how it ended. */
    suspend fun isUnderWay(): Boolean = store.read { this[UNDER_WAY] != null }

    suspend fun become(code: Int?): MainResult {
        if (store.read { isMain }) return MainResult.DONE
        // Signal forgets the profile together with the devices. It is kept here before that, and told once more later on.
        if (!isUnderWay()) when (val profile = service.wholeProfile(ProfileKey(own().profileKey))) {
            is Reply.Ok -> profile.value?.let { store.write { this@write[FORGOTTEN] = Kept.of(it) } }
            is Reply.Later -> return MainResult.OFFLINE
            is Reply.No -> Unit
        }
        return away { register(code) }
    }

    /** Registers. If the answer got lost the last time, it is asked with the same keys again. */
    suspend fun register(code: Int?): MainResult {
        val own = own()
        val pool = own.pool ?: return MainResult.NO_KEY
        val key = SvrKey(AccountEntropyPool.deriveSvrKey(pool))
        store.write { this[UNDER_WAY] = own.new.toJson() }
        var lock: String? = null
        var tries = 0
        while (true) {
            val claim = Claim(key.deriveRegistrationRecoveryPassword(), lock, ProfileKey(own.profileKey).deriveAccessKey(), own.discoverable, code)
            val result = when (val answer = registrar.register(own.new, claim)) {
                is Registered.Done -> {
                    store.write {
                        val now = clock.now()
                        startOver(own.new, MAIN_DEVICE.toInt(), now)
                        if (own.new.pniKeys != null) answer.pni?.let { this[Account.PNI] = it }
                        answer.number?.let { this[Account.NUMBER] = it }
                        answer.salt?.let { this[Account.SALT] = Bytes(it) }
                        this[UNDER_WAY] = null
                        todo(Work.ReadStorage, now, once = true)
                        todo(Work.TellProfile, now, once = true)
                    }
                    worked()
                    return MainResult.DONE
                }
                // Whoever has a lock keeps it: the same key that proves whose account it is opens it as well.
                Registered.Locked -> if (lock == null) {
                    lock = key.deriveRegistrationLock().joinToString("") { "%02x".format(it) }
                    continue
                } else MainResult.LOCKED
                Registered.NeedsCode -> if (code == null) MainResult.NEEDS_CODE else MainResult.WRONG_CODE
                Registered.Refused -> MainResult.REFUSED
                is Registered.Later -> if (answer.millis != null) MainResult.TOO_OFTEN else if (++tries < TRIES) continue else return MainResult.OFFLINE
                is Registered.No -> MainResult.FAILED
            }
            // Signal said no, so nothing is under way any more.
            store.write { this[UNDER_WAY] = null }
            return result
        }
    }

    /** What Signal is told once more of a profile. */
    @Serializable
    private class Kept(
        val given: String, val family: String, val about: String, val emoji: String, val picture: String? = null, val showsNumber: Boolean? = null, val payments: ByteArray? = null, val badges: List<String> = emptyList(),
    ) {
        companion object {
            fun of(it: Profile): String = Json.encodeToString(serializer(), Kept(it.givenName, it.familyName, it.about, it.aboutEmoji, it.avatar, it.phoneNumberSharing, it.paymentAddress, it.badgeIds))
        }
    }

    /** Tells Signal the profile and the username again after it forgot them. */
    suspend fun tellProfile(): Reply<Unit> {
        val kept = store.read { this[FORGOTTEN] }?.let { Json.decodeFromString(Kept.serializer(), it) }
        if (kept != null) {
            val key = ProfileKey(store.read { this[Account.PROFILE_KEY]!!.array })
            val told = service.changeProfile(key) { Profile(kept.given, kept.family, kept.about, kept.emoji, kept.picture, kept.showsNumber, kept.payments, kept.badges) }
            if (told is Reply.Later) return told
            store.write { this[FORGOTTEN] = null }
        }
        val (name, link) = store.read { this[Account.USERNAME] to this[Account.USERNAME_LINK] }
        if (name.isNullOrEmpty()) return Reply.Ok(Unit)
        return try {
            val username = Username(name)
            // The link to it is to go on working for whoever has it. So it is simply taken again: whoever asks for it
            // to be kept first, as one does with a new name, gets a new link.
            val new = username.generateLink(link?.array?.takeIf { it.size == StorageRecords.LINK }?.copyOf(32))
            var taken = service.takeUsername(username, new.encryptedUsername)
            if (taken is Reply.No) {
                service.reserveUsername(listOf(username)).or { return it }
                taken = service.takeUsername(username, new.encryptedUsername)
            }
            val handle = taken.or { return it }
            val now = Bytes(UsernameLinks.write(new.entropy, handle))
            if (now != link) store.write { changedUsername(clock.now(), name, now) }
            Reply.Ok(Unit)
        } catch (_: BaseUsernameException) {
            Reply.No(0, "no username")
        }
    }

    /**
     * Leaves with Signal, now and then, what the account can be registered with once more: it does not keep it for good.
     * To be called often, by the main device and by others.
     */
    suspend fun keepRecoverable(): Reply<Unit> {
        val pool = store.read { if (isMain && (this[RECOVERABLE_AT] ?: 0) < clock.now() - SELDOM) this[Account.POOL]?.takeIf(AccountEntropyPool::isValid) else null } ?: return Reply.Ok(Unit)
        val reply = service.leaveRecovery(SvrKey(AccountEntropyPool.deriveSvrKey(pool)))
        if (reply is Reply.Ok) store.write { this[RECOVERABLE_AT] = clock.now() }
        return reply
    }

    private companion object {
        val RECOVERABLE_AT = Key.number("signal.main.recoverable")
        const val SELDOM = 14 * 24 * 3_600_000L

        /** The device that is being registered, until the server has answered. */
        val UNDER_WAY = Key.text("signal.main.under.way")
        val FORGOTTEN = Key.text("signal.main.profile")
        const val TRIES = 3
    }
}
