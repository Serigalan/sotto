// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.pages

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.util.Log
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.serigalan.sotto.Page
import com.serigalan.sotto.Parts
import com.serigalan.sotto.core.NewFile
import com.serigalan.sotto.core.spelled
import com.serigalan.sotto.device.PictureShelf
import com.serigalan.sotto.model.Details
import com.serigalan.sotto.model.MessageKind
import com.serigalan.sotto.store.Message
import com.serigalan.sotto.store.SottoDb
import com.serigalan.sotto.store.Table
import com.serigalan.sotto.ui.AttachScreen
import com.serigalan.sotto.ui.ForwardScreen
import com.serigalan.sotto.ui.PickUi
import com.serigalan.sotto.ui.PlaceScreen
import com.serigalan.sotto.ui.PlaceUi
import com.serigalan.sotto.ui.R
import com.serigalan.sotto.ui.SendPhotosScreen
import com.serigalan.sotto.ui.SendToScreen
import com.serigalan.sotto.ui.link
import com.serigalan.sotto.words.Names
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What can go along with a message. */
class AttachPage(parts: Parts, private val chat: ChatPage, private val group: Boolean) : Page(parts) {
    @Composable
    override fun Show() {
        val photo = rememberPhotoPicker(parts) { nav.open(SendPhotosPage(parts, chat, it)) }
        val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) sendFiles(it.take(MOST)) }
        AttachScreen(
            group, { nav.back() }, onPhoto = photo, onFile = { files.pick() },
            onPoll = { nav.open(NewPollPage(parts, chat)) }, onPlace = { nav.open(PlacePage(parts, chat)) },
        )
    }

    private fun ManagedActivityResultLauncher<Array<String>, *>.pick() = try {
        launch(arrayOf("*/*"))
    } catch (_: ActivityNotFoundException) {
        nav.say(parts.words.text(R.string.no_picker))
    }

    private fun sendFiles(uris: List<Uri>) {
        nav.backTo(chat)
        parts.app.scope.launch(Dispatchers.IO) {
            for (uri in uris) try {
                val file = parts.outside.file(uri)
                if (file == null) nav.say(parts.words.text(R.string.file_too_large)) else parts.engine.chatting.write(chat.chat, "", files = listOf(file))
            } catch (e: IOException) {
                Log.w("Attach", "cannot read a file", e)
                nav.say(parts.words.text(R.string.cannot_read))
            }
        }
    }
}

/** As many files as Signal's own apps put into one message. */
private const val MOST = 32

/** The photos about to be sent. They are made ready while the user looks at them, or goes for more. */
class SendPhotosPage(parts: Parts, private val chat: ChatPage, uris: List<Uri>) : Page(parts) {
    /** The first of those chosen last, and how many there are altogether. */
    private val shown = MutableStateFlow<ImageBitmap?>(null)
    private val count = MutableStateFlow(0)
    private val made = ArrayList<NewFile>()
    private var making: Job = add(uris, null)

    private fun add(uris: List<Uri>, before: Job?): Job {
        val new = uris.take(MOST - count.value)
        count.update { it + new.size }
        return scope.launch(Dispatchers.IO) {
            before?.join()
            val good = made.size
            for (uri in new) try {
                val file = parts.outside.photo(uri)
                made += file
                if (made.size == good + 1) {
                    val bytes = parts.media.open(file.kept.name, file.kept.key.array, file.kept.size).use { it.readBytes() }
                    shown.value = PictureShelf.decode(bytes, parts.app.resources.displayMetrics.widthPixels)
                }
            } catch (e: Exception) {
                // Whatever this is, it is no picture.
                Log.w("Attach", "cannot read a photo", e)
                count.update { it - 1 }
            }
            if (made.size == good) withContext(Dispatchers.Main) {
                if (made.isEmpty()) nav.back()
                nav.say(parts.words.text(R.string.cannot_read))
            }
        }
    }

    private fun send(text: String, once: Boolean) {
        parts.app.scope.launch {
            making.join()
            parts.engine.chatting.write(chat.chat, text, files = made, viewOnce = once)
        }
        nav.backTo(chat)
    }

    @Composable
    override fun Show() {
        val picture by shown.collectAsStateWithLifecycle()
        val all by count.collectAsStateWithLifecycle()
        val more = rememberPhotoPicker(parts) { making = add(it, making) }
        SendPhotosScreen(picture, all, { nav.back() }, more.takeIf { all < MOST }, ::send)
    }

    // The scope of the page ends with it, but what was chosen is still being made ready.
    override fun close() {
        parts.app.scope.launch {
            making.join()
            super.close()
        }
    }
}

/** Which messages to send on; begins at the one it was chosen on. */
class ForwardPage(parts: Parts, private val chat: ChatPage, private val first: Long) : Page(parts) {
    private val picked = MutableStateFlow(setOf(first))
    private val messages = parts.live(Table.MESSAGE, Table.PERSON) { words ->
        val names = Names(this, words)
        messageQueries.newest(chat.chat, MOST).executeAsList().reversed().filter { it.kind == MessageKind.TEXT && it.viewed == null && it.details.other == null }.map {
            PickUi(it.id, summaryOf(it.id, words, names), "${names.short(it.author)} · ${words.times.full(it.sent_at)}")
        }
    }.held()

    override suspend fun ready() {
        messages.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val now by messages.collectAsStateWithLifecycle()
        val chosen by picked.collectAsStateWithLifecycle()
        val all = now ?: return
        ForwardScreen(all, chosen, all.indexOfFirst { it.id == first }.coerceAtLeast(0), { nav.back() }, { id, on -> picked.update { if (on) it + id else it - id } }) {
            nav.open(ForwardToPage(parts, chat, all.map { it.id }.filter { it in chosen }))
        }
    }

    private companion object {
        const val MOST = 300L
    }
}

/** Lets chats be picked to send something to. */
abstract class SendToPage(parts: Parts) : Page(parts) {
    private val picked = MutableStateFlow(emptySet<Long>())
    private val search = MutableStateFlow("")
    private val chats = combine(parts.chatLines, search) { lines, text ->
        (lines.list + lines.archived).filter { it.title.contains(text.trim(), ignoreCase = true) }.map { PickUi(it.id, it.title, null) }
    }.held()

    protected abstract val title: String
    protected abstract val subtitle: String?
    protected abstract fun send(to: List<Long>)

    override suspend fun ready() {
        chats.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val now by chats.collectAsStateWithLifecycle()
        val chosen by picked.collectAsStateWithLifecycle()
        val text by search.collectAsStateWithLifecycle()
        SendToScreen(title, subtitle, now ?: return, chosen, text, { search.value = it }, { nav.back() }, { id, on -> picked.update { if (on) it + id else it - id } }) { send(picked.value.toList()) }
    }
}

/** Where to send messages on to. */
class ForwardToPage(parts: Parts, private val from: ChatPage, private val messages: List<Long>) : SendToPage(parts) {
    override val title get() = parts.words.text(R.string.forward_to)
    override val subtitle get() = parts.words.count(R.plurals.forward_count, messages.size)

    /** As it reads here: who is mentioned may not be known over there. */
    private fun SottoDb.spell(row: Message): Pair<String, Details> {
        val spelled = spelled(row.body, row.details.styles, row.details.mentions, Names(this, parts.words)::mentioned)
        return spelled.text to Details(styles = spelled.styles, link = row.details.link, cards = row.details.cards)
    }

    override fun send(to: List<Long>) {
        parts.app.scope.launch {
            val missing = parts.engine.chatting.forward(messages, to) { spell(it) }
            nav.say(if (missing == 0) parts.words.text(R.string.forwarded) else parts.words.count(R.plurals.forward_skipped, missing))
        }
        nav.backTo(from)
    }
}

/** Finds out where the phone is, and sends that as a link every device can open. */
class PlacePage(parts: Parts, private val chat: ChatPage) : Page(parts) {
    private val ui = MutableStateFlow<PlaceUi>(PlaceUi.Searching(0))
    private var finding: Job? = null

    private fun find() {
        finding?.cancel()
        finding = scope.launch { parts.places.find().collect { ui.value = it } }
    }

    @Composable
    override fun Show() {
        val now by ui.collectAsStateWithLifecycle()
        val context = LocalContext.current
        val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { find() }
        val begin = { if (parts.places.allowed) find() else ask.launch(Manifest.permission.ACCESS_FINE_LOCATION) }
        LaunchedEffect(Unit) { if (finding == null) begin() }
        PlaceScreen(now, { nav.back() }, { place ->
            parts.app.scope.launch { parts.engine.chatting.write(chat.chat, place.link()) }
            nav.backTo(chat)
        }, begin) { context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
    }
}
