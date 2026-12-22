// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

import com.serigalan.sotto.store.Store
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Everything that goes on in a linked device, put together. */
class Engine(
    val store: Store,
    val media: MediaFiles,
    opener: Opener,
    post: Post,
    uploads: Uploads,
    clock: Clock,
    power: Power,
    online: StateFlow<Boolean>,
    notices: Notices,
    /** Does the work that needs more of Signal than handing over messages. */
    private val elsewhere: suspend (Work) -> Outcome,
) {
    private val times = Times(clock)
    private val sending = Sending(store, post, uploads, clock, times)
    val jobs = Jobs(store, clock, power, online) { work, _ -> work(work) }
    val inbox = Inbox(store, opener, clock, notices, jobs::nudge)
    val chatting = Chatting(store, media, clock, times, notices, jobs::nudge)
    val typist = Typist(store, post, clock, times)
    private val expiry = Expiry(store, clock, power, notices)

    /** Runs until it is cancelled. */
    suspend fun run(): kotlin.Nothing = coroutineScope {
        launch { inbox.run() }
        launch { expiry.run() }
        jobs.run(this)
    }

    private suspend fun work(work: Work): Outcome = when (work) {
        is Work.Message -> sending.message(work)
        is Work.Say -> sending.say(work)
        is Work.Receipts -> sending.receipts(work)
        is Work.Tell -> sending.tell(work)
        is Work.AskAgain -> sending.askAgain(work)
        is Work.SendAgain -> sending.sendAgain(work)
        else -> elsewhere(work)
    }
}
