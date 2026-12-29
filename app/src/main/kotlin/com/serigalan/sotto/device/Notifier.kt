// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.device

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.util.Log
import com.serigalan.sotto.App
import com.serigalan.sotto.MainActivity
import com.serigalan.sotto.R
import com.serigalan.sotto.core.CallSignals
import com.serigalan.sotto.core.Calling
import com.serigalan.sotto.core.LONG_TEXT
import com.serigalan.sotto.core.Notices
import com.serigalan.sotto.core.Sender
import com.serigalan.sotto.model.Event
import com.serigalan.sotto.model.MessageKind
import com.serigalan.sotto.store.SottoDb
import com.serigalan.sotto.store.Store
import com.serigalan.sotto.ui.NotifyKind
import com.serigalan.sotto.ui.NotifyUi
import com.serigalan.sotto.ui.R as Texts
import com.serigalan.sotto.ui.Shown
import com.serigalan.sotto.words.Names
import com.serigalan.sotto.words.Words
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Tells of what came in: with a notification for each chat, unless the chat is open or silenced. */
class Notifier(
    private val app: App, private val store: Store, private val words: Words, private val scope: CoroutineScope,
    /** How the user wants to be told. */
    private val chosen: (NotifyKind) -> NotifyUi,
    /** Removes the files of messages that are gone. */
    private val sweep: () -> Unit,
    /** Whoever has to know of what other phones say about calls. */
    private val calling: () -> Calling,
) : Notices {
    private val manager = app.getSystemService(NotificationManager::class.java)
    val alerts = Alerts(app)

    /** The chat on the display, which needs no notification. */
    @Volatile var open: Long? = null
        set(value) {
            field = value
            if (value != null) manager.cancel(TAG, value.toInt())
        }

    /** Something new in a chat, and whether it is to be heard. */
    private class Arrival(val chat: Long, val aloud: Boolean)

    private val arrivals = Channel<Arrival>(Channel.UNLIMITED)

    init {
        scope.launch {
            while (true) {
                // What arrives together, as after a time without a connection, is told of together.
                val all = arrayListOf(arrivals.receive())
                delay(TOGETHER)
                while (true) all += arrivals.tryReceive().getOrNull() ?: break
                for ((chat, news) in all.groupBy { it.chat }) show(chat, aloud = news.any { it.aloud })
            }
        }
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
            // For a call that was missed the phone has rung already, unless that is not wanted.
            arrivals.send(Arrival(row.chat, aloud = row.details.event !is Event.Call))
        }
    }

    private class Said(val who: String, val key: String, val text: String, val at: Long)

    /** What a notification about a chat is made of; null when there is nothing to tell. */
    private class News(val title: String, val kind: NotifyKind, val said: List<Said>)

    private fun SottoDb.news(chat: Long): News? {
        val row = chatQueries.row(chat).executeAsOneOrNull() ?: return null
        if (row.muted_until > app.clock.now()) return null
        val names = Names(this, words)
        val title = names.chat(row.person, row.title)
        val said = messageQueries.newest(chat, MOST).executeAsList().filter { it.unread }.reversed().map {
            val file = attachmentQueries.of(it.id).executeAsList().firstOrNull { it.content_type != LONG_TEXT }?.kind
            Said(if (it.kind == MessageKind.EVENT) title else names.of(it.author), it.author.toString(), words.summary(it.kind, it.body, it.details, file, it.viewed != null, names), it.sent_at)
        }
        return if (said.isEmpty()) null else News(title, if (row.grp != null) NotifyKind.GROUP_MESSAGES else NotifyKind.MESSAGES, said)
    }

    /** Shows what is unread in a chat, or takes the notification away when nothing is. */
    private suspend fun show(chat: Long, aloud: Boolean) {
        if (open == chat && app.inView.value) return
        val news = store.read { news(chat) }
        val its = news?.let { chosen(it.kind) }
        if (news == null || its == null || !its.on) return manager.cancel(TAG, chat.toInt())
        val open = PendingIntent.getActivity(app, chat.toInt(), MainActivity.toChat(app, chat), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val count = if (news.said.size == 1) words.text(Texts.string.one_new_message) else words.text(Texts.string.new_messages_count, news.said.size)
        val notification = Notification.Builder(app, Channels.forMessages(app, news.kind, its.sound)).setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(open).setAutoCancel(true).setCategory(Notification.CATEGORY_MESSAGE)
            .setWhen(news.said.last().at).setShowWhen(true).setOnlyAlertOnce(!aloud)
        when (its.shown) {
            Shown.NAME_AND_TEXT -> notification.setStyle(conversation(news))
            Shown.NAME -> notification.setContentTitle(news.title).setContentText(count)
            Shown.NOTHING -> notification.setContentTitle(words.text(Texts.string.sotto)).setContentText(count)
        }
        // As a part of a group whose summary alone would be heard, it makes no sound, however its channel is set.
        if (!aloud) notification.setGroup(QUIET).setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY)
        manager.notify(TAG, chat.toInt(), notification.build())
        if (aloud) alerts.vibrateFor(news.kind, its)
    }

    private fun conversation(news: News) = Notification.MessagingStyle(Person.Builder().setName(words.text(Texts.string.you)).build()).apply {
        if (news.kind == NotifyKind.GROUP_MESSAGES) setGroupConversation(true).setConversationTitle(news.title)
        for (said in news.said) addMessage(said.text, said.at, Person.Builder().setName(said.who).setKey(said.key).build())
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

    override fun calling(from: Sender, person: Long, signals: CallSignals, waited: Long) = calling().received(from, person, signals, waited)
    override fun groupCall(chat: Long, era: String?) = calling().groupCalled(chat)
    override fun filesGone() = sweep()

    override fun failed(error: Exception) {
        Log.e("Sotto", "failed", error)
    }

    private companion object {
        const val TAG = "chat"
        const val QUIET = "quiet"
        const val MOST = 12L
        const val WRITES = 15_000L
        const val TOGETHER = 400L

        /** Seconds from which on a message counts as late. */
        const val LATE = 60L
    }
}
