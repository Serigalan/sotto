// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.device

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import com.serigalan.sotto.App
import com.serigalan.sotto.MainActivity
import com.serigalan.sotto.R
import com.serigalan.sotto.core.CallSignals
import com.serigalan.sotto.core.Notices
import com.serigalan.sotto.core.Sender
import com.serigalan.sotto.model.MessageKind
import com.serigalan.sotto.store.Store
import com.serigalan.sotto.ui.R as Texts
import com.serigalan.sotto.words.Names
import com.serigalan.sotto.words.Words
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Tells of what came in: with a notification for each chat, unless the chat is open or silenced. */
class Notifier(private val app: App, private val store: Store, private val words: Words, private val scope: CoroutineScope) : Notices {
    private val manager = app.getSystemService(NotificationManager::class.java)

    /** The chat on the display, which needs no notification. */
    @Volatile var open: Long? = null
        set(value) {
            field = value
            if (value != null) manager.cancel(TAG, value.toInt())
        }

    /** Who is writing in which chat just now, and until when that holds if nothing more is heard. */
    private val writing = MutableStateFlow<Map<Pair<Long, Long>, Long>>(emptyMap())

    fun writers(chat: Long): Flow<Set<Long>> = writing.map { all -> all.keys.filter { it.first == chat }.mapTo(HashSet()) { it.second } }.distinctUntilChanged()

    override fun arrived(message: Long) {
        scope.launch {
            val row = store.read { messageQueries.byId(message).executeAsOneOrNull() } ?: return@launch
            typing(row.chat, row.author, started = false)
            val late = (row.received_at - row.sent_at) / 1000
            if (late >= LATE) app.journal.note(Happened.LATE, late)
            show(row.chat, aloud = true)
        }
    }

    /** Shows what is unread in a chat, or takes the notification away when nothing is. */
    private suspend fun show(chat: Long, aloud: Boolean) {
        if (open == chat && app.inView.value) return
        class Said(val who: String, val key: String, val text: String, val at: Long)

        class News(val title: String, val group: Boolean, val said: List<Said>)

        val news = store.read {
            val row = chatQueries.row(chat).executeAsOneOrNull() ?: return@read null
            if (row.muted_until > app.clock.now()) return@read null
            val names = Names(this, words)
            val unread = messageQueries.newest(chat, MOST).executeAsList().filter { it.unread }.reversed()
            News(names.chat(row.person, row.title), row.grp != null, unread.map {
                val file = attachmentQueries.of(it.id).executeAsList().firstOrNull()?.kind
                val text = words.summary(it.kind, it.body, it.details, file, it.viewed != null, names)
                Said(if (it.kind == MessageKind.EVENT) names.chat(row.person, row.title) else names.of(it.author), it.author.toString(), text, it.sent_at)
            })
        }
        if (news == null || news.said.isEmpty()) return manager.cancel(TAG, chat.toInt())
        val style = Notification.MessagingStyle(Person.Builder().setName(words.text(Texts.string.you)).build())
        if (news.group) style.setGroupConversation(true).setConversationTitle(news.title)
        for (said in news.said) style.addMessage(said.text, said.at, Person.Builder().setName(said.who).setKey(said.key).build())
        val open = PendingIntent.getActivity(app, chat.toInt(), MainActivity.toChat(app, chat), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = Notification.Builder(app, if (news.group) Channels.GROUPS else Channels.PRIVATE)
            .setSmallIcon(R.drawable.ic_notification).setStyle(style).setContentIntent(open).setAutoCancel(true)
            .setCategory(Notification.CATEGORY_MESSAGE).setWhen(news.said.last().at).setShowWhen(true).setOnlyAlertOnce(!aloud)
            .build()
        manager.notify(TAG, chat.toInt(), notification)
    }

    override fun readElsewhere(chat: Long) {
        scope.launch { show(chat, aloud = false) }
    }

    override fun typing(chat: Long, person: Long, started: Boolean) {
        val who = chat to person
        val until = app.clock.now() + WRITES
        writing.update { if (started) it + (who to until) else it - who }
        // Whoever goes offline while writing does not say that they stopped.
        if (started) scope.launch {
            delay(WRITES)
            writing.update { if (it[who] == until) it - who else it }
        }
    }

    override fun calling(from: Sender, person: Long, signals: CallSignals, sentAt: Long, serverAt: Long) = Unit
    override fun groupCall(chat: Long, era: String?) = Unit
    override fun filesGone() = Unit

    private companion object {
        const val TAG = "chat"
        const val MOST = 12L
        const val WRITES = 15_000L

        /** Seconds from which on a message counts as late. */
        const val LATE = 60L
    }
}
