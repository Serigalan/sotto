// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.Bytes
import com.serigalan.sotto.core.CallLine
import com.serigalan.sotto.core.CallSignals
import com.serigalan.sotto.core.How
import com.serigalan.sotto.core.HttpAnswer
import com.serigalan.sotto.core.Relay
import com.serigalan.sotto.core.Vouched
import com.serigalan.sotto.core.get
import com.serigalan.sotto.model.Owner
import com.serigalan.sotto.store.Store
import java.io.IOException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Headers
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.ServiceId
import org.signal.libsignal.zkgroup.calllinks.CallLinkSecretParams
import org.signal.libsignal.zkgroup.groups.ClientZkGroupCipher

/** What calls need of Signal's servers: relays, proofs, and the server where the voices of a group meet. */
internal class CallPost(private val service: Service, private val http: Http, private val groups: GroupServer, private val store: Store, private val post: PostOffice) : CallLine {

    @Serializable
    private class Relays(val relays: List<One> = emptyList()) {
        @Serializable
        class One(val username: String = "", val password: String = "", val urls: List<String?>? = null, val urlsWithIps: List<String?>? = null, val hostname: String? = null)
    }

    override suspend fun relays(): List<Relay>? {
        val json = service.ask("GET", "/v2/calling/relays").or { return null }.text
        return JSON.decodeFromString(Relays.serializer(), json).relays.flatMap { one ->
            // Those with addresses need no lookup, but the name to check the server by.
            listOf(Relay(one.username, one.password, one.urlsWithIps.orEmpty().filterNotNull(), one.hostname), Relay(one.username, one.password, one.urls.orEmpty().filterNotNull(), null))
        }.filter { it.urls.isNotEmpty() }
    }

    override suspend fun proof(group: String): Bytes? = groups.secretOf(group)?.let { groups.token(it).orNull() }?.let { Bytes(it.encodeToByteArray()) }

    override suspend fun members(group: String): List<Pair<String, Bytes>> {
        val cipher = ClientZkGroupCipher(groups.secretOf(group) ?: return emptyList())
        val people = store.read { grpQueries.members(group).executeAsList().filter { it.role.isIn }.mapNotNull { it.aci } }
        return people.map { it to Bytes(cipher.encrypt(ServiceId.Aci.parseFromString(it)).serialize()) }
    }

    override suspend fun keys(aci: String): Pair<Bytes, Bytes>? = store.read {
        val theirs = keysQueries.identityOf(Owner.ACI, aci).executeAsOneOrNull()?.key ?: return@read null
        Bytes(theirs.copyOfRange(1, theirs.size)) to Bytes(IdentityKeyPair(this[Account.ACI_KEYS]!!.array).publicKey.publicKey.publicKeyBytes)
    }

    override suspend fun linkPass(key: Bytes): Bytes? = groups.linkPass(CallLinkSecretParams.deriveFromRootKey(key.array))?.let(::Bytes)

    override suspend fun linkTicket(room: Bytes, key: Bytes): Pair<Bytes, Bytes>? {
        val secret = CallLinkSecretParams.deriveFromRootKey(key.array)
        return groups.linkTicket(room.array, secret)?.let { Bytes(it) to Bytes(secret.publicParams.serialize()) }
    }

    override suspend fun tell(key: Bytes, to: Vouched, content: CallSignals, sentAt: Long, how: How) = coroutineScope {
        val secret = CallLinkSecretParams.deriveFromRootKey(key.array)
        for ((aci, word) in to.people) launch { post.toPerson(aci, content, sentAt, how, LinkTokens.of(word, secret, to.until)?.let(Access::Group)) }
    }

    override val endorser: Bytes by lazy { Bytes(groups.parameters.endorsementPublicKey) }

    override suspend fun ask(method: String, url: String, headers: List<Pair<String, String>>, body: ByteArray?): HttpAnswer? {
        // Without one, OkHttp would refuse a request that is to change something.
        val content = body?.toRequestBody() ?: if (method == "PUT" || method == "POST") ByteArray(0).toRequestBody() else null
        val request = Request.Builder().url(url).method(method, content).headers(Headers.Builder().apply { for ((name, value) in headers) add(name, value) }.build()).build()
        return try {
            http.call(request).use { HttpAnswer(it.code, it.body.bytes()) }
        } catch (_: IOException) {
            null
        }
    }

    private companion object {
        val JSON = Json { ignoreUnknownKeys = true }
    }
}
