// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.pages

import android.Manifest
import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import com.serigalan.kompakt.kit.Ask
import com.serigalan.kompakt.kit.rememberAsk
import com.serigalan.sotto.CallActivity
import com.serigalan.sotto.Page
import com.serigalan.sotto.Parts
import com.serigalan.sotto.core.GroupEdit
import com.serigalan.sotto.core.Partner
import com.serigalan.sotto.core.RequestAnswered
import com.serigalan.sotto.core.marked
import com.serigalan.sotto.model.Details
import com.serigalan.sotto.model.Mention
import com.serigalan.sotto.store.Table
import com.serigalan.sotto.ui.ChatActions
import com.serigalan.sotto.ui.ChatPlace
import com.serigalan.sotto.ui.ChatScreen
import com.serigalan.sotto.ui.ChatUi
import com.serigalan.sotto.ui.ComposerState
import com.serigalan.sotto.ui.Entry
import com.serigalan.sotto.ui.Foot
import com.serigalan.sotto.ui.Place
import com.serigalan.sotto.ui.R
import com.serigalan.sotto.words.Answers
import com.serigalan.sotto.words.Names
import com.serigalan.sotto.words.conversation
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A conversation; it opens at what is new, or [at] a message that was looked for. */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class ChatPage(parts: Parts, val chat: Long, private val at: Long? = null) : Page(parts) {
    /** How much of the chat is loaded, and above which message the line for what is new stands. */
    private data class View(val count: Int, val firstNew: Long?)

    private val view = MutableStateFlow(View(FIRST, null))
    private val composer = ComposerState()
    private val place = ChatPlace()
    private val chatting get() = parts.engine.chatting

    /** Messages that come while the chat is open are not new to whoever looks at it. */
    private var looking = false

    private val writers = parts.notifier.writers(chat).flatMapLatest { people ->
        parts.live(Table.PERSON) { words ->
            when {
                people.isEmpty() -> null
                chatQueries.byId(chat).executeAsOneOrNull()?.grp == null -> words.text(R.string.writing)
                people.size == 1 -> words.text(R.string.writing_by, Names(this, words).short(people.single()))
                else -> words.text(R.string.writing_several)
            }
        }
    }

    private val media = ChatMedia(parts, chat, scope)
    private val said = combine(
        view.flatMapLatest { (count, firstNew) ->
            parts.live(Table.CHAT, Table.MESSAGE, Table.PERSON, Table.GRP, Table.MEMBER, Table.REACTION, Table.ATTACHMENT) { conversation(chat, count, firstNew, it) }
        },
        writers, parts.choices,
    ) { ui, writers, choices -> ui?.copy(subtitle = writers ?: ui.subtitle, large = choices.large, enterSends = choices.enterSends) }

    /** Who is in the call of this group, as long as we are not. */
    private val inCall = parts.live(Table.CHAT) { chatQueries.byId(chat).executeAsOneOrNull()?.grp }.flatMapLatest { group ->
        combine(parts.calling.running, parts.calling.call) { all, call -> all[group]?.takeIf { call == null || call.over || call.partner != Partner.Group(group!!) } }
    }.distinctUntilChanged().flatMapLatest { running ->
        parts.live(Table.PERSON) { words -> running?.people?.distinct()?.joinToString(", ", transform = Names(this, words)::short) }
    }

    private val ui = combine(said, media.playing, media.recording, inCall) { ui, playing, recording, inCall ->
        ui?.copy(playing = playing, foot = if (recording != null) Foot.Recording(recording) else ui.foot, canAttach = true, running = inCall)
    }.held()

    init {
        // Kept while it is written, so that it is not lost when the app ends.
        scope.launch { snapshotFlow { composer.text to composer.about }.drop(1).debounce(1_500).collect { keepDraft() } }
        scope.launch {
            snapshotFlow { composer.text }.drop(1).collectLatest { text ->
                if (text.isNotEmpty()) parts.engine.typist.writes(chat)
                delay(3_000)
                parts.engine.typist.rests(chat)
            }
        }
    }

    override suspend fun ready() {
        parts.store.read { chatQueries.byId(chat).executeAsOneOrNull()?.draft }?.let { composer.set(it) }
        lookAtNew()
        if (at != null) goTo(at).join()
        media.prepare(ui.filterNotNull().first().entries)
    }

    /** Goes to the first unread message, if there is one, and draws the line above it. */
    private suspend fun lookAtNew() {
        looking = true
        val (first, after) = parts.store.read {
            val first = messageQueries.firstUnread(chat).executeAsOneOrNull() ?: return@read null
            first.id to messageQueries.newerThan(chat, first.sent_at).executeAsOne().toInt()
        } ?: return
        view.update { View(maxOf(it.count, after + MARGIN), first) }
        place.show(Entry.Unread.key)
    }

    private fun keepDraft() {
        // A message that is being changed is no draft.
        val text = if (composer.about is ComposerState.About.Edit) "" else composer.text
        parts.app.scope.launch { chatting.saveDraft(chat, text) }
    }

    override fun close() {
        if (composer.text.isNotBlank()) keepDraft()
        media.close()
        super.close()
    }

    fun answer(message: Long) {
        scope.launch {
            val quote = parts.store.read { quoteOf(message, parts.words) } ?: return@launch
            composer.about = ComposerState.About.Answer(message, quote)
        }
    }

    fun edit(message: Long) {
        scope.launch {
            val (text, named) = parts.store.read { writtenAs(message, parts.words) } ?: return@launch
            composer.set(text, named)
            composer.about = ComposerState.About.Edit(message)
        }
    }

    /** Goes to a message, loading as much of the chat as that takes. */
    fun goTo(message: Long): Job = scope.launch {
        val after = parts.store.read {
            val row = messageQueries.byId(message).executeAsOneOrNull()?.takeIf { it.chat == chat } ?: return@read null
            messageQueries.newerThan(chat, row.sent_at).executeAsOne().toInt()
        } ?: return@launch nav.say(parts.words.text(R.string.message_gone))
        place.show(message)
        view.update { it.copy(count = maxOf(it.count, after + MARGIN)) }
    }

    private fun send() {
        val text = composer.text
        if (text.isBlank()) return
        val named = composer.finished(ui.value?.members.orEmpty()).map { Mention(it.start, it.end - it.start, it.person) }
        val about = composer.about
        composer.set("")
        composer.about = null
        parts.app.scope.launch {
            parts.engine.typist.rests(chat, sent = true)
            val (body, mentions) = marked(text, named)
            val details = Details(mentions = mentions)
            when (about) {
                is ComposerState.About.Edit -> chatting.edit(about.message, body, details)
                is ComposerState.About.Answer -> chatting.write(chat, body, details, about.message)
                null -> chatting.write(chat, body, details)
            }
        }
    }

    /** Whether an answer that needs the server is under way. */
    private var answering = false

    /** An answer to whoever wrote or invited us. Whoever does not want a group also leaves it. */
    private fun answer(answer: Answers) {
        if (answering) return
        answering = true
        scope.launch {
            val trouble = parts.through {
                val group = parts.store.read { chatQueries.byId(chat).executeAsOne().grp }
                val edit = when (answer) {
                    Answers.JOIN -> GroupEdit.AcceptInvitation
                    Answers.DECLINE, Answers.WITHDRAW -> GroupEdit.Withdraw
                    Answers.BLOCK, Answers.DELETE -> GroupEdit.Leave()
                    Answers.ACCEPT, Answers.UNBLOCK -> null
                }
                val trouble = if (group != null && edit != null) parts.groups.edit(group, edit).trouble(parts.words) else null
                if (trouble == null) when (answer) {
                    Answers.ACCEPT, Answers.JOIN -> chatting.answer(chat, RequestAnswered.Answer.ACCEPT)
                    Answers.BLOCK -> chatting.answer(chat, RequestAnswered.Answer.BLOCK)
                    Answers.DELETE -> chatting.answer(chat, RequestAnswered.Answer.DELETE)
                    Answers.DECLINE, Answers.WITHDRAW -> chatting.clear(chat)
                    Answers.UNBLOCK -> chatting.block(chat, false)
                }
                trouble
            }
            answering = false
            if (trouble != null) nav.say(trouble)
            else if (answer !in setOf(Answers.ACCEPT, Answers.JOIN, Answers.UNBLOCK)) nav.back()
        }
    }

    // Set while the page is shown: only an activity can ask for something, or show a question.
    private var askForMicrophone: () -> Unit = {}
    private var ask: Ask? = null
    private var openCall: () -> Unit = {}

    /** What the microphone is wanted for. */
    private var withMicrophone: () -> Unit = {}

    private fun use(what: () -> Unit) {
        withMicrophone = what
        if (media.mayRecord) what() else askForMicrophone()
    }

    /** A call disturbs others, so a tap is not enough. */
    private fun askToCall() {
        val words = parts.words
        val now = ui.value ?: return
        val group = now.members.isNotEmpty()
        when {
            parts.calling.call.value?.over == false -> nav.say(words.text(R.string.call_already))
            now.running != null -> ask?.invoke(words.text(R.string.ask_join_call), words.text(R.string.join), now.running) { use(::call) }
            group -> ask?.invoke(words.text(R.string.ask_group_call), words.text(R.string.call), words.text(R.string.ask_group_call_text)) { use(::call) }
            else -> ask?.invoke(words.text(R.string.ask_call, now.title), words.text(R.string.call)) { use(::call) }
        }
    }

    private fun call() {
        scope.launch {
            val row = parts.store.read { chatQueries.byId(chat).executeAsOne() }
            row.grp?.let(parts.calling::join) ?: row.person?.let(parts.calling::call)
            openCall()
        }
    }

    /** What cannot be taken back is asked about. */
    private fun askFirst(answer: Answers) {
        val words = parts.words
        val name = ui.value?.title.orEmpty()
        val (question, label) = when (answer) {
            Answers.BLOCK -> words.text(R.string.ask_block, name) to R.string.block
            Answers.DELETE -> words.text(R.string.ask_delete_chat) to R.string.delete
            Answers.DECLINE -> words.text(R.string.ask_decline_invite) to R.string.group_decline
            else -> return answer(answer)
        }
        ask?.invoke(question, words.text(label)) { answer(answer) }
    }

    private val on = object : ChatActions() {
        override fun back() {
            nav.back()
        }

        override fun details() = nav.open(ChatDetailsPage(parts, chat))
        override fun message(message: Long) = nav.open(MessagePage(parts, this@ChatPage, message))
        override fun reactions(message: Long) = nav.open(ReactionsPage(parts, message))
        override fun older() = view.update { if (it.count > MOST) it else it.copy(count = it.count + MORE) }
        override fun attach() = nav.open(AttachPage(parts, this@ChatPage, group = ui.value?.members?.isNotEmpty() == true))
        override fun link(url: String) = media.link(url)
        override fun load(file: Long) = media.load(file)
        override fun photo(file: Long) = nav.open(PhotoPage(parts, file))
        override fun file(file: Long) = media.open(file)
        override fun once(message: Long) = media.once(message)
        override fun play(file: Long) = media.play(file)
        override fun speed() = parts.player.faster()
        override fun vote(message: Long, option: Int) = media.vote(message, option)
        override fun votes(message: Long) = nav.open(VotesPage(parts, message))
        override fun write(message: Long, card: Int) = media.write(message, card)
        override fun keep(message: Long, card: Int) = media.keep(message, card)
        override fun place(place: Place) = media.show(place)
        override fun record() = use(media::record)
        override fun call() = askToCall()
        override fun discard() = media.discard()

        override fun send() {
            if (media.recording.value == null) return this@ChatPage.send()
            media.sendRecording((composer.about as? ComposerState.About.Answer)?.message)
            composer.about = null
        }

        override fun notAbout() {
            if (composer.about is ComposerState.About.Edit) composer.set("")
            composer.about = null
        }

        override fun again(message: Long) {
            parts.app.scope.launch { chatting.sendAgain(message) }
        }

        override fun quoted(message: Long) {
            scope.launch {
                val quoted = parts.store.read { quotedBy(message) }
                if (quoted != null) goTo(quoted) else nav.say(parts.words.text(R.string.message_gone))
            }
        }

        override fun answer(id: String) = askFirst(Answers.valueOf(id))
    }

    @Composable
    override fun Show() {
        val now by ui.collectAsStateWithLifecycle()
        val shown: ChatUi = now ?: return
        val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) withMicrophone() }
        val activity = LocalContext.current as Activity
        openCall = { activity.startActivity(CallActivity.open(activity)) }
        askForMicrophone = { microphone.launch(Manifest.permission.RECORD_AUDIO) }
        ask = rememberAsk()
        ChatScreen(shown, place, composer, on)
        val seen = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value.isAtLeast(Lifecycle.State.RESUMED)
        DisposableEffect(seen) {
            if (seen) parts.notifier.open = chat
            onDispose {
                if (parts.notifier.open == chat) parts.notifier.open = null
                looking = false
            }
        }
        LaunchedEffect(seen, shown.entries.firstOrNull()?.key) {
            if (!seen) return@LaunchedEffect
            if (!looking) lookAtNew()
            chatting.read(chat)
        }
        LaunchedEffect(shown.entries) { media.loadShown(shown.entries) }
        LaunchedEffect(shown.running != null) {
            // Whoever leaves such a call without a word is only noticed by looking.
            val group = parts.store.read { chatQueries.byId(chat).executeAsOneOrNull()?.grp }
            while (group != null && shown.running != null) {
                delay(60_000)
                parts.calling.look(group)
            }
        }
    }

    private companion object {
        const val FIRST = 40
        const val MORE = 60

        /** What is loaded beyond the message that is gone to. */
        const val MARGIN = 20
        const val MOST = 20_000
    }
}
