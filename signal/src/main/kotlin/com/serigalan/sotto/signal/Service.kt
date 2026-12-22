// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.How
import java.util.UUID
import org.signal.libsignal.metadata.certificate.SenderCertificate
import org.signal.libsignal.net.Profile
import org.signal.libsignal.net.SvrKey
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.ServiceId
import org.signal.libsignal.protocol.message.CiphertextMessage
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.PreKeyBundle
import org.signal.libsignal.protocol.state.PreKeyRecord
import org.signal.libsignal.protocol.state.SignedPreKeyRecord
import org.signal.libsignal.usernames.Username
import org.signal.libsignal.zkgroup.groupsend.GroupSendFullToken
import org.signal.libsignal.zkgroup.ServerPublicParams
import org.signal.libsignal.zkgroup.profiles.ExpiringProfileKeyCredential
import org.signal.libsignal.zkgroup.profiles.ProfileKey

/** How a request to Signal went. */
internal sealed interface Reply<out T> {
    data class Ok<T>(val value: T) : Reply<T>

    /** No connection, or Signal asks to wait [millis]. */
    data class Later(val millis: Long? = null) : Reply<kotlin.Nothing>

    /** Refused for good; [status] is the server's number for it, 0 if there is none. */
    data class No(val status: Int, val why: String = "") : Reply<kotlin.Nothing>
}

internal inline fun <T, R> Reply<T>.map(change: (T) -> R): Reply<R> = when (this) {
    is Reply.Ok -> Reply.Ok(change(value))
    is Reply.Later -> this
    is Reply.No -> this
}

/** The value; whoever cannot go on without it leaves with why there is none. */
internal inline fun <T> Reply<T>.or(leave: (Reply<kotlin.Nothing>) -> kotlin.Nothing): T = when (this) {
    is Reply.Ok -> value
    is Reply.Later -> leave(this)
    is Reply.No -> leave(this)
}

internal fun <T> Reply<T>.orNull(): T? = (this as? Reply.Ok)?.value

/** How handing over a message went. Only [Ok] means that anybody got it. */
internal sealed interface Handed {
    data object Ok : Handed

    /** The devices of these people are not the ones it was encrypted for. */
    data class Devices(val changes: List<Change>) : Handed {
        class Change(val id: ServiceId, val missing: List<Int>, val extra: List<Int>, val stale: List<Int>)
    }

    /** We may not write to them without saying who we are. */
    data object NoAccess : Handed
    data object Gone : Handed
    data class Later(val millis: Long? = null) : Handed
    data class No(val why: String) : Handed
}

/** What allows to reach someone without telling Signal who we are. */
internal sealed interface Access {
    /** From their profile key. */
    class Key(val bytes: ByteArray) : Access

    /** Being in a group with them. */
    class Group(val token: GroupSendFullToken) : Access
}

/** The keys someone's devices left on the server. */
internal class Bundles(val identity: IdentityKey, val devices: List<PreKeyBundle>)

internal class KeyCounts(val plain: Int, val quantum: Int)

/** Where Signal takes a file: under which name on which server, and what has to be said along with it. */
internal class UploadPlace(val cdn: Int, val key: String, val url: String, val headers: Map<String, String>)

/** A profile, already decrypted. */
internal class Told(val given: String, val family: String, val about: String, val identity: IdentityKey) {
    val name: String get() = listOf(given, family).filter { it.isNotBlank() }.joinToString(" ")
}

/** A device of the account, as the server knows it; only the account can read the [name]. */
internal class Known(val id: Int, val name: ByteArray?, val seenAt: Long)

/** What the server answered to a request it has no better name for. */
internal class Raw(val status: Int, val body: ByteArray, val headers: Map<String, String>) {
    val text: String get() = body.decodeToString()
}

/** What Sotto asks of Signal's chat server. Behind it is libsignal, or a server made up for a test. */
internal interface Service {
    suspend fun bundles(of: ServiceId, device: Int?, access: Access?): Reply<Bundles>
    suspend fun sealed(to: ServiceId, sentAt: Long, messages: List<ForDevice<ByteArray>>, access: Access, how: How): Handed
    suspend fun openly(to: ServiceId, sentAt: Long, messages: List<ForDevice<CiphertextMessage>>, how: How): Handed
    suspend fun toOwnDevices(sentAt: Long, messages: List<ForDevice<CiphertextMessage>>): Handed

    /** To many at once; answers who is no longer on Signal. */
    suspend fun toMany(message: ByteArray, sentAt: Long, token: GroupSendFullToken, how: How): Pair<Handed, List<ServiceId>>
    suspend fun certificate(): Reply<SenderCertificate>
    suspend fun keyCounts(kind: ServiceId.Kind): Reply<KeyCounts>
    suspend fun leaveKeys(kind: ServiceId.Kind, plain: List<PreKeyRecord>, quantum: List<KyberPreKeyRecord>): Reply<Unit>
    /** Leaves what proves later on, together with the phone number, whose account it is. */
    suspend fun leaveRecovery(key: SvrKey): Reply<Unit>
    suspend fun leaveLastingKeys(kind: ServiceId.Kind, signed: SignedPreKeyRecord, lastResort: KyberPreKeyRecord): Reply<Unit>

    /** The numbers of the account's other devices. */
    suspend fun ownDevices(): Reply<List<Int>>

    /** All devices of the account, this one included. */
    suspend fun devices(): Reply<List<Known>>

    /** What someone tells about themselves, readable with their profile key. */
    suspend fun profile(of: ServiceId.Aci, key: ProfileKey, access: Access?): Reply<Told>

    /** The server's word that someone has a certain profile, to be shown to groups. */
    suspend fun credential(of: ServiceId.Aci, key: ProfileKey, parameters: ServerPublicParams): Reply<ExpiringProfileKeyCredential>

    /**
     * The account behind a phone number, or only what Signal keeps for the number itself, or nothing at all. The account
     * is told if it is among the [known].
     */
    suspend fun byNumber(number: String, known: Map<ServiceId.Aci, ProfileKey>): Reply<Pair<ServiceId.Aci?, ServiceId.Pni?>>
    suspend fun byUsername(name: Username): Reply<ServiceId.Aci?>
    suspend fun byUsernameLink(handle: UUID, entropy: ByteArray): Reply<Username?>

    /** Our own profile with all that is in it, or null if there is none. */
    suspend fun wholeProfile(key: ProfileKey): Reply<Profile?>

    /** Changes our own profile, and tells how it is now. */
    suspend fun changeProfile(key: ProfileKey, edit: (Profile) -> Profile): Reply<Profile>

    /** Keeps the first of [names] that is free for us; 409 if none is. */
    suspend fun reserveUsername(names: List<Username>): Reply<Username>

    /** Takes a username that was kept for us. [link] is the name, encrypted for those who have the link to it. */
    suspend fun takeUsername(name: Username, link: ByteArray): Reply<UUID>
    suspend fun dropUsername(): Reply<Unit>

    /** Where a file of [size] bytes may be uploaded to. */
    suspend fun uploadPlace(size: Long): Reply<UploadPlace>

    /** Any request to the chat server, as the account or, not [asOurselves], as nobody in particular. */
    suspend fun ask(method: String, path: String, json: String? = null, asOurselves: Boolean = true, headers: Map<String, String> = emptyMap(), timeout: Int = 30_000): Reply<Raw>
}
