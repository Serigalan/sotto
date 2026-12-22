// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.serigalan.kompakt.kit.rememberAsk
import com.serigalan.sotto.Page
import com.serigalan.sotto.Parts
import com.serigalan.sotto.store.Table
import com.serigalan.sotto.ui.NewPollScreen
import com.serigalan.sotto.ui.R
import com.serigalan.sotto.ui.VotersScreen
import com.serigalan.sotto.ui.VotesScreen
import com.serigalan.sotto.ui.VotesUi
import com.serigalan.sotto.words.Names
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** The options of a poll with whoever chose them. */
private fun Parts.votes(message: Long): Flow<VotesUi?> = live(Table.MESSAGE, Table.VOTE, Table.PERSON) { words ->
    val row = messageQueries.byId(message).executeAsOneOrNull() ?: return@live null
    val poll = row.details.poll ?: return@live null
    val names = Names(this, words)
    val votes = messageQueries.votes(message).executeAsList().map { vote -> names.of(vote.person) to vote.choices.split(',').mapNotNull(String::toIntOrNull) }
    val voters = poll.options.indices.map { i -> votes.filter { i in it.second }.map { it.first } }
    val most = voters.maxOf { it.size }
    VotesUi(row.body, poll.ended, poll.options.mapIndexed { i, text -> VotesUi.Option(text, voters[i], leads = most > 0 && voters[i].size == most) }, row.outgoing && !poll.ended)
}

class VotesPage(parts: Parts, private val message: Long) : Page(parts) {
    private val ui = parts.votes(message).held()

    override suspend fun ready() {
        ui.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val now by ui.collectAsStateWithLifecycle()
        val ask = rememberAsk()
        val votes = now ?: return
        val question = parts.words.text(R.string.ask_end_poll)
        val end = parts.words.text(R.string.end)
        VotesScreen(votes, { nav.back() }, { nav.open(VotersPage(parts, message, it)) }) {
            ask(question, end, votes.question) {
                parts.app.scope.launch { parts.engine.chatting.closePoll(message) }
                nav.back()
            }
        }
    }
}

class VotersPage(parts: Parts, message: Long, option: Int) : Page(parts) {
    private val ui = parts.votes(message).map { it?.options?.getOrNull(option) }.held()

    override suspend fun ready() {
        ui.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val now by ui.collectAsStateWithLifecycle()
        VotersScreen(now ?: return) { nav.back() }
    }
}

class NewPollPage(parts: Parts, private val chat: ChatPage) : Page(parts) {
    @Composable
    override fun Show() = NewPollScreen({ nav.back() }) { question, options, several ->
        parts.app.scope.launch { parts.engine.chatting.askPoll(chat.chat, question, options, several) }
        nav.backTo(chat)
    }
}
