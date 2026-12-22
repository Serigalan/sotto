// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

import com.serigalan.sotto.store.Store
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Tells the other one that something is being written, and that it no longer is. Only whoever is connected just then
 * hears of it; nothing is kept or tried again.
 */
class Typist(private val store: Store, private val post: Post, private val clock: Clock, private val times: Times) {
    private val lock = Mutex()
    private var chat = -1L
    private var saidAt = 0L

    /** To be called with every change of a text that is being written. */
    suspend fun writes(chat: Long) = lock.withLock {
        if (this.chat == chat && clock.now() - saidAt < REPEAT) return@withLock
        val aci = store.read {
            val row = chatQueries.byId(chat).executeAsOneOrNull()
            val person = row?.person?.takeIf { it != self && !row.request }?.let { personQueries.byId(it).executeAsOne() }
            person?.takeIf { this[Choice.TYPING] != false && it.known && !it.blocked }?.aci
        } ?: return@withLock
        this.chat = chat
        saidAt = clock.now()
        post.toPerson(aci, Typing(null, started = true), times.next(), How.NOW_OR_NEVER)
    }

    /** Nothing was typed for a while, or the text was sent; a message that arrives says so by itself. */
    suspend fun rests(chat: Long, sent: Boolean = false) = lock.withLock {
        if (this.chat != chat) return@withLock
        this.chat = -1
        if (sent) return@withLock
        val aci = store.read { chatQueries.byId(chat).executeAsOneOrNull()?.person?.let { aciOrNull(it) } } ?: return@withLock
        post.toPerson(aci, Typing(null, started = false), times.next(), How.NOW_OR_NEVER)
    }

    private companion object {
        /** The other side forgets it after 15 seconds. */
        const val REPEAT = 10_000L
    }
}
