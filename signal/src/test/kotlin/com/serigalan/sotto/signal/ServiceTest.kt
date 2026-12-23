// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.How
import com.serigalan.sotto.core.Line
import com.serigalan.sotto.core.Power
import com.serigalan.sotto.core.set
import com.serigalan.sotto.store.SottoDb
import com.serigalan.sotto.store.Store
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.signal.libsignal.internal.NativeTesting
import org.signal.libsignal.internal.TokioAsyncContext
import org.signal.libsignal.net.AuthenticatedChatConnection
import org.signal.libsignal.net.ChatConnectionListener
import org.signal.libsignal.net.FakeChatRemote
import org.signal.libsignal.net.Network
import org.signal.libsignal.net.UnauthenticatedChatConnection
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.ServiceId
import org.signal.libsignal.protocol.ecc.ECKeyPair
import org.signal.libsignal.protocol.message.CiphertextMessage
import org.signal.libsignal.protocol.message.DecryptionErrorMessage
import org.signal.libsignal.protocol.message.PlaintextContent
import org.signal.libsignal.protocol.state.PreKeyRecord
import org.signal.libsignal.usernames.Username

/**
 * What Signal's server is really asked, and what becomes of its answers: libsignal as in the app, and behind it the
 * server it brings along for tests. The numbers of the fields are those of Signal's description of its interface.
 */
class ServiceTest {
    private val tokio = TokioAsyncContext()
    private val servers = LinkedBlockingQueue<FakeChatRemote>()
    private val dialer = object : Dialer {
        override suspend fun asOurselves(listener: ChatConnectionListener): AuthenticatedChatConnection =
            AuthenticatedChatConnection.fakeConnect(tokio, listener).let { servers += it.second; it.first }

        override suspend fun asNobody(listener: ChatConnectionListener): UnauthenticatedChatConnection =
            UnauthenticatedChatConnection.fakeConnect(tokio, listener, Network.Environment.STAGING).let { servers += it.second; it.first }

        override fun networkChanged() = Unit
    }
    private val power = object : Power {
        override fun moment() = Unit
        override val inUse = true
        override suspend fun <T> awake(block: suspend () -> T): T = block()
        override suspend fun sleep(millis: Long) = awaitCancellation()
    }
    private val connection = Connection(dialer, power, { 0 }, { _, _ -> }, {})
    private val store = Store(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { SottoDb.Schema.create(it) }, Dispatchers.Default, Dispatchers.Default)
    private val service = LibsignalService(connection, store) { _, _, _ -> error("nobody asks for a number here") }
    private val scope = CoroutineScope(Dispatchers.Default)

    /** The server, seen by the account and by someone who does not say who they are. */
    private lateinit var known: FakeChatRemote
    private lateinit var unknown: FakeChatRemote

    @Before fun connect() = runBlocking {
        store.write { this[Account.ACI] = ME; this[Account.DEVICE] = 2 }
        scope.launch { connection.run() }
        withTimeout(10_000) { connection.line.first { it == Line.ONLINE } }
        known = servers.take()
        connection.nobody()
        unknown = servers.take()
    }

    @After fun hangUp() = scope.cancel()

    /** What [ask] comes to while the server answers what it is asked with one of [answers] after the other. */
    private fun <T> given(server: FakeChatRemote, vararg answers: Pair<String, ByteArray>, ask: suspend () -> T): T = runBlocking {
        coroutineScope {
            val answering = async(Dispatchers.IO) {
                for ((path, answer) in answers) {
                    val (request, id) = tokio.guardedMap { t -> server.guardedMap { NativeTesting.TESTING_FakeChatRemoteEnd_ReceiveIncomingGrpcRequest(t, it) } }.get(10, TimeUnit.SECONDS)!!
                    assertEquals("/org.signal.chat.$path", NativeTesting.TESTING_ChatRequestGetPath(request))
                    server.sendGrpcResponse(id, byteArrayOf(0) + ByteBuffer.allocate(4).putInt(answer.size).array() + answer).get(10, TimeUnit.SECONDS)
                }
            }
            withTimeout(20_000) { ask() }.also { answering.await() }
        }
    }

    /** The same for requests that have no better name than their address. */
    private fun <T> givenPlain(server: FakeChatRemote, status: Int, body: String = "", vararg headers: String, ask: suspend () -> T): Pair<T, String> = runBlocking {
        coroutineScope {
            val answering = async(Dispatchers.IO) {
                val (request, id) = tokio.guardedMap { t -> server.guardedMap { NativeTesting.TESTING_FakeChatRemoteEnd_ReceiveIncomingRequest(t, it) } }.get(10, TimeUnit.SECONDS)!!
                server.sendResponse(id, status, "", arrayOf(*headers), body.encodeToByteArray())
                NativeTesting.run { "${TESTING_ChatRequestGetMethod(request)} ${TESTING_ChatRequestGetPath(request)} ${TESTING_ChatRequestGetBody(request).decodeToString()}" }
            }
            withTimeout(20_000) { ask() } to answering.await()
        }
    }

    private fun number(of: Int): ByteArray = ByteArrayOutputStream().apply {
        var rest = of
        while (rest > 0x7f) {
            write(rest and 0x7f or 0x80)
            rest = rest shr 7
        }
        write(rest)
    }.toByteArray()

    /** A field of a message in the wire format: a number, or something that is made up of others. */
    private fun field(id: Int, value: Int) = number(id shl 3) + number(value)
    private fun field(id: Int, vararg parts: ByteArray) = parts.fold(ByteArray(0)) { all, part -> all + part }.let { number(id shl 3 or 2) + number(it.size) + it }

    private val ben = ServiceId.Aci.parseFromString("00000000-0000-4000-8000-00000000000b")
    private val named = arrayOf(field(1, 1), field(2, ben.toServiceIdBinary()))
    private val plain: List<ForDevice<CiphertextMessage>> =
        listOf(ForDevice(1, 77, PlaintextContent(DecryptionErrorMessage.forOriginalMessage(byteArrayOf(1, 2, 3), CiphertextMessage.SENDERKEY_TYPE, 5, 1))))
    private val sealed = listOf(ForDevice(1, 77, byteArrayOf(9, 9)))
    private val access = Access.Key(ByteArray(16) { 5 })
    private val otherDevices = field(2, field(1, *named), field(2, 2), field(3, 3), field(4, 1))

    private fun assertOtherDevices(handed: Handed) {
        val change = (handed as Handed.Devices).changes.single()
        assertEquals(listOf(ben, listOf(2), listOf(3), listOf(1)), listOf(change.id, change.missing, change.extra, change.stale))
    }

    @Test fun messagesOfTheAccount() {
        val path = "messages.Messages/SendMessage"
        fun send(answer: ByteArray) = given(known, path to answer) { service.openly(ben, 1234, plain, How.NORMAL) }
        assertEquals(Handed.Ok, send(field(1)))
        assertOtherDevices(send(otherDevices))
        assertEquals(Handed.Later(9_000), send(field(3, field(1, "token".encodeToByteArray()), field(2, 1), field(3, 9))))
        assertEquals(Handed.Gone, send(field(4)))
        assertEquals(Handed.Ok, given(known, "messages.Messages/SendSyncMessage" to field(1)) { service.toOwnDevices(1234, plain) })
    }

    @Test fun messagesOfNobodyInParticular() {
        fun send(answer: ByteArray) = given(unknown, "messages.MessagesAnonymous/SendSingleRecipientMessage" to answer) { service.sealed(ben, 1234, sealed, access, How.QUIET) }
        assertEquals(Handed.Ok, send(field(1)))
        assertOtherDevices(send(otherDevices))
        assertEquals(Handed.NoAccess, send(field(3)))
        assertEquals(Handed.Gone, send(field(4)))
    }

    @Test fun keys() {
        val counts = field(1, 5) + field(2, 7) + field(3, 8) + field(4, 9)
        fun counted(kind: ServiceId.Kind) = given(known, "keys.Keys/GetPreKeyCount" to counts) { service.keyCounts(kind) }.orNull()!!.let { it.plain to it.quantum }
        assertEquals(5 to 7, counted(ServiceId.Kind.ACI))
        assertEquals(8 to 9, counted(ServiceId.Kind.PNI))

        val owner = IdentityKeyPair.generate()
        val signed = KeyMaker.signed(3, owner, 1)
        val quantum = KeyMaker.quantum(4, owner, 1)
        val once = PreKeyRecord(5, ECKeyPair.generate())
        val done = ByteArray(0)
        assertEquals(Reply.Ok(Unit), given(known, "keys.Keys/SetOneTimeEcPreKeys" to done, "keys.Keys/SetOneTimeKemSignedPreKeys" to done) { service.leaveKeys(ServiceId.Kind.ACI, listOf(once), listOf(quantum)) })
        assertEquals(Reply.Ok(Unit), given(known, "keys.Keys/SetEcSignedPreKey" to done, "keys.Keys/SetKemLastResortPreKey" to done) { service.leaveLastingKeys(ServiceId.Kind.PNI, signed, quantum) })

        // The same keys, as someone else gets them.
        val device = field(1, field(1, 3), field(2, signed.keyPair.publicKey.serialize()), field(3, signed.signature)) + field(2, field(1, 5), field(2, once.keyPair.publicKey.serialize())) +
            field(3, field(1, 4), field(2, quantum.keyPair.publicKey.serialize()), field(3, quantum.signature)) + field(4, 77)
        val bundles = field(1, field(1, owner.publicKey.serialize()), field(2, field(1, 6), field(2, device)))
        val refused = field(3)
        for (reply in listOf(
            given(known, "keys.Keys/GetPreKeys" to bundles) { service.bundles(ben, null, null) },
            given(unknown, "keys.KeysAnonymous/GetPreKeys" to bundles) { service.bundles(ben, 6, access) },
        )) {
            val found = reply.orNull()!!
            assertEquals(owner.publicKey, found.identity)
            val bundle = found.devices.single()
            assertEquals(listOf(6, 77, 5, 3, 4), listOf(bundle.deviceId, bundle.registrationId, bundle.preKeyId, bundle.signedPreKeyId, bundle.kyberPreKeyId))
        }
        assertEquals(Reply.No(404), given(known, "keys.Keys/GetPreKeys" to field(2)) { service.bundles(ben, null, null) })
        // Who is not let in as nobody asks as the account.
        val both = runBlocking {
            coroutineScope {
                val open = async(Dispatchers.IO) { given(known, "keys.Keys/GetPreKeys" to bundles) { } }
                given(unknown, "keys.KeysAnonymous/GetPreKeys" to refused) { service.bundles(ben, null, access) }.also { open.await() }
            }
        }
        assertEquals(owner.publicKey, both.orNull()!!.identity)
    }

    @Test fun theAccount() {
        val devices = field(1, field(1, 1), field(3, 1000)) + field(1, field(1, 2), field(3, 2000)) + field(1, field(1, 4), field(2, byteArrayOf(8)))
        assertEquals(Reply.Ok(listOf(1, 4)), given(known, "device.Devices/GetDevices" to devices) { service.ownDevices() })
        assertEquals(listOf(1, 2, 4), given(known, "device.Devices/GetDevices" to devices) { service.devices() }.orNull()!!.map { it.id })

        val form = field(1, field(1, 3), field(2, "name".encodeToByteArray()), field(3, field(1, "a".encodeToByteArray()), field(2, "b".encodeToByteArray())), field(4, "https://cdn3.signal.org/x".encodeToByteArray()))
        val place = given(known, "attachments.Attachments/GetUploadForm" to form) { service.uploadPlace(1000) }.orNull()!!
        assertEquals(listOf(3, "name", "https://cdn3.signal.org/x", mapOf("a" to "b")), listOf(place.cdn, place.key, place.url, place.headers))
        assertEquals(Reply.No(413, "too large"), given(known, "attachments.Attachments/GetUploadForm" to field(2)) { service.uploadPlace(1000) })
    }

    @Test fun names() {
        val name = Username("ben.42")
        assertEquals(Reply.Ok(ben), given(unknown, "account.AccountsAnonymous/LookupUsernameHash" to field(1, *named)) { service.byUsername(name) })
        assertEquals(Reply.Ok(null), given(unknown, "account.AccountsAnonymous/LookupUsernameHash" to field(2)) { service.byUsername(name) })
        val other = Username("ben.43")
        val kept = given(known, "account.Accounts/ReserveUsernameHash" to field(1, other.hash.serialize())) { service.reserveUsername(listOf(name, other)) }.orNull()!!
        assertEquals(other.username, kept.username)
        assertEquals(Reply.No(409), given(known, "account.Accounts/ReserveUsernameHash" to field(2)) { service.reserveUsername(listOf(name)) })
        assertEquals(Reply.Ok(Unit), given(known, "account.Accounts/DeleteUsernameHash" to ByteArray(0)) { service.dropUsername() })
    }

    @Test fun whateverElse() {
        val (reply, asked) = givenPlain(known, 200, """{"x":1}""", "x-more: yes") { service.ask("PUT", "/v1/some/thing", """{"y":2}""") }
        assertEquals("PUT /v1/some/thing {\"y\":2}", asked)
        assertEquals(listOf("""{"x":1}""", "yes"), reply.orNull()!!.let { listOf(it.text, it.headers["x-more"]) })
        assertEquals(Reply.No(422), givenPlain(unknown, 422) { service.ask("GET", "/v1/some/thing", asOurselves = false) }.first)
        assertEquals(Reply.Later(7_000), givenPlain(known, 429, "", "retry-after: 7") { service.ask("GET", "/v1/some/thing") }.first)
        assertEquals(Reply.Later(), givenPlain(known, 503) { service.ask("GET", "/v1/some/thing") }.first)
    }

    @Test fun aServerInTroubleIsAskedAgainLater() {
        for (status in listOf(429, 500, 503)) {
            val handed = runBlocking {
                coroutineScope {
                    val answering = async(Dispatchers.IO) {
                        val (_, id) = tokio.guardedMap { t -> known.guardedMap { NativeTesting.TESTING_FakeChatRemoteEnd_ReceiveIncomingGrpcRequest(t, it) } }.get(10, TimeUnit.SECONDS)!!
                        @Suppress("UNCHECKED_CAST")
                        val response = NativeTesting.TESTING_FakeChatResponse_Create(id, status, "", arrayOf<String>() as Array<Object>, ByteArray(0))
                        tokio.guardedMap { t -> known.guardedMap { NativeTesting.TESTING_FakeChatRemoteEnd_SendServerGrpcResponse(t, it, response) } }.get(10, TimeUnit.SECONDS)
                    }
                    withTimeout(20_000) { service.openly(ben, 1234, plain, How.NORMAL) }.also { answering.await() }
                }
            }
            assertEquals("status $status", Handed.Later(), handed)
        }
    }

    @Test fun withoutAConnectionEverythingHasToWait() {
        known.guardedRun(NativeTesting::TESTING_FakeChatRemoteEnd_InjectConnectionInterrupted)
        runBlocking { withTimeout(10_000) { connection.line.first { it != Line.ONLINE } } }
        scope.cancel()
        assertEquals(Handed.Later(), runBlocking { service.openly(ben, 1234, plain, How.NORMAL) })
        assertTrue(runBlocking { service.ask("GET", "/v1/some/thing") } is Reply.Later)
    }

    private companion object {
        const val ME = "00000000-0000-4000-8000-000000000001"
    }
}
