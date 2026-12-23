// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.LinkStep
import com.serigalan.sotto.core.addEvent
import com.serigalan.sotto.core.chatWith
import com.serigalan.sotto.core.get
import com.serigalan.sotto.core.isLinked
import com.serigalan.sotto.core.person
import com.serigalan.sotto.core.set
import com.serigalan.sotto.model.Event
import com.serigalan.sotto.store.SottoDb
import com.serigalan.sotto.store.Store
import java.net.URI
import java.net.URLDecoder
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.signal.libsignal.internal.NativeTesting
import org.signal.libsignal.internal.TokioAsyncContext
import org.signal.libsignal.net.FakeChatRemote
import org.signal.libsignal.net.ProvisioningConnection
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.provisioning.v1.Provisioning as Encryption
import org.signal.libsignal.provisioning.v1.ProvisioningPublicKey
import org.whispersystems.signalservice.internal.push.ProvisionMessage

/** Links to a main device made up for the test, through the server libsignal brings along for tests. */
class LinkingTest {
    private val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { SottoDb.Schema.create(it) }
    private val store = Store(driver, Dispatchers.Default.limitedParallelism(1), Dispatchers.Default)
    private val tokio = TokioAsyncContext()
    private val aci = "11111111-2222-4333-8444-555555555555"
    private val pni = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"
    private val aciKeys = IdentityKeyPair.generate()
    private val pniKeys = IdentityKeyPair.generate()
    private lateinit var server: FakeChatRemote
    private val asked = ArrayList<Triple<String, String, String>>()

    /** What happened to the connection and to the device from before, in order. */
    private val done = ArrayList<String>()

    /** A request of the server, as it goes over the wire: verb, path, body, number. */
    private fun push(path: String, body: ByteArray, number: Int) {
        fun field(n: Int, bytes: ByteArray) = byteArrayOf((n shl 3 or 2).toByte()) + varint(bytes.size) + bytes
        val request = field(1, "PUT".encodeToByteArray()) + field(2, path.encodeToByteArray()) + field(3, body) + byteArrayOf(32, number.toByte())
        server.guardedRun { NativeTesting.TESTING_FakeChatRemoteEnd_SendRawServerRequest(it, request) }
    }

    private fun varint(value: Int): ByteArray = if (value < 128) byteArrayOf(value.toByte()) else byteArrayOf((value and 127 or 128).toByte()) + varint(value ushr 7)

    private fun provisioning(reply: Reply<Raw>) = Provisioning(
        { listener -> ProvisioningConnection.fakeConnect(tokio, listener).let { server = it.second; it.first } },
        { path, json, authorization -> done += "asked"; asked += Triple(path, json, authorization); reply }, store, { 1_000 },
        away = { block -> done += "away"; block().also { done += "back" } },
        leave = { device, authorization -> done += "left $device as ${String(Base64.getDecoder().decode(authorization.removePrefix("Basic ")))}" },
    )

    private fun link(reply: Reply<Raw>): List<LinkStep> = runBlocking {
        val steps = ArrayList<LinkStep>()
        val linking = provisioning(reply)
        linking.link("Sotto").collect { step ->
            steps += step
            if (step is LinkStep.Connecting) Thread { Thread.sleep(200); push("/v1/address", byteArrayOf(10, 4) + "wo+1".encodeToByteArray(), 1) }.start()
            if (step is LinkStep.Code) {
                val query = URI(step.url).rawQuery.split('&').associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
                assertEquals("wo+1", query["uuid"])
                assertTrue("backup5" in query.getValue("capabilities"))
                val message = ProvisionMessage(
                    aci = aci, pni = pni, number = "+491510000001", provisioningCode = "code", profileKey = ByteArray(32) { 3 }.toByteString(),
                    aciIdentityKeyPublic = aciKeys.publicKey.serialize().toByteString(), aciIdentityKeyPrivate = aciKeys.privateKey.serialize().toByteString(),
                    pniIdentityKeyPublic = pniKeys.publicKey.serialize().toByteString(), pniIdentityKeyPrivate = pniKeys.privateKey.serialize().toByteString(),
                    accountEntropyPool = "pool", ephemeralBackupKey = ByteArray(32) { 9 }.toByteString(),
                )
                val key = ProvisioningPublicKey(Base64.getDecoder().decode(query["pub_key"]))
                push("/v1/message", Encryption.encryptProvisionMessage(key, message.encode()), 2)
            }
        }
        steps
    }

    @Test fun aScannedCodeMakesThisADeviceOfTheAccount() {
        val steps = link(Reply.Ok(Raw(200, """{"uuid":"$aci","pni":"$pni","deviceId":3}""".encodeToByteArray(), emptyMap())))
        assertEquals(listOf(LinkStep.Connecting, LinkStep.Registering, LinkStep.Linked), steps.filter { it !is LinkStep.Code })
        val (path, json, authorization) = asked.single()
        assertEquals("/v1/devices/link", path)
        assertTrue(String(Base64.getDecoder().decode(authorization.removePrefix("Basic "))).startsWith("+491510000001:"))
        val body = Json.parseToJsonElement(json).jsonObject
        assertEquals("code", body.getValue("verificationCode").jsonPrimitive.content)
        val attributes = body.getValue("accountAttributes").jsonObject
        assertEquals("Sotto", DeviceNames.decrypt(Base64.getDecoder().decode(attributes.getValue("name").jsonPrimitive.content), aciKeys))
        assertEquals("true", attributes.getValue("capabilities").jsonObject.getValue("usernameChangeSyncMessage").jsonPrimitive.content)
        // The server checks the signatures of the keys with those of the account.
        for ((name, identity) in listOf("aciSignedPreKey" to aciKeys, "pniSignedPreKey" to pniKeys, "aciPqLastResortPreKey" to aciKeys, "pniPqLastResortPreKey" to pniKeys)) {
            val key = body.getValue(name).jsonObject
            fun bytes(field: String) = Base64.getDecoder().decode(key.getValue(field).jsonPrimitive.content)
            assertTrue(name, IdentityKey(identity.publicKey.serialize()).publicKey.verifySignature(bytes("publicKey"), bytes("signature")))
        }
        runBlocking {
            store.read {
                assertTrue(isLinked)
                assertEquals(3L, this[Account.DEVICE])
                assertEquals("+491510000001", personQueries.byId(this[Account.SELF]!!).executeAsOne().number)
                assertEquals(32, this[Account.HISTORY_KEY]!!.size)
            }
        }
    }

    @Test fun refusalsAreNamed() {
        assertEquals(LinkStep.Failed(LinkStep.Why.TOO_MANY_DEVICES), link(Reply.No(411)).last())
        assertEquals(LinkStep.Failed(LinkStep.Why.EXPIRED), link(Reply.No(403)).last())
        assertFalse(runBlocking { store.read { isLinked } })
    }

    @Test fun whoLinksOnceMoreIsNotThereTwice() {
        fun linked(device: Int) = Reply.Ok(Raw(200, """{"uuid":"$aci","pni":"$pni","deviceId":$device}""".encodeToByteArray(), emptyMap()))
        link(linked(3))
        assertEquals(listOf("away", "asked", "back"), done)
        val password = store.db[Account.PASSWORD]
        store.db.transaction {
            store.db[Account.HISTORY_KEY] = null
            val someone = store.db.person("99999999-2222-4333-8444-555555555555")
            store.db.addEvent(store.db.chatWith(someone), someone, Event.NewKey, 1, 1)
        }

        // What fails leaves everything as it was.
        done.clear()
        assertEquals(LinkStep.Failed(LinkStep.Why.TOO_MANY_DEVICES), link(Reply.No(411)).last())
        assertEquals(listOf("away", "asked", "back"), done)
        assertEquals(3L to password, store.db[Account.DEVICE] to store.db[Account.PASSWORD])

        done.clear()
        assertEquals(LinkStep.Linked, link(linked(4)).last())
        assertEquals(listOf("away", "asked", "back", "left 3 as $aci.3:$password"), done)
        assertEquals(4L, store.db[Account.DEVICE])
        assertEquals("the history is asked for", 32, store.db[Account.HISTORY_KEY]!!.size)
        assertEquals("the chats are still there", 1, store.db.chatQueries.overview().executeAsList().size)

        // A device that Signal has thrown out already needs no farewell.
        done.clear()
        store.db.transaction { store.db[Account.SIGNED_OUT] = true }
        assertEquals(LinkStep.Linked, link(linked(5)).last())
        assertEquals(listOf("away", "asked", "back"), done)
    }

    @Test fun messagesStayOnlyForTheSameAccount() {
        val linked = Reply.Ok(Raw(200, """{"uuid":"$aci","pni":"$pni","deviceId":3}""".encodeToByteArray(), emptyMap()))
        fun chats() = store.db.chatQueries.overview().executeAsList().size
        link(linked)
        store.db.transaction {
            val someone = store.db.person("99999999-2222-4333-8444-555555555555")
            store.db.addEvent(store.db.chatWith(someone), someone, Event.NewKey, 1, 1)
        }
        link(linked)
        assertEquals(1, chats())
        // As if another account had been here before.
        store.db.transaction { store.db[Account.ACI] = "77777777-2222-4333-8444-555555555555" }
        link(linked)
        assertEquals(0, chats())
        assertEquals(aci, store.db[Account.ACI])
        assertTrue(store.db.isLinked)
    }
}
