// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

import com.serigalan.sotto.store.Store
import kotlinx.coroutines.channels.Channel

/**
 * Where everything from Signal comes in. An envelope is kept before the server hears that it arrived. Opening it,
 * filing what is in it and taking it out of the inbox are one transaction: if the app ends in between, all of it
 * is taken back, the state of the encryption included, and is done again later. So nothing is lost or doubled.
 */
class Inbox(private val store: Store, private val opener: Opener, private val clock: Clock, private val notices: Notices, private val worked: () -> Unit) {
    private val wake = Channel<Unit>(Channel.CONFLATED)

    /** Keeps an envelope for good. Only after this may its arrival be confirmed. */
    suspend fun keep(envelope: ByteArray, serverAt: Long) {
        store.write { wireQueries.receive(envelope, serverAt) }
        wake.trySend(Unit)
    }

    /** Files what waits, and goes on whenever something new was kept. */
    suspend fun run(): kotlin.Nothing {
        while (true) {
            drain()
            wake.receive()
        }
    }

    suspend fun drain() {
        while (true) {
            val waiting = store.read { wireQueries.waiting(BATCH).executeAsList() }
            if (waiting.isEmpty()) return
            for (row in waiting) {
                val after = After()
                store.write {
                    when (val opened = opener.open(this, row.envelope, row.server_at)) {
                        is Opened.Read -> Filing(this, clock.now(), after).file(opened.letter)
                        is Opened.Unreadable -> if (opened.error != null) {
                            todo(Work.AskAgain(opened.from.aci, opened.from.device, opened.error.base64(), opened.group), clock.now())
                            after.work = true
                        }
                        Opened.Skip -> Unit
                    }
                    wireQueries.filed(row.id)
                }
                after.run(notices)
                if (after.work) worked()
            }
        }
    }

    private companion object {
        const val BATCH = 50L
    }
}
