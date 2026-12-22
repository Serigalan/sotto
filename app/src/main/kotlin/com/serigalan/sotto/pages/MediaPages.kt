// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.pages

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.serigalan.sotto.Page
import com.serigalan.sotto.Parts
import com.serigalan.sotto.device.bytes
import com.serigalan.sotto.model.AttachmentKind
import com.serigalan.sotto.model.AttachmentState
import com.serigalan.sotto.store.Attachment
import com.serigalan.sotto.store.SottoDb
import com.serigalan.sotto.store.Table
import com.serigalan.sotto.ui.FileMenuScreen
import com.serigalan.sotto.ui.PdfPages
import com.serigalan.sotto.ui.PdfScreen
import com.serigalan.sotto.ui.PhotoScreen
import com.serigalan.sotto.ui.PhotoUi
import com.serigalan.sotto.ui.R
import com.serigalan.sotto.ui.WebContent
import com.serigalan.sotto.ui.WebScreen
import com.serigalan.sotto.words.Names
import com.serigalan.sotto.words.presence
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal suspend fun Parts.file(id: Long): Attachment? = store.read { attachmentQueries.byId(id).executeAsOneOrNull() }

/** Puts a file into "Download" and says so. */
internal fun Parts.save(file: Long) {
    app.scope.launch {
        val done = withContext(Dispatchers.IO) {
            try {
                outside.save(file(file) ?: return@withContext false)
                true
            } catch (_: IOException) {
                false
            }
        }
        nav.say(words.text(if (done) R.string.file_saved else R.string.file_not_saved))
    }
}

/** Shows a file in the way that suits it: photos and PDFs here, web pages without their web, all else in another app. */
internal suspend fun Parts.show(row: Attachment) {
    val name = outside.nameOf(row)
    val type = row.content_type
    if (type.startsWith("image/")) return nav.open(PhotoPage(this, row.id))
    if (type == "application/pdf" || name.endsWith(".pdf", ignoreCase = true)) {
        val pages = withContext(Dispatchers.IO) { runCatching { PdfPages.open(outside.inMemory(row)) }.getOrNull() }
        if (pages != null) return nav.open(PdfPage(this, row.id, name, pages))
    }
    if ((type == "text/html" || name.endsWith(".html", ignoreCase = true)) && row.size < 5_000_000) {
        val html = withContext(Dispatchers.IO) { media.bytes(row)?.decodeToString() }
        if (html != null) return nav.open(WebPage(this, WebContent.Document(name, html)))
    }
    nav.open(FilePage(this, row.id))
}

/** A photo as large as it can be shown, and those before and after it in the chat. */
class PhotoPage(parts: Parts, file: Long) : Page(parts) {
    private class Shown(val photo: PhotoUi, val title: String, val subtitle: String, val before: Long?, val after: Long?)

    private val file = MutableStateFlow(file)

    @OptIn(ExperimentalCoroutinesApi::class)
    private val shown = this.file.flatMapLatest { id -> parts.live(Table.ATTACHMENT) { words -> read(id, Names(this, words)) } }.held()

    private fun SottoDb.read(id: Long, names: Names): Shown? {
        val row = attachmentQueries.byId(id).executeAsOneOrNull() ?: return null
        val message = messageQueries.byId(row.message).executeAsOneOrNull() ?: return null
        val all = attachmentQueries.photosIn(message.chat).executeAsList()
        val at = all.indexOf(id)
        val photo = PhotoUi(id, row.width?.toInt() ?: 0, row.height?.toInt() ?: 0, presence(row), "")
        return Shown(photo, names.of(message.author), parts.words.times.full(message.sent_at), all.getOrNull(at - 1), all.getOrNull(at + 1))
    }

    override suspend fun ready() {
        shown.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val now by shown.collectAsStateWithLifecycle()
        val it = now ?: return
        PhotoScreen(it.photo, it.title, it.subtitle, { nav.back() }, { parts.save(it.photo.id) }) { forward -> (if (forward) it.after else it.before)?.let { next -> file.value = next } }
    }
}

/** A photo that can be looked at once. Nobody can take a picture of the display meanwhile, and going back deletes it. */
class OncePage(parts: Parts, private val message: Long, private val row: Attachment) : Page(parts) {
    override fun close() {
        parts.app.scope.launch { parts.engine.chatting.viewed(message) }
        super.close()
    }

    override suspend fun ready() {
        parts.pictures.load(row.id, parts.app.resources.displayMetrics.widthPixels * 2)
    }

    @Composable
    override fun Show() {
        val window = (LocalContext.current as Activity).window
        DisposableEffect(window) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
        }
        val photo = PhotoUi(row.id, row.width?.toInt() ?: 0, row.height?.toInt() ?: 0, presence(row), "")
        PhotoScreen(photo, parts.words.text(R.string.view_once_photo), parts.words.text(R.string.view_once_hint), { nav.back() }, onSave = null) { }
    }
}

class PdfPage(parts: Parts, private val file: Long, private val name: String, private val pages: PdfPages) : Page(parts) {
    override fun close() {
        pages.close()
        super.close()
    }

    @Composable
    override fun Show() = PdfScreen(name, pages, { nav.back() }) { nav.open(FilePage(parts, file)) }
}

class WebPage(parts: Parts, private val content: WebContent) : Page(parts) {
    @Composable
    override fun Show() {
        val activity = LocalContext.current as Activity
        val outside = (content as? WebContent.Address)?.let { { activity.openOutside(it.url) } }
        WebScreen(content, { nav.back() }, { nav.open(WebPage(parts, WebContent.Address(it))) }, outside)
    }
}

internal fun Activity.openOutside(url: String) = try {
    startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW, Uri.parse(url)), null))
} catch (_: ActivityNotFoundException) {
    // There is no other app for it; the page is open already.
}

/** What can be done with a file: put a copy into "Download", or let another app show it. */
class FilePage(parts: Parts, private val file: Long) : Page(parts) {
    private val row = parts.live(Table.ATTACHMENT) { attachmentQueries.byId(file).executeAsOneOrNull() }.held()

    override suspend fun ready() {
        row.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val now by row.collectAsStateWithLifecycle()
        val its = now ?: return
        val activity = LocalContext.current as Activity
        val name = if (its.kind == AttachmentKind.FILE) parts.outside.nameOf(its) else parts.words.file(its.kind)
        FileMenuScreen(name, parts.words.about(its.content_type, its.name, its.size), its.state == AttachmentState.HERE, { nav.back() }, { parts.save(file) }) {
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { parts.outside.open(activity, its) }
                } catch (_: IOException) {
                    nav.say(parts.words.text(R.string.file_not_saved))
                }
            }
        }
    }
}
