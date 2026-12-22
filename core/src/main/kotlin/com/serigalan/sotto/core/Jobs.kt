// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

import com.serigalan.sotto.store.Job
import com.serigalan.sotto.store.Store
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** How a piece of work went. */
sealed interface Outcome {
    data object Done : Outcome

    /** Again, after [wait] milliseconds or after a while that grows with every try. */
    data class Again(val wait: Long? = null) : Outcome

    /** Again, but what is left to do changed. */
    data class Rest(val work: Work, val wait: Long? = null) : Outcome
}

/** Does one kind of work. */
fun interface Worker<W : Work> {
    suspend fun run(work: W, tries: Int): Outcome
}

/**
 * Works through the list of [Work]: lanes side by side, each in order, and only while there is a connection.
 * What fails is tried again later, with longer and longer pauses.
 */
class Jobs(
    private val store: Store,
    private val clock: Clock,
    private val power: Power,
    private val online: StateFlow<Boolean>,
    private val work: suspend (Work, Int) -> Outcome,
) {
    private val busy = HashSet<String>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val seats = Semaphore(LANES)

    /** Something was added, or may work now. */
    fun nudge() {
        wake.trySend(Unit)
    }

    suspend fun run(scope: CoroutineScope): kotlin.Nothing {
        while (true) {
            online.first { it }
            val heads = store.read { wireQueries.heads().executeAsList() }
            val now = clock.now()
            for (job in heads) {
                if (job.due > now || !claim(job.lane)) continue
                scope.launch {
                    try {
                        seats.withPermit { power.awake { step(job) } }
                    } finally {
                        release(job.lane)
                        nudge()
                    }
                }
            }
            val next = heads.filter { it.due > now && !isBusy(it.lane) }.minOfOrNull { it.due }
            @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
            select {
                wake.onReceive { }
                if (next != null) onTimeout(next - now) { }
            }
        }
    }

    private suspend fun step(job: Job) {
        val todo = try {
            Work.of(job.work)
        } catch (_: IllegalArgumentException) {
            // Written by another version of the app: nobody knows how to do it.
            store.write { wireQueries.dropJob(job.id) }
            return
        }
        val outcome = try {
            work(todo, job.tries.toInt())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Outcome.Again()
        }
        store.write {
            when (outcome) {
                Outcome.Done -> wireQueries.dropJob(job.id)
                is Outcome.Again -> {
                    if (job.tries + 1 >= MOST_TRIES) wireQueries.dropJob(job.id)
                    else wireQueries.retryJob(clock.now() + (outcome.wait ?: pause(job.tries)), job.id)
                }
                is Outcome.Rest -> wireQueries.reviseJob(outcome.work.toJson(), clock.now() + (outcome.wait ?: pause(job.tries)), job.id)
            }
        }
    }

    private fun claim(lane: String) = synchronized(busy) { busy.add(lane) }
    private fun release(lane: String) = synchronized(busy) { busy.remove(lane) }
    private fun isBusy(lane: String) = synchronized(busy) { lane in busy }

    companion object {
        private const val LANES = 4

        /** After about four days of trying. */
        const val MOST_TRIES = 40

        /** 5 s, 10 s, 20 s and so on, at most three hours. */
        fun pause(tries: Long): Long = (5_000L shl tries.coerceAtMost(11).toInt()).coerceAtMost(3 * 3_600_000L)
    }
}
