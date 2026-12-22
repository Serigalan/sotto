// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

import com.serigalan.sotto.store.Store
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map

/** Removes messages whose time is up. */
class Expiry(private val store: Store, private val clock: Clock, private val power: Power, private val notices: Notices) {
    suspend fun run() {
        store.rows { messageQueries.nextExpiry() }.map { it.firstOrNull()?.MIN }.collectLatest { next ->
            if (next == null) return@collectLatest
            power.sleep(next - clock.now())
            val chats = store.write {
                val expired = messageQueries.expired(clock.now()).executeAsList()
                for (message in expired) messageQueries.drop(message.id)
                expired.mapTo(HashSet()) { it.chat }
            }
            if (chats.isNotEmpty()) notices.filesGone()
            for (chat in chats) notices.readElsewhere(chat)
        }
    }
}
