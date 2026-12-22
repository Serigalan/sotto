// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.core

import com.serigalan.sotto.store.Call_link
import com.serigalan.sotto.store.SottoDb
import com.serigalan.sotto.store.Store
import kotlinx.coroutines.withTimeoutOrNull

/** Keeps a link, and that it is ours if the key to change it comes along. */
fun SottoDb.keepLink(key: Bytes, admin: Bytes?, now: Long) {
    val name = key.base64()
    callLinkQueries.addLink(name, admin?.array, now)
    if (admin != null) callLinkQueries.setAdmin(admin.array, name)
    callLinkQueries.useLink(now, name)
}

/** What came of something that was asked of a link. */
sealed interface LinkResult {
    /** It worked; [key] names the link from now on. */
    class Done(val key: String) : LinkResult

    /** What is known of a link before one joins, and how many are in its call. */
    class Seen(val key: String, val state: LinkState, val people: Int?) : LinkResult

    enum class Not : LinkResult { GONE, NOT_ALLOWED, OFFLINE }
}

/**
 * Links to calls. They live on Signal's servers, encrypted with what the link holds, so everything here works at once or
 * not at all. Only the list of them is kept by the account.
 */
class CallLinks(private val store: Store, private val line: CallLine, private val clock: Clock, private val worked: () -> Unit, private val engine: () -> LinkEngine) {

    /** The server answers by way of the calls' queue; without a connection that may never come. */
    private suspend fun <T> asked(what: suspend () -> T): T? = withTimeoutOrNull(PATIENCE) { what() }

    private suspend fun row(key: String): Call_link? = store.read { callLinkQueries.linkByKey(key).executeAsOneOrNull() }

    /** What stands in a link, or null if it is none. */
    fun parse(url: String): String? {
        val text = url.substringAfter("signal.link/call/#key=", "").substringBefore('&')
        return if (text.isEmpty()) null else engine().parse(text)?.base64()
    }

    fun urlOf(key: String): String = "https://signal.link/call/#key=" + engine().write(Bytes.ofBase64(key))

    suspend fun create(name: String, asks: Boolean): LinkResult {
        val links = engine()
        val key = links.newKey()
        val admin = links.newAdminKey()
        val ticket = line.linkTicket(links.roomOf(key), key) ?: return LinkResult.Not.OFFLINE
        var state = when (val answer = asked { links.create(key, admin, ticket, asks) }) {
            is LinkAnswer.Is -> answer.state
            null -> return LinkResult.Not.OFFLINE
            else -> return LinkResult.Not.NOT_ALLOWED
        }
        if (name.isNotBlank()) {
            val pass = line.linkPass(key)
            // The link is there already; that it has no name yet can be made up for.
            ((if (pass != null) asked { links.rename(key, admin, pass, name) } else null) as? LinkAnswer.Is)?.let { state = it.state }
        }
        keep(key, admin, state)
        return LinkResult.Done(key.base64())
    }

    private suspend fun keep(key: Bytes, admin: Bytes?, state: LinkState) {
        store.write {
            keepLink(key, admin, clock.now())
            set(key.base64(), state)
            share(Shared.link(key.base64()), clock.now())
            todo(Work.Tell(News.LinkKept(key.base64())), clock.now())
        }
        worked()
    }

    private fun SottoDb.set(key: String, state: LinkState) = callLinkQueries.setLinkState(state.name, state.asks, state.expiresAt, key)

    /** Asks how a link is and how many are in its call. */
    suspend fun look(key: String): LinkResult {
        val bytes = Bytes.ofBase64(key)
        val pass = line.linkPass(bytes) ?: return LinkResult.Not.OFFLINE
        return when (val answer = asked { engine().read(bytes, pass) }) {
            is LinkAnswer.Is -> {
                store.write { set(key, answer.state) }
                LinkResult.Seen(key, answer.state, asked { engine().count(bytes, pass) })
            }
            LinkAnswer.Not.THERE -> LinkResult.Not.GONE
            null, LinkAnswer.Not.FAILED -> LinkResult.Not.OFFLINE
            LinkAnswer.Not.ALLOWED -> LinkResult.Not.NOT_ALLOWED
        }
    }

    /** Has a link that is joined in the list from now on. */
    suspend fun joined(link: LinkResult.Seen) = keep(Bytes.ofBase64(link.key), null, link.state)

    /** Learns what another device told us of. */
    suspend fun read(key: String): Outcome = if (look(key) == LinkResult.Not.OFFLINE) Outcome.Again() else Outcome.Done

    suspend fun rename(key: String, name: String): LinkResult = change(key) { links, bytes, admin, pass -> links.rename(bytes, admin, pass, name) }
    suspend fun setAsks(key: String, asks: Boolean): LinkResult = change(key) { links, bytes, admin, pass -> links.setAsks(bytes, admin, pass, asks) }

    private suspend fun change(key: String, what: suspend (LinkEngine, Bytes, Bytes, Bytes) -> LinkAnswer): LinkResult {
        val admin = row(key)?.admin_key?.let(::Bytes) ?: return LinkResult.Not.NOT_ALLOWED
        val bytes = Bytes.ofBase64(key)
        val pass = line.linkPass(bytes) ?: return LinkResult.Not.OFFLINE
        return when (val answer = asked { what(engine(), bytes, admin, pass) }) {
            is LinkAnswer.Is -> {
                store.write { set(key, answer.state) }
                LinkResult.Done(key)
            }
            LinkAnswer.Not.THERE -> LinkResult.Not.GONE
            LinkAnswer.Not.ALLOWED -> LinkResult.Not.NOT_ALLOWED
            null, LinkAnswer.Not.FAILED -> LinkResult.Not.OFFLINE
        }
    }

    /** Deletes a link of ours for everyone; one of somebody else is only taken off the list. */
    suspend fun delete(key: String): LinkResult {
        val admin = row(key)?.admin_key?.let(::Bytes)
        if (admin != null) {
            val bytes = Bytes.ofBase64(key)
            val pass = line.linkPass(bytes) ?: return LinkResult.Not.OFFLINE
            if (asked { engine().delete(bytes, admin, pass) } != true) return LinkResult.Not.OFFLINE
        }
        store.write {
            callLinkQueries.deleteLink(clock.now(), key)
            share(Shared.link(key), clock.now())
        }
        worked()
        return LinkResult.Done(key)
    }

    private companion object {
        const val PATIENCE = 20_000L
    }
}
