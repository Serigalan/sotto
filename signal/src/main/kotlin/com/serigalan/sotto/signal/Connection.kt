// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Clock
import com.serigalan.sotto.core.Line
import com.serigalan.sotto.core.Power
import java.io.IOException
import java.util.concurrent.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.signal.libsignal.internal.await
import org.signal.libsignal.net.AppExpiredException
import org.signal.libsignal.net.AuthenticatedChatConnection
import org.signal.libsignal.net.ChatConnection
import org.signal.libsignal.net.ChatConnectionListener
import org.signal.libsignal.net.ChatServiceException
import org.signal.libsignal.net.DeviceDeregisteredException
import org.signal.libsignal.net.RetryLaterException
import org.signal.libsignal.net.UnauthenticatedChatConnection

/** Opens connections to Signal's chat server, and starts them: messages may come in right away. */
internal interface Dialer {
    suspend fun asOurselves(listener: ChatConnectionListener): AuthenticatedChatConnection
    suspend fun asNobody(listener: ChatConnectionListener): UnauthenticatedChatConnection

    /** The phone moved to another network: what is known about the old one no longer holds. */
    fun networkChanged()
}

/**
 * The connection to Signal. While [run] runs it is open, or opened again as soon as that makes sense. Messages come
 * in through it; [keep] has to have stored one before the server hears that it arrived.
 */
internal class Connection(
    private val dialer: Dialer, private val power: Power, private val clock: Clock,
    private val keep: suspend (ByteArray, Long) -> Unit, private val onCaughtUp: () -> Unit,
    /** How things stand before it runs for the first time. */
    before: Line = Line.OFF,
) {
    private val lineState = MutableStateFlow(before)
    val line: StateFlow<Line> = lineState
    private val heardAt = MutableStateFlow(0L)

    /** When Signal last gave a sign of life. */
    val heard: StateFlow<Long> = heardAt

    @Volatile var ours: AuthenticatedChatConnection? = null
        private set

    private var anonymous: UnauthenticatedChatConnection? = null
    private val anonymousLock = Mutex()
    private val moved = Channel<Unit>(Channel.CONFLATED)

    fun networkChanged() {
        dialer.networkChanged()
        check()
    }

    /** Makes sure at once that the connection still stands, or tries again instead of waiting any longer. */
    fun check() {
        moved.trySend(Unit)
    }

    private val held = MutableStateFlow(false)

    /** Hangs up, and does not connect again before [block] is through. */
    suspend fun <T> away(block: suspend () -> T): T {
        held.value = true
        try {
            line.first { it != Line.ONLINE && it != Line.CONNECTING }
            return block()
        } finally {
            held.value = false
        }
    }

    /** Returns when the server no longer accepts this device or this version. */
    suspend fun run() {
        var failures = 0
        while (true) {
            if (held.value) {
                lineState.value = Line.WAITING
                held.first { !it }
                failures = 0
            }
            lineState.value = Line.CONNECTING
            val pause: Long = try {
                val steady = stay()
                failures = if (steady) 0 else failures + 1
                if (steady || held.value) 0 else pause(failures)
            } catch (e: CancellationException) {
                lineState.value = Line.OFF
                throw e
            } catch (_: DeviceDeregisteredException) {
                lineState.value = Line.SIGNED_OUT
                return
            } catch (_: AppExpiredException) {
                lineState.value = Line.OUTDATED
                return
            } catch (e: RetryLaterException) {
                e.duration.toMillis()
            } catch (_: Exception) {
                pause(++failures)
            }
            if (pause > 0) {
                lineState.value = Line.WAITING
                rest(pause)
            }
        }
    }

    /** Waits, unless the phone finds another network in the meantime. */
    private suspend fun rest(millis: Long) = coroutineScope {
        val sleep = launch { power.sleep(millis) }
        select {
            sleep.onJoin { }
            moved.onReceive { }
        }
        sleep.cancel()
    }

    /** One connection from beginning to end; true when it had lasted for a while. */
    private suspend fun stay(): Boolean = coroutineScope {
        class Arrival(val envelope: ByteArray, val at: Long, val ack: ChatConnectionListener.ServerMessageAck?)

        val arrivals = Channel<Arrival>(Channel.UNLIMITED)
        val lost = CompletableDeferred<ChatServiceException?>()
        val listener = object : ChatConnectionListener {
            override fun onIncomingMessage(chat: ChatConnection, envelope: ByteArray, serverDeliveryTimestamp: Long, sendAck: ChatConnectionListener.ServerMessageAck) {
                power.moment()
                arrivals.trySend(Arrival(envelope, serverDeliveryTimestamp, sendAck))
            }

            override fun onQueueEmpty(chat: ChatConnection) {
                arrivals.trySend(Arrival(ByteArray(0), 0, null))
            }

            override fun onConnectionInterrupted(chat: ChatConnection, disconnectReason: ChatServiceException?) {
                power.moment()
                lost.complete(disconnectReason)
            }
        }
        val chat = power.awake { withTimeout(CONNECT) { dialer.asOurselves(listener) } }
        ours = chat
        lineState.value = Line.ONLINE
        heardAt.value = clock.now()
        val opened = System.nanoTime()
        val reader = launch {
            for (arrival in arrivals) {
                heardAt.value = clock.now()
                if (arrival.ack == null) onCaughtUp()
                else power.awake {
                    keep(arrival.envelope, arrival.at)
                    try {
                        arrival.ack.send()
                    } catch (_: IOException) {
                        // Not told: the server sends it again, and it is recognised then.
                    }
                }
            }
        }
        val guard = launch { watch(chat, lost) }
        val holder = launch {
            held.first { it }
            hangUp(chat, lost)
        }
        val reason = try {
            lost.await()
        } finally {
            ours = null
            guard.cancel()
            holder.cancel()
            // What already arrived is still kept.
            arrivals.close()
        }
        reader.join()
        if (reason is DeviceDeregisteredException || reason is AppExpiredException) throw reason
        System.nanoTime() - opened > STEADY
    }

    /** Asks for a sign of life, more seldom while the phone sleeps, and gives up on a connection that is silent. */
    private suspend fun watch(chat: AuthenticatedChatConnection, lost: CompletableDeferred<ChatServiceException?>) {
        while (true) {
            rest(if (power.inUse) CHECK_IN_USE else CHECK_ASLEEP)
            val alive = power.awake {
                try {
                    withTimeout(ANSWER) { chat.send(ChatConnection.Request("GET", "/v1/keepalive", emptyMap(), ByteArray(0), ANSWER.toInt())).await() }
                    heardAt.value = clock.now()
                    true
                } catch (_: TimeoutCancellationException) {
                    false
                } catch (_: IOException) {
                    false
                }
            }
            if (!alive) return hangUp(chat, lost)
        }
    }

    private suspend fun hangUp(chat: AuthenticatedChatConnection, lost: CompletableDeferred<ChatServiceException?>) {
        // Whoever waits for this goes on right away, and that must not end what is still to be done here.
        withContext(NonCancellable) {
            lost.complete(null)
            try {
                chat.disconnect().await()
            } catch (_: Exception) {
                // It is gone either way.
            }
        }
    }

    /** A connection that does not say who we are, opened when it is first needed. */
    suspend fun nobody(): UnauthenticatedChatConnection = anonymousLock.withLock {
        anonymous ?: run {
            val listener = object : ChatConnectionListener {
                override fun onIncomingMessage(chat: ChatConnection, envelope: ByteArray, at: Long, ack: ChatConnectionListener.ServerMessageAck) = Unit
                override fun onConnectionInterrupted(chat: ChatConnection, disconnectReason: ChatServiceException?) {
                    if (anonymous === chat) anonymous = null
                }
            }
            withTimeout(CONNECT) { dialer.asNobody(listener) }.also { anonymous = it }
        }
    }

    private companion object {
        const val CONNECT = 60_000L
        const val ANSWER = 20_000L
        const val CHECK_IN_USE = 30_000L
        const val CHECK_ASLEEP = 240_000L
        const val STEADY = 60_000_000_000L

        /** 2 s, 4 s, 8 s and so on, at most ten minutes. */
        fun pause(failures: Int): Long = (1_000L shl failures.coerceAtMost(10)).coerceAtMost(600_000L)
    }
}
