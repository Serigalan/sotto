// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Line
import com.serigalan.sotto.core.Power
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.signal.libsignal.internal.NativeTesting
import org.signal.libsignal.internal.TokioAsyncContext
import org.signal.libsignal.net.AuthenticatedChatConnection
import org.signal.libsignal.net.ChatConnectionListener
import org.signal.libsignal.net.DeviceDeregisteredException
import org.signal.libsignal.net.FakeChatRemote
import org.signal.libsignal.net.Network
import org.signal.libsignal.net.UnauthenticatedChatConnection

/** The connection, against the server that libsignal brings along for tests. */
class ConnectionTest {
    private val tokio = TokioAsyncContext()
    private val servers = LinkedBlockingQueue<FakeChatRemote>()
    private val kept = CopyOnWriteArrayList<String>()
    private var refuse: Exception? = null
    private val dialer = object : Dialer {
        override suspend fun asOurselves(listener: ChatConnectionListener): AuthenticatedChatConnection {
            refuse?.let { throw it }
            val pair = AuthenticatedChatConnection.fakeConnect(tokio, listener)
            servers += pair.second
            return pair.first
        }

        override suspend fun asNobody(listener: ChatConnectionListener): UnauthenticatedChatConnection = UnauthenticatedChatConnection.fakeConnect(tokio, listener, Network.Environment.STAGING).first
        override fun networkChanged() = Unit
    }
    private val power = object : Power {
        override fun moment() = Unit
        override val inUse = true
        override suspend fun <T> awake(block: suspend () -> T): T = block()
        // Time runs a hundred times faster here.
        override suspend fun sleep(millis: Long) = delay(millis / 100)
    }
    private var caughtUp = 0
    private val connection = Connection(dialer, power, { 0 }, { envelope, at -> kept += "${envelope.decodeToString()}@$at" }, { caughtUp++ })

    private fun server(): FakeChatRemote = servers.poll(5, TimeUnit.SECONDS)!!

    private fun push(server: FakeChatRemote, path: String, body: String, number: Int) {
        fun field(n: Int, text: String) = byteArrayOf((n shl 3 or 2).toByte(), text.length.toByte()) + text.encodeToByteArray()
        val request = field(1, "PUT") + field(2, path) + field(3, body) + byteArrayOf(32, number.toByte()) + field(5, "x-signal-timestamp: 1234")
        server.guardedRun { NativeTesting.TESTING_FakeChatRemoteEnd_SendRawServerRequest(it, request) }
    }

    @Test fun messagesAreKeptAndALostConnectionIsOpenedAgain() = runBlocking {
        val run = launch(Dispatchers.Default) { connection.run() }
        val first = server()
        withTimeout(30_000) { connection.line.first { it == Line.ONLINE } }
        push(first, "/api/v1/message", "eins", 1)
        push(first, "/api/v1/message", "zwei", 2)
        push(first, "/api/v1/queue/empty", "", 3)
        withTimeout(30_000) { while (kept.size < 2 || caughtUp < 1) delay(10) }
        assertEquals(listOf("eins@1234", "zwei@1234"), kept)
        first.guardedRun(NativeTesting::TESTING_FakeChatRemoteEnd_InjectConnectionInterrupted)
        val second = server()
        withTimeout(30_000) { connection.line.first { it == Line.ONLINE } }
        push(second, "/api/v1/message", "drei", 1)
        withTimeout(30_000) { while (kept.size < 3) delay(10) }
        run.cancel()
        run.join()
        assertEquals(Line.OFF, connection.line.value)
        assertNull(connection.ours)
    }

    @Test fun whileTheDeviceChangesNothingIsConnected() = runBlocking {
        val run = launch(Dispatchers.Default) { connection.run() }
        server()
        withTimeout(30_000) { connection.line.first { it == Line.ONLINE } }
        val answer = withTimeout(30_000) {
            connection.away {
                assertNull(connection.ours)
                delay(300)
                assertTrue(servers.isEmpty())
                assertEquals(Line.WAITING, connection.line.value)
                42
            }
        }
        assertEquals(42, answer)
        server()
        withTimeout(30_000) { connection.line.first { it == Line.ONLINE } }
        run.cancel()
        run.join()
        // Without a connection there is nothing to hang up.
        assertEquals(1, withTimeout(30_000) { connection.away { 1 } })
    }

    @Test fun aRemovedDeviceStopsTrying() = runBlocking {
        refuse = DeviceDeregisteredException("gone")
        withTimeout(30_000) { connection.run() }
        assertEquals(Line.SIGNED_OUT, connection.line.value)
        assertTrue(servers.isEmpty())
    }
}
