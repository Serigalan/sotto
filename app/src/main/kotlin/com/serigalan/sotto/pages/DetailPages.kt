// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.serigalan.kompakt.kit.rememberAsk
import com.serigalan.sotto.Page
import com.serigalan.sotto.Parts
import com.serigalan.sotto.model.Role
import com.serigalan.sotto.store.Table
import com.serigalan.sotto.ui.ChatDetailsActions
import com.serigalan.sotto.ui.ChatDetailsScreen
import com.serigalan.sotto.ui.ChatDetailsUi
import com.serigalan.sotto.ui.ContactUi
import com.serigalan.sotto.ui.DurationScreen
import com.serigalan.sotto.ui.MembersScreen
import com.serigalan.sotto.ui.R
import com.serigalan.sotto.words.Names
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** How long messages can stay, in seconds; the same choices as in Signal. */
private val DURATIONS = listOf(30L, 300L, 3_600L, 28_800L, 86_400L, 604_800L, 2_419_200L)

/** What messages stay for when the user only turns it on. */
private const val FOUR_WEEKS = 2_419_200L

/** Everything about a chat but what is said in it. */
class ChatDetailsPage(parts: Parts, private val chat: Long) : Page(parts) {
    private val ui = parts.live(Table.CHAT, Table.PERSON, Table.GRP, Table.MEMBER) { words ->
        val row = chatQueries.row(chat).executeAsOneOrNull() ?: return@live null
        val names = Names(this, words)
        val person = row.person?.let { personQueries.byId(it).executeAsOne() }
        ChatDetailsUi(
            title = names.chat(row.person, row.title),
            subtitle = person?.takeIf { it.id != names.self }?.let { detail(it.number, it.username, words) },
            muted = row.muted_until > parts.app.clock.now(),
            pinned = row.pinned != null,
            archived = row.archived,
            timer = row.timer.takeIf { it > 0 }?.let(words.times::span),
            canSetTimer = row.grp == null,
            members = row.grp?.let { group -> grpQueries.members(group).executeAsList().count { it.role.isIn } } ?: 0,
        )
    }.held()

    override suspend fun ready() {
        ui.filterNotNull().first()
    }

    private fun later(what: suspend () -> Unit) {
        parts.app.scope.launch { what() }
    }

    @Composable
    override fun Show() {
        val now by ui.collectAsStateWithLifecycle()
        val details = now ?: return
        val ask = rememberAsk()
        val question = parts.words.text(R.string.ask_delete_chat)
        val delete = parts.words.text(R.string.delete)
        val chatting = parts.engine.chatting
        ChatDetailsScreen(details, object : ChatDetailsActions() {
            override fun back() {
                nav.back()
            }

            override fun mute(on: Boolean) = later { chatting.setMuted(chat, if (on) Long.MAX_VALUE else 0) }
            override fun pin(on: Boolean) = later { chatting.pin(chat, on) }
            override fun archive(on: Boolean) = later { chatting.archive(chat, on) }
            override fun timer(on: Boolean) = later { chatting.setTimer(chat, if (on) FOUR_WEEKS else 0) }
            override fun duration() = nav.open(DurationPage(parts, chat))
            override fun members() = nav.open(MembersPage(parts, chat))
            override fun delete() = ask(question, delete, details.title) {
                later { chatting.clear(chat) }
                nav.toFirst()
            }
        })
    }
}

class DurationPage(parts: Parts, private val chat: Long) : Page(parts) {
    private val timer = parts.live(Table.CHAT) { chatQueries.byId(chat).executeAsOneOrNull()?.timer }.held()

    override suspend fun ready() {
        timer.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val now by timer.collectAsStateWithLifecycle()
        val chosen = now ?: return
        // What another device chose may not be among the usual ones.
        val all = (DURATIONS + chosen).filter { it > 0 }.distinct().sorted()
        DurationScreen(all.map { it to parts.words.times.span(it) }, chosen, { nav.back() }) { seconds ->
            parts.app.scope.launch { parts.engine.chatting.setTimer(chat, seconds) }
            nav.back()
        }
    }
}

class MembersPage(parts: Parts, private val chat: Long) : Page(parts) {
    private val people = parts.live(Table.CHAT, Table.PERSON, Table.GRP, Table.MEMBER) { words ->
        val names = Names(this, words)
        val group = chatQueries.byId(chat).executeAsOneOrNull()?.grp ?: return@live emptyList()
        grpQueries.members(group).executeAsList().filter { it.role.isIn }.map {
            ContactUi(it.person, names.of(it.person), if (it.role == Role.ADMIN) words.text(R.string.admin) else null)
        }.sortedBy { it.name.lowercase() }
    }.held()

    override suspend fun ready() {
        people.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val now by people.collectAsStateWithLifecycle()
        MembersScreen(now ?: return, { nav.back() }) { scope.launch { openChatWith(parts, it) } }
    }
}
