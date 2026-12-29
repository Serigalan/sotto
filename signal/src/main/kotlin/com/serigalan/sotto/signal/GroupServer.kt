// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.Clock
import com.serigalan.sotto.core.Told
import com.serigalan.sotto.core.adopt
import com.serigalan.sotto.core.get
import com.serigalan.sotto.model.Standing
import com.serigalan.sotto.store.Store
import java.io.IOException
import java.time.Instant
import java.util.Base64
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.signal.libsignal.protocol.ServiceId
import org.signal.libsignal.zkgroup.GenericServerPublicParams
import org.signal.libsignal.zkgroup.InvalidInputException
import org.signal.libsignal.zkgroup.ServerPublicParams
import org.signal.libsignal.zkgroup.VerificationFailedException
import org.signal.libsignal.zkgroup.auth.AuthCredentialWithPni
import org.signal.libsignal.zkgroup.auth.AuthCredentialWithPniResponse
import org.signal.libsignal.zkgroup.auth.ClientZkAuthOperations
import org.signal.libsignal.zkgroup.calllinks.CallLinkAuthCredential
import org.signal.libsignal.zkgroup.calllinks.CallLinkAuthCredentialResponse
import org.signal.libsignal.zkgroup.calllinks.CallLinkSecretParams
import org.signal.libsignal.zkgroup.calllinks.CreateCallLinkCredentialRequestContext
import org.signal.libsignal.zkgroup.calllinks.CreateCallLinkCredentialResponse
import org.signal.libsignal.zkgroup.groups.GroupMasterKey
import org.signal.libsignal.zkgroup.groups.GroupSecretParams
import org.signal.storageservice.storage.protos.groups.ExternalGroupCredential
import org.signal.storageservice.storage.protos.groups.Group
import org.signal.storageservice.storage.protos.groups.GroupChange
import org.signal.storageservice.storage.protos.groups.GroupChangeResponse
import org.signal.storageservice.storage.protos.groups.GroupJoinInfo
import org.signal.storageservice.storage.protos.groups.GroupResponse

/**
 * Groups as Signal keeps them: encrypted with a key only the members have, so that the server learns neither the
 * name of a group nor who is in it. We prove that we belong to it without saying who we are.
 */
internal class GroupServer(
    private val service: Service, private val http: Http, private val store: Store, private val clock: Clock,
    val parameters: ServerPublicParams = Servers.groups, private val base: String = Servers.STORAGE,
    private val generic: GenericServerPublicParams = Servers.generic,
    /** Is told of an event worth a notification: someone brought us into a group. */
    private val arrived: (Long) -> Unit = {},
) {
    private val lock = Mutex()

    // By the day for which they are, in seconds.
    private val passes = HashMap<Long, AuthCredentialWithPni>()
    private val linkPasses = HashMap<Long, CallLinkAuthCredential>()

    @Serializable
    private class Passes(val credentials: List<Pass> = emptyList(), val callLinkAuthCredentials: List<Pass> = emptyList())

    @Serializable
    private class Pass(val redemptionTime: Long, val credential: String)

    suspend fun secretOf(id: String): GroupSecretParams? =
        store.read { grpQueries.byId(id).executeAsOneOrNull()?.master_key }?.let { GroupSecretParams.deriveFromMasterKey(GroupMasterKey(it)) }

    /** Reads a group and notes what is new in its chat; [told] is what a message said of it. */
    suspend fun read(id: String, told: Told? = null): Reply<Unit> {
        if (told != null && isKnown(id, told.revision)) return Reply.Ok(Unit)
        val secret = secretOf(id) ?: return Reply.Ok(Unit)
        val reply = get(secret)
        if (reply is Reply.No && (reply.status == 403 || reply.status == 404)) {
            // Not a member, or the group is gone.
            store.write { grpQueries.setStanding(Standing.GONE, id) }
        }
        val answer = reply.or { return it }
        val group = answer.group ?: return Reply.No(0, "no group")
        val state = GroupReader(secret).read(group)
        val word = answer.group_send_endorsements_response.takeIf { it.size > 0 }?.let { Endorsements.of(it.toByteArray(), group, self(), secret, parameters, clock.now()) }
        val news = store.write {
            grpQueries.setEndorsements(word?.write(), word?.until ?: 0, id)
            adopt(id, state, told, clock.now())
        }
        if (news != null) arrived(news)
        return Reply.Ok(Unit)
    }

    /** Several changes in a row are read with the first of them. */
    private suspend fun isKnown(id: String, revision: Long) =
        store.read { grpQueries.byId(id).executeAsOne().revision >= revision && (chatQueries.byGroup(id).executeAsOneOrNull()?.active_at ?: 0) > 0 }

    private suspend fun self() = ServiceId.Aci.parseFromString(store.read { this[Account.ACI]!! })

    /** The server's word about the members of a group, fetched anew when it is about to run out. */
    suspend fun endorsements(id: String): Endorsements? {
        kept(id)?.let { return it }
        return if (read(id) is Reply.Ok) kept(id) else null
    }

    private suspend fun kept(id: String): Endorsements? = store.read { grpQueries.byId(id).executeAsOneOrNull() }
        ?.takeIf { it.endorsed_until > clock.now() + SOON }?.endorsements?.let { bytes -> Endorsements.read(bytes, store.read { grpQueries.byId(id).executeAsOne().endorsed_until }) }

    suspend fun forgetEndorsements(id: String) = store.write { grpQueries.setEndorsements(null, 0, id) }

    /** The group as it is now. */
    suspend fun get(secret: GroupSecretParams): Reply<GroupResponse> = ask(secret, "/v2/groups/", { this }) { GroupResponse.ADAPTER.decode(it) }

    suspend fun create(secret: GroupSecretParams, group: Group): Reply<Unit> = ask(secret, "/v2/groups/", { put(group.encode().toRequestBody(BINARY)) }) { }

    /** Changes a group; tells the change as the server signed it. Without being a member, [link] is needed for that. */
    suspend fun change(secret: GroupSecretParams, actions: GroupChange.Actions, link: ByteArray? = null): Reply<GroupChange> {
        val path = "/v2/groups/" + if (link != null) "?inviteLinkPassword=${url(link)}" else ""
        val answer = ask(secret, path, { patch(actions.encode().toRequestBody(BINARY)) }) { GroupChangeResponse.ADAPTER.decode(it) }.or { return it }
        return answer.group_change?.let { Reply.Ok(it) } ?: Reply.No(0, "no change")
    }

    /** Shows the server for calls that we belong to a group. */
    suspend fun token(secret: GroupSecretParams): Reply<String> = ask(secret, "/v2/groups/token", { this }) { ExternalGroupCredential.ADAPTER.decode(it).token }

    /** What the server tells whoever only has the link. */
    suspend fun look(secret: GroupSecretParams, link: ByteArray): Reply<GroupJoinInfo> = ask(secret, "/v2/groups/join/${url(link)}", { this }) { GroupJoinInfo.ADAPTER.decode(it) }

    private fun url(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    private suspend fun <T> ask(secret: GroupSecretParams, path: String, how: Request.Builder.() -> Request.Builder, read: (ByteArray) -> T): Reply<T> {
        val login = login(secret).or { return it }
        return try {
            val response = http.call(Request.Builder().url(base + path).header("Authorization", login).how().build())
            val why = response.header("X-Signal-Forbidden-Reason")
            val reply = response.reply { read(it.body.bytes()) }
            if (reply is Reply.No && why != null) reply.copy(why = why) else reply
        } catch (_: IOException) {
            Reply.Later()
        }
    }

    /** Proves membership of the group behind [secret] for one request. */
    private suspend fun login(secret: GroupSecretParams): Reply<String> {
        val pass = pass().or { return it }
        val proof = ClientZkAuthOperations(parameters).createAuthCredentialPresentation(secret, pass)
        val text = hex(secret.publicParams.serialize()) + ":" + hex(proof.serialize())
        return Reply.Ok("Basic " + Base64.getEncoder().encodeToString(text.encodeToByteArray()))
    }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    private fun today() = clock.now() / DAY * DAY / 1000

    /** Shows the server for calls that some account asks about the call behind a link, but not which. */
    suspend fun linkPass(link: CallLinkSecretParams): ByteArray? {
        pass().or { return null }
        val today = today()
        return linkPasses[today]?.present(self(), Instant.ofEpochSecond(today), generic, link)?.serialize()
    }

    @Serializable
    private class Wish(val createCallLinkCredentialRequest: String)

    /** Allows to make the call [room] behind a new link. */
    suspend fun linkTicket(room: ByteArray, link: CallLinkSecretParams): ByteArray? {
        val context = CreateCallLinkCredentialRequestContext.forRoom(room)
        val wish = JSON.encodeToString(Wish.serializer(), Wish(Base64.getEncoder().encodeToString(context.request.serialize())))
        val json = service.ask("POST", "/v1/call-link/create-auth", wish).or { return null }.text
        return try {
            val response = CreateCallLinkCredentialResponse(Base64.getDecoder().decode(JSON.decodeFromString(Pass.serializer(), json).credential))
            context.receiveResponse(response, self(), Instant.ofEpochMilli(clock.now()), generic).present(room, self(), generic, link).serialize()
        } catch (_: VerificationFailedException) {
            null
        } catch (_: InvalidInputException) {
            null
        }
    }

    /** The pass of today. Signal hands them out for a week. */
    private suspend fun pass(): Reply<AuthCredentialWithPni> = lock.withLock {
        val today = today()
        passes[today]?.let { return Reply.Ok(it) }
        val path = "/v1/certificate/auth/group?redemptionStartSeconds=$today&redemptionEndSeconds=${today + 7 * DAY / 1000}&v101=true"
        val json = service.ask("GET", path).or { return it }.text
        class Who(val aci: String, val pni: String?, val salt: ByteArray?)

        val who = store.read { Who(this[Account.ACI]!!, this[Account.PNI], this[Account.SALT]?.array) }
        val aci = ServiceId.Aci.parseFromString(who.aci)
        val operations = ClientZkAuthOperations(parameters)
        try {
            val all = JSON.decodeFromString(Passes.serializer(), json)
            for (pass in all.callLinkAuthCredentials) {
                linkPasses[pass.redemptionTime] = CallLinkAuthCredentialResponse(Base64.getDecoder().decode(pass.credential)).receive(aci, Instant.ofEpochSecond(pass.redemptionTime), generic)
            }
            for (pass in all.credentials) {
                val response = AuthCredentialWithPniResponse(Base64.getDecoder().decode(pass.credential))
                passes[pass.redemptionTime] =
                    if (who.pni != null) operations.receiveAuthCredentialWithPniAsServiceId(aci, ServiceId.Pni.parseFromString("PNI:${who.pni}"), pass.redemptionTime, response)
                    else operations.receiveAuthCredentialWithoutPni(aci, who.salt ?: ByteArray(16), pass.redemptionTime, response)
            }
        } catch (_: VerificationFailedException) {
            return Reply.No(0, "bad pass")
        } catch (_: InvalidInputException) {
            return Reply.No(0, "bad pass")
        }
        passes[today]?.let { Reply.Ok(it) } ?: Reply.No(0, "no pass for today")
    }

    private companion object {
        const val DAY = 24 * 3_600_000L

        /** A word that runs out while a message is on its way is of no use. */
        const val SOON = 2 * 3_600_000L
        val JSON = Json { ignoreUnknownKeys = true }
        val BINARY = "application/x-protobuf".toMediaType()
    }
}
