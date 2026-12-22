// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.pages

import android.Manifest
import android.app.Activity
import android.content.ClipboardManager
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.serigalan.kompakt.kit.rememberAsk
import com.serigalan.sotto.CallActivity
import com.serigalan.sotto.Page
import com.serigalan.sotto.Parts
import com.serigalan.sotto.core.LinkResult
import com.serigalan.sotto.core.LinkState
import com.serigalan.sotto.store.Table
import com.serigalan.sotto.ui.CallLinkActions
import com.serigalan.sotto.ui.CallLinkLine
import com.serigalan.sotto.ui.CallLinkScreen
import com.serigalan.sotto.ui.CallLinkUi
import com.serigalan.sotto.ui.CallLinksScreen
import com.serigalan.sotto.ui.EditTextScreen
import com.serigalan.sotto.ui.EnterCallLinkScreen
import com.serigalan.sotto.ui.LONGEST_CALL_NAME
import com.serigalan.sotto.ui.NewCallLinkScreen
import com.serigalan.sotto.ui.NoticeScreen
import com.serigalan.sotto.ui.R
import com.serigalan.sotto.words.Words
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch

private fun LinkResult.trouble(words: Words): String? = when (this) {
    is LinkResult.Done, is LinkResult.Seen -> null
    LinkResult.Not.GONE -> words.text(R.string.call_link_gone)
    LinkResult.Not.NOT_ALLOWED -> words.text(R.string.not_saved)
    LinkResult.Not.OFFLINE -> words.text(R.string.offline)
}

private fun Words.callName(name: String) = name.ifEmpty { text(R.string.incoming_call_somebody) }
private fun Words.entry(asks: Boolean) = text(if (asks) R.string.call_link_asks else R.string.call_link_free)

/** Our links to calls, and those we used. */
class CallLinksPage(parts: Parts) : Page(parts) {
    private val links = parts.live(Table.CALL_LINK) { words ->
        callLinkQueries.links().executeAsList().map { it.key to CallLinkLine(words.callName(it.name), words.entry(it.asks).let { entry -> if (it.admin_key == null) words.text(R.string.call_link_guest, entry) else entry }) }
    }.held()

    override suspend fun ready() {
        links.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val now by links.collectAsStateWithLifecycle()
        val all = now ?: return
        CallLinksScreen(all.map { it.second }, { nav.back() }, { nav.open(NewCallLinkPage(parts)) }, { nav.open(EnterCallLinkPage(parts)) }) { nav.open(CallLinkPage(parts, all[it].first)) }
    }
}

class NewCallLinkPage(parts: Parts) : Page(parts) {
    private val saving = Saving(parts, scope)

    @Composable
    override fun Show() {
        val state by saving.ui.collectAsStateWithLifecycle()
        NewCallLinkScreen(state, { nav.back() }) { name, asks ->
            var key: String? = null
            saving.start({ parts.calling.links.create(name, asks).also { key = (it as? LinkResult.Done)?.key }.trouble(parts.words) }) { key?.let { nav.open(CallLinkPage(parts, it), replace = true) } }
        }
    }
}

class EnterCallLinkPage(parts: Parts) : Page(parts) {
    private val text = MutableStateFlow("")
    private val saving = Saving(parts, scope)

    private fun open() {
        var key: String? = null
        saving.start({
            key = parts.calling.links.parse(text.value.trim())
            if (key == null) parts.words.text(R.string.call_link_wrong) else null
        }) { key?.let { nav.open(CallLinkPage(parts, it), replace = true) } }
    }

    @Composable
    override fun Show() {
        val link by text.collectAsStateWithLifecycle()
        val state by saving.ui.collectAsStateWithLifecycle()
        EnterCallLinkScreen(link, state, { text.value = it; saving.forget() }, { nav.back() }, {
            parts.app.getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(parts.app)?.let { text.value = it.toString().trim() }
            saving.forget()
        }, ::open)
    }
}

/** A link to a call by what it holds, whether it is ours, in the list, or only just found. */
@OptIn(ExperimentalCoroutinesApi::class)
class CallLinkPage private constructor(parts: Parts, private val find: suspend () -> String?) : Page(parts) {
    constructor(parts: Parts, key: String) : this(parts, { key })

    private val key = MutableStateFlow<String?>(null)

    /** What the server says; the list may hold what was so the last time. */
    private val looked = MutableStateFlow<LinkResult?>(null)
    private val trouble = MutableStateFlow<String?>(null)

    /** Shown as if it were done while the server is told. */
    private val asks = MutableStateFlow<Boolean?>(null)

    init {
        scope.launch {
            val found = parts.through(find)
            key.value = found
            if (found == null) trouble.value = parts.words.text(R.string.call_link_wrong)
            else {
                val result = parts.through { parts.calling.links.look(found) }
                looked.value = result
                // Without a connection, one that is in the list can still be handed on.
                val listed = parts.store.read { callLinkQueries.linkByKey(found).executeAsOneOrNull() } != null
                if (result is LinkResult.Not && (result == LinkResult.Not.GONE || !listed)) trouble.value = result.trouble(parts.words)
            }
        }
    }

    private val ui = key.filterNotNull().flatMapLatest { key ->
        combine(parts.live(Table.CALL_LINK) { callLinkQueries.linkByKey(key).executeAsOneOrNull() }, looked, asks) { row, looked, asks ->
            val seen = looked as? LinkResult.Seen
            val state = seen?.state ?: row?.let { LinkState(it.name, it.asks, it.expires_at) } ?: return@combine null
            val words = parts.words
            val must = asks ?: row?.asks ?: state.asks
            val people = seen?.people ?: 0
            CallLinkUi(
                words.callName(row?.name ?: state.name), words.entry(must).let { if (people > 0) words.text(R.string.call_link_people, it, people) else it },
                asks = must, ours = row?.admin_key != null, kept = row != null && row.deleted_at == 0L,
            )
        }
    }.held()

    private fun withUrl(use: (String) -> Unit) {
        scope.launch { key.value?.let { use(parts.through { parts.calling.links.urlOf(it) }) } }
    }

    private fun join(activity: Activity) {
        val link = key.value ?: return
        val seen = looked.value as? LinkResult.Seen
        if (parts.calling.call.value?.over == false) return nav.say(parts.words.text(R.string.call_already))
        scope.launch {
            if (ui.value?.kept != true && seen != null) parts.through { parts.calling.links.joined(seen) }
            parts.calling.joinLink(link)
            activity.startActivity(CallActivity.open(activity))
        }
    }

    @Composable
    override fun Show() {
        val now by ui.collectAsStateWithLifecycle()
        val why by trouble.collectAsStateWithLifecycle()
        val words = parts.words
        val activity = LocalContext.current as Activity
        val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) join(activity) else nav.say(words.text(R.string.call_needs_microphone)) }
        val ask = rememberAsk()
        val link = now
        if (link == null || why != null) return NoticeScreen(words.text(R.string.incoming_call_somebody), why ?: words.text(R.string.loading)) { nav.back() }
        CallLinkScreen(link, object : CallLinkActions() {
            override fun back() {
                nav.back()
            }

            override fun join() = if (parts.app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) join(activity) else microphone.launch(Manifest.permission.RECORD_AUDIO)
            override fun send() = withUrl { nav.open(SendCallLinkPage(parts, link.name, it)) }
            override fun share() = withUrl { activity.shareText(it) }
            override fun copy() = withUrl { parts.copy(it) }
            override fun code() = withUrl { nav.open(CodePage(parts, link.name, null, it)) }
            override fun rename() = key.value?.let { nav.open(CallNamePage(parts, it)) } ?: Unit

            override fun asks(on: Boolean) {
                if (asks.value != null) return
                asks.value = on
                scope.launch {
                    parts.through { parts.calling.links.setAsks(key.value!!, on) }.trouble(words)?.let(nav::say)
                    asks.value = null
                }
            }

            override fun delete() {
                fun gone() = scope.launch { parts.through { parts.calling.links.delete(key.value!!) }.trouble(words)?.let(nav::say) ?: nav.back() }
                if (link.ours) ask(words.text(R.string.ask_link_delete), words.text(R.string.delete), words.text(R.string.ask_link_delete_text)) { gone() } else gone()
            }
        })
    }

    companion object {
        /** From a link somebody sent. */
        fun of(parts: Parts, url: String) = CallLinkPage(parts) { parts.calling.links.parse(url) }
    }
}

class CallNamePage(parts: Parts, private val key: String) : Page(parts) {
    private val name = parts.live(Table.CALL_LINK) { callLinkQueries.linkByKey(key).executeAsOneOrNull()?.name }.held()
    private val saving = Saving(parts, scope)

    override suspend fun ready() {
        name.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val now by name.collectAsStateWithLifecycle()
        val state by saving.ui.collectAsStateWithLifecycle()
        EditTextScreen(parts.words.text(R.string.call_name), null, now ?: return, LONGEST_CALL_NAME, state, { nav.back() }, { text ->
            saving.start({ parts.calling.links.rename(key, text).trouble(parts.words) }) { nav.back() }
        })
    }
}

/** Sends a link to a call as a message. */
class SendCallLinkPage(parts: Parts, private val name: String, private val url: String) : SendToPage(parts) {
    override val title get() = parts.words.text(R.string.call_link_send_to)
    override val subtitle get() = name

    override fun send(to: List<Long>) {
        parts.app.scope.launch {
            for (chat in to) parts.engine.chatting.write(chat, url)
            nav.say(parts.words.text(R.string.call_link_sent))
        }
        nav.back()
    }
}
