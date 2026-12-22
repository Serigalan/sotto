// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.pages

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.serigalan.sotto.Page
import com.serigalan.sotto.Parts
import com.serigalan.sotto.core.LONG_TEXT
import com.serigalan.sotto.core.spelled
import com.serigalan.sotto.model.AttachmentState
import com.serigalan.sotto.model.MessageKind
import com.serigalan.sotto.model.MessageState
import com.serigalan.sotto.model.Role
import com.serigalan.sotto.store.Message
import com.serigalan.sotto.store.SottoDb
import com.serigalan.sotto.store.Table
import com.serigalan.sotto.ui.DeleteMessageScreen
import com.serigalan.sotto.ui.FactUi
import com.serigalan.sotto.ui.MessageInfoScreen
import com.serigalan.sotto.ui.MessageInfoUi
import com.serigalan.sotto.ui.MessageMenuActions
import com.serigalan.sotto.ui.MessageMenuScreen
import com.serigalan.sotto.ui.MessageMenuUi
import com.serigalan.sotto.ui.R
import com.serigalan.sotto.ui.ReactionsScreen
import com.serigalan.sotto.ui.RecipientsScreen
import com.serigalan.sotto.words.Names
import com.serigalan.sotto.words.Words
import com.serigalan.sotto.words.counted
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Signal's apps change and take back messages of others for a day. */
private const val A_DAY = 24 * 3_600_000L

/** The first file of a message that is on the phone. */
private fun SottoDb.file(message: Long): Long? =
    attachmentQueries.of(message).executeAsList().firstOrNull { it.state == AttachmentState.HERE && it.content_type != LONG_TEXT }?.id

/** What can be done with a message. */
class MessagePage(parts: Parts, private val chat: ChatPage, private val message: Long) : Page(parts) {
    private val ui = parts.live(Table.MESSAGE, Table.REACTION, Table.PERSON, Table.ATTACHMENT) { words -> menu(words) }.held()

    private fun SottoDb.menu(words: Words): MessageMenuUi? {
        val row = messageQueries.byId(message).executeAsOneOrNull() ?: return null
        val names = Names(this, words)
        val reactions = messageQueries.reactions(message).executeAsList()
        val state = if (row.outgoing) words.text(stateOf(row.state)) else null
        val said = row.kind != MessageKind.EVENT
        return MessageMenuUi(
            preview = summaryOf(message, words, names),
            subtitle = listOfNotNull(words.times.full(row.sent_at), state).joinToString(" · "),
            mine = reactions.find { it.person == names.self }?.emoji,
            canAnswer = said && row.state != MessageState.FAILED,
            canEdit = row.outgoing && row.kind == MessageKind.TEXT && row.body.isNotEmpty() && row.viewed == null && row.isFresh() && row.state != MessageState.FAILED,
            canCopy = row.body.isNotEmpty(),
            canSendAgain = row.state == MessageState.FAILED,
            canForward = row.kind == MessageKind.TEXT && row.viewed == null && row.details.other == null,
            hasFile = row.viewed == null && file(message) != null,
            reactions = counted(reactions.map { it.emoji }).joinToString("  ").ifEmpty { null },
        )
    }

    private fun Message.isFresh() = parts.app.clock.now() - sent_at < A_DAY

    override suspend fun ready() {
        ui.filterNotNull().first()
    }

    private val on = object : MessageMenuActions() {
        override fun back() {
            nav.back()
        }

        private fun then(what: suspend () -> Unit) {
            parts.app.scope.launch { what() }
            nav.back()
        }

        override fun react(emoji: String) = then { parts.engine.chatting.react(message, emoji) }
        override fun sendAgain() = then { parts.engine.chatting.sendAgain(message) }

        override fun answer() {
            chat.answer(message)
            nav.back()
        }

        override fun edit() {
            chat.edit(message)
            nav.back()
        }

        override fun copy() {
            scope.launch {
                val text = parts.store.read {
                    messageQueries.byId(message).executeAsOneOrNull()?.let { spelled(it.body, emptyList(), it.details.mentions, Names(this, parts.words)::mentioned).text }
                }
                if (text != null) parts.app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(null, text))
                nav.back()
                nav.say(parts.words.text(R.string.copied))
            }
        }

        override fun forward() = nav.open(ForwardPage(parts, chat, message))

        override fun file() {
            scope.launch { parts.store.read { file(message) }?.let { nav.open(FilePage(parts, it)) } }
        }

        override fun reactions() = nav.open(ReactionsPage(parts, message))
        override fun info() = nav.open(MessageInfoPage(parts, message))
        override fun delete() = nav.open(DeletePage(parts, chat, message))
    }

    @Composable
    override fun Show() {
        val now by ui.collectAsStateWithLifecycle()
        MessageMenuScreen(now ?: return, on)
    }
}

private fun stateOf(state: MessageState): Int = when (state) {
    MessageState.WAITING -> R.string.waiting
    MessageState.SENT, MessageState.RECEIVED -> R.string.sent
    MessageState.DELIVERED -> R.string.delivered
    MessageState.READ -> R.string.read
    MessageState.FAILED -> R.string.not_sent
}

class DeletePage(parts: Parts, private val chat: ChatPage, private val message: Long) : Page(parts) {
    /** Our own for a day, and as an admin of a group those of the others. */
    private val everyone = parts.live(Table.MESSAGE) {
        val row = messageQueries.byId(message).executeAsOneOrNull() ?: return@live false
        val group = chatQueries.byId(row.chat).executeAsOne().grp
        val admin = group != null && grpQueries.roleOf(group, Names(this, it).self).executeAsOneOrNull() == Role.ADMIN
        row.kind != MessageKind.EVENT && (row.outgoing || admin) && parts.app.clock.now() - row.sent_at < A_DAY
    }.held()

    override suspend fun ready() {
        everyone.filterNotNull().first()
    }

    private fun then(what: suspend () -> Unit) {
        parts.app.scope.launch { what() }
        nav.backTo(chat)
    }

    @Composable
    override fun Show() {
        val now by everyone.collectAsStateWithLifecycle()
        DeleteMessageScreen(
            now ?: return, { nav.back() },
            onForMe = { then { parts.engine.chatting.deleteForMe(message) } },
            onForEveryone = { then { parts.engine.chatting.deleteForEveryone(message) } },
        )
    }
}

class MessageInfoPage(parts: Parts, private val message: Long) : Page(parts) {
    private val ui = parts.live(Table.MESSAGE, Table.DELIVERY) { words ->
        val row = messageQueries.byId(message).executeAsOneOrNull() ?: return@live null
        val times = words.times
        val deliveries = messageQueries.deliveries(message).executeAsList()
        val group = chatQueries.byId(row.chat).executeAsOne().grp != null
        val facts = buildList {
            add(FactUi(words.text(R.string.sent), times.full(row.sent_at)))
            if (!row.outgoing) add(FactUi(words.text(R.string.received), times.full(row.received_at)))
            row.edited_at?.let { add(FactUi(words.text(R.string.edited), times.full(it))) }
            if (!group) deliveries.singleOrNull()?.let { one ->
                one.delivered_at?.let { add(FactUi(words.text(R.string.delivered), times.full(it))) }
                one.read_at?.let { add(FactUi(words.text(R.string.read), times.full(it))) }
            }
        }
        MessageInfoUi(facts, deliveries.size.takeIf { group && it > 0 }?.let { words.text(R.string.people_count, it) })
    }.held()

    override suspend fun ready() {
        ui.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val now by ui.collectAsStateWithLifecycle()
        MessageInfoScreen(now ?: return, { nav.back() }) { nav.open(RecipientsPage(parts, message)) }
    }
}

class RecipientsPage(parts: Parts, private val message: Long) : Page(parts) {
    private val people = parts.live(Table.DELIVERY, Table.PERSON) { words ->
        val names = Names(this, words)
        messageQueries.deliveries(message).executeAsList().map { one ->
            val read = one.read_at
            val delivered = one.delivered_at
            FactUi(
                names.of(one.person),
                when {
                    read != null -> words.text(R.string.read_at, words.times.full(read))
                    delivered != null -> words.text(R.string.delivered_at, words.times.full(delivered))
                    one.state == MessageState.FAILED -> words.text(R.string.not_sent)
                    else -> words.text(R.string.not_delivered)
                },
            )
        }
    }.held()

    override suspend fun ready() {
        people.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val now by people.collectAsStateWithLifecycle()
        RecipientsScreen(now ?: return) { nav.back() }
    }
}

class ReactionsPage(parts: Parts, private val message: Long) : Page(parts) {
    private val reactions = parts.live(Table.REACTION, Table.PERSON) { words ->
        val names = Names(this, words)
        messageQueries.reactions(message).executeAsList().map { FactUi(names.of(it.person), it.emoji) }
    }.held()

    override suspend fun ready() {
        reactions.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val now by reactions.collectAsStateWithLifecycle()
        ReactionsScreen(now ?: return) { nav.back() }
    }
}
