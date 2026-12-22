// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

import com.serigalan.sotto.store.Store
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Tells the others in a chat that something is being written, and that it no longer is. Only whoever is connected just
 * then hears of it; nothing is kept or tried again.
 */
class Typist(private val store: Store, private val post: Post, private val clock: Clock, private val times: Times) {
    private val lock = Mutex()
    private var chat = -1L
    private var saidAt = 0L

    /** To be called with every change of a text that is being written. */
    suspend fun writes(chat: Long) = lock.withLock {
        if (this.chat == chat && clock.now() - saidAt < REPEAT) return@withLock
        val may = store.read { this[Choice.TYPING] != false && chatQueries.byId(chat).executeAsOneOrNull()?.request == false }
        if (!may || !tell(chat, started = true)) return@withLock
        this.chat = chat
        saidAt = clock.now()
    }

    /** Nothing was typed for a while, or the text was sent; a message that arrives says so by itself. */
    suspend fun rests(chat: Long, sent: Boolean = false) = lock.withLock {
        if (this.chat != chat) return@withLock
        this.chat = -1
        if (!sent) tell(chat, started = false)
    }

    /** False when there is nobody who should hear of it. */
    private suspend fun tell(chat: Long, started: Boolean): Boolean {
        val (group, people) = store.read {
            val people = others(chat).map { personQueries.byId(it).executeAsOne() }
            val group = groupRef(chat)
            // Whoever has not accepted us, or is blocked, learns nothing of what goes on here.
            group to people.filter { group != null || (it.known && !it.blocked) }.mapNotNull { it.aci }
        }
        if (people.isEmpty()) return false
        val typing = Typing(group?.id, started)
        if (group != null) post.toGroup(group, people, typing, times.next(), How.NOW_OR_NEVER) else post.toPerson(people.single(), typing, times.next(), How.NOW_OR_NEVER)
        return true
    }

    private companion object {
        /** The other side forgets it after 15 seconds. */
        const val REPEAT = 10_000L
    }
}
