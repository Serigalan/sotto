// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.pages

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import com.serigalan.sotto.Parts
import com.serigalan.sotto.core.LOAD_AT_ONCE
import com.serigalan.sotto.core.LONG_TEXT
import com.serigalan.sotto.core.NewFile
import com.serigalan.sotto.core.chatWith
import com.serigalan.sotto.device.VoiceRecorder
import com.serigalan.sotto.device.bytes
import com.serigalan.sotto.model.AttachmentKind
import com.serigalan.sotto.model.AttachmentState
import com.serigalan.sotto.ui.Entry
import com.serigalan.sotto.ui.Place
import com.serigalan.sotto.ui.PlayingUi
import com.serigalan.sotto.ui.Presence
import com.serigalan.sotto.ui.R
import com.serigalan.sotto.ui.WebContent
import com.serigalan.sotto.ui.geo
import com.serigalan.sotto.words.personOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Everything in a conversation that is more than text: files, voice notes, votes, cards and places. */
internal class ChatMedia(private val parts: Parts, private val chat: Long, private val scope: CoroutineScope) {
    private val chatting get() = parts.engine.chatting
    private fun say(text: Int) = parts.nav.say(parts.words.text(text))

    private val asked = HashSet<Long>()

    /** Loads what came into view and is small enough not to be asked about, such as the photos of a history. */
    fun loadShown(entries: List<Entry>) {
        val wanted = entries.asSequence().filterIsInstance<Entry.Message>().map { it.message }
            .flatMap { m -> m.photos.filter { it.presence == Presence.OFFERED }.map { it.id } + listOfNotNull(m.voice?.takeIf { it.presence == Presence.OFFERED }?.id) }
            .filter(asked::add).toList()
        parts.app.scope.launch {
            // The rest of a long text is not shown as a file, so it is looked for here.
            val texts = parts.store.read { attachmentQueries.offeredIn(chat, LONG_TEXT).executeAsList() }.filter(asked::add)
            for (id in texts + wanted) if ((parts.file(id)?.size ?: Long.MAX_VALUE) <= LOAD_AT_ONCE) chatting.load(id)
        }
    }

    /** Has the pictures at hand that will be seen first, so that the chat is drawn with them at once. */
    suspend fun prepare(entries: List<Entry>) {
        val wide = (246 * parts.app.resources.displayMetrics.density).toInt()
        for (entry in entries.take(8)) if (entry is Entry.Message) {
            val photos = entry.message.photos.filter { it.presence == Presence.HERE }
            for (photo in photos) parts.pictures.load(photo.id, if (photos.size == 1) wide else (240 * parts.app.resources.displayMetrics.density).toInt() / 2)
        }
    }

    fun load(file: Long) {
        parts.app.scope.launch { chatting.load(file) }
    }

    fun open(file: Long) {
        scope.launch {
            val row = parts.file(file) ?: return@launch
            when (row.state) {
                AttachmentState.HERE -> parts.show(row)
                AttachmentState.OFFERED -> chatting.load(file)
                else -> Unit
            }
        }
    }

    fun once(message: Long) {
        scope.launch {
            val row = parts.store.read { attachmentQueries.of(message).executeAsList().firstOrNull() } ?: return@launch
            when (row.state) {
                AttachmentState.HERE -> parts.nav.open(OncePage(parts, message, row))
                AttachmentState.OFFERED -> chatting.load(row.id)
                else -> Unit
            }
        }
    }

    val playing: Flow<PlayingUi?> = parts.player.playing.map { now ->
        now?.run { PlayingUi(file, parts.words.times.length(at), parts.words.times.length(length), if (length > 0) at.toFloat() / length else 0f, parts.words.speed(speed)) }
    }

    fun play(file: Long) {
        if (parts.player.playing.value?.file == file) return parts.player.stop()
        scope.launch {
            val row = parts.file(file) ?: return@launch
            if (row.state == AttachmentState.HERE) parts.player.play(file, { id -> parts.file(id)?.let { parts.media.bytes(it) } }, ::following)
            else chatting.load(file)
            if (row.state == AttachmentState.HERE) heard(file)
        }
    }

    /** The voice note that comes next in the chat plays by itself. */
    private suspend fun following(file: Long): Long? = parts.store.read {
        val message = attachmentQueries.byId(file).executeAsOneOrNull()?.let { messageQueries.byId(it.message).executeAsOneOrNull() } ?: return@read null
        attachmentQueries.voiceAfter(message.chat, message.sent_at).executeAsOneOrNull()
    }?.also { heard(it) }

    private val heard = HashSet<Long>()

    private fun heard(file: Long) {
        if (heard.add(file)) parts.app.scope.launch { parts.file(file)?.let { chatting.viewed(it.message) } }
    }

    fun vote(message: Long, option: Int) {
        parts.app.scope.launch { chatting.vote(message, option) }
    }

    private suspend fun card(message: Long, card: Int) = parts.store.read { messageQueries.byId(message).executeAsOneOrNull()?.details?.cards?.getOrNull(card) }

    fun write(message: Long, card: Int) {
        scope.launch {
            val chat = card(message, card)?.let { parts.store.write { personOf(it, parts.words)?.let { person -> chatWith(person) } } } ?: return@launch
            parts.nav.open(ChatPage(parts, chat))
        }
    }

    fun keep(message: Long, card: Int) {
        scope.launch { card(message, card)?.let { if (!parts.outside.toPhoneBook(it.name, it.numbers)) say(R.string.no_phone_book) } }
    }

    fun show(place: Place) = try {
        parts.app.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(place.geo())).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        say(R.string.no_map)
    }

    fun link(url: String) = parts.nav.open(pageOf(parts, url) ?: WebPage(parts, WebContent.Address(url)))

    // Voice notes are recorded in place of the line to write in.

    private val length = MutableStateFlow<String?>(null)

    /** How long the voice note is that is being recorded; null when none is. */
    val recording: StateFlow<String?> = length
    private var ticking: Job? = null
    val mayRecord: Boolean get() = parts.app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun record() {
        parts.player.stop()
        if (!mayRecord || !parts.recorder.start()) return say(R.string.no_microphone)
        ticking = scope.launch {
            while (true) {
                length.value = parts.words.times.length(parts.recorder.length)
                delay(1000)
            }
        }
    }

    fun discard() {
        ticking?.cancel()
        length.value = null
        parts.recorder.finish()
    }

    fun sendRecording(answers: Long?) {
        ticking?.cancel()
        length.value = null
        val note = parts.recorder.finish() ?: return
        parts.app.scope.launch {
            val kept = withContext(Dispatchers.IO) { parts.media.keep(note.sound.inputStream()) }
            chatting.write(chat, "", answers = answers, files = listOf(NewFile(kept, AttachmentKind.VOICE, VoiceRecorder.TYPE, duration = note.length)))
        }
    }

    fun close() {
        if (length.value != null) discard()
        parts.player.stop()
    }
}
