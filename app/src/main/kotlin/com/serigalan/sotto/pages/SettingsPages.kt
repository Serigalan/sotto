// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.pages

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import com.serigalan.kompakt.kit.rememberAsk
import com.serigalan.sotto.BuildConfig
import com.serigalan.sotto.Choices
import com.serigalan.sotto.Page
import com.serigalan.sotto.Parts
import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.Choice
import com.serigalan.sotto.core.Key
import com.serigalan.sotto.core.Line
import com.serigalan.sotto.core.get
import com.serigalan.sotto.core.isMain
import com.serigalan.sotto.core.set
import com.serigalan.sotto.device.Happened
import com.serigalan.sotto.device.Journal
import com.serigalan.sotto.device.keyCatchers
import com.serigalan.sotto.store.Table
import com.serigalan.sotto.ui.AboutScreen
import com.serigalan.sotto.ui.AccountScreen
import com.serigalan.sotto.ui.AccountUi
import com.serigalan.sotto.ui.ChatSettingsScreen
import com.serigalan.sotto.ui.ChatSettingsUi
import com.serigalan.sotto.ui.ConnectionScreen
import com.serigalan.sotto.ui.ConnectionUi
import com.serigalan.sotto.ui.FactUi
import com.serigalan.sotto.ui.KeysTroubleScreen
import com.serigalan.sotto.ui.LogScreen
import com.serigalan.sotto.ui.PrivacyScreen
import com.serigalan.sotto.ui.PrivacyUi
import com.serigalan.sotto.ui.R
import com.serigalan.sotto.ui.SOURCE
import com.serigalan.sotto.ui.SettingsScreen
import com.serigalan.sotto.ui.UnreadSettingsScreen
import com.serigalan.sotto.ui.VolumeKeysScreen
import com.serigalan.sotto.words.Words
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class SettingsPage(parts: Parts) : Page(parts) {
    @Composable
    override fun Show() = SettingsScreen(
        onBack = { nav.back() },
        onProfile = { nav.open(ProfilePage(parts)) },
        onAccount = { nav.open(AccountPage(parts)) },
        onPrivacy = { nav.open(PrivacyPage(parts)) },
        onNotifications = { nav.open(NotificationsPage(parts)) },
        onChats = { nav.open(ChatSettingsPage(parts)) },
        onLinks = { nav.open(CallLinksPage(parts)) },
        onBackups = { nav.open(BackupsPage(parts)) },
        onAbout = { nav.open(AboutPage(parts)) },
    )
}

/** Keeps a choice of the user. */
private fun <T> Parts.choose(key: Key<T>, value: T) {
    app.scope.launch { store.write { this[key] = value } }
}

/** The same for what holds on all devices of the account. */
private fun Parts.chooseForAccount(key: Key<Boolean>, on: Boolean) {
    app.scope.launch { engine.chatting.setForAccount(key, on) }
}

private fun Line.words(words: Words): String = words.text(
    when (this) {
        Line.ONLINE -> R.string.connected
        Line.CONNECTING -> R.string.connecting
        Line.OFF, Line.WAITING -> R.string.not_connected
        Line.SIGNED_OUT -> R.string.signed_out
        Line.OUTDATED -> R.string.outdated
    },
)

class AccountPage(parts: Parts) : Page(parts) {
    private val ui = combine(
        parts.live(Table.SETTING) { this[Account.NUMBER] to isMain }, parts.signal.line,
    ) { (number, main), line -> AccountUi(number?.let(parts.words::number), main, line.words(parts.words)) }.held()

    override suspend fun ready() {
        ui.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val now by ui.collectAsStateWithLifecycle()
        val ask = rememberAsk()
        val question = parts.words.text(R.string.ask_unlink)
        val label = parts.words.text(R.string.unlink)
        val text = parts.words.text(R.string.ask_unlink_text)
        AccountScreen(now ?: return, { nav.back() }, { nav.open(ConnectionPage(parts)) }, { nav.open(DevicesPage(parts)) }, { nav.open(BecomeMainPage(parts)) }) {
            ask(question, label, text) { parts.app.scope.launch { parts.unlink() } }
        }
    }
}

/** How the connection is doing. */
class ConnectionPage(parts: Parts) : Page(parts) {
    private val seen = combine(parts.signal.line, parts.app.journal.lines, parts.signal.heard) { line, lines, heard ->
        val words = parts.words
        val since = parts.app.clock.now() - 24 * 3_600_000L
        ConnectionUi(
            state = line.words(words),
            heard = if (heard == 0L) words.text(R.string.never) else words.times.full(heard),
            losses = lines.count { it.at > since && it.what == Happened.LOST }.toString(),
            free = parts.app.power.free,
        )
    }.held()

    override suspend fun ready() {
        seen.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val now by seen.collectAsStateWithLifecycle()
        val activity = LocalContext.current as Activity
        // The user may come back from Android's settings, where this can be changed.
        var free by remember { mutableStateOf(parts.app.power.free) }
        val state = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value
        LaunchedEffect(state) { if (state == Lifecycle.State.RESUMED) free = parts.app.power.free }
        ConnectionScreen(now?.copy(free = free) ?: return, { nav.back() }, { askToStayConnected(activity) }) { nav.open(LogPage(parts)) }
    }
}

private fun Journal.Line.words(words: Words): String = when (what) {
    Happened.STARTED -> words.text(R.string.log_started)
    Happened.ONLINE -> words.text(R.string.log_online)
    Happened.LOST -> words.text(R.string.log_lost)
    Happened.NETWORK -> words.text(R.string.log_network)
    Happened.NO_NETWORK -> words.text(R.string.log_no_network)
    Happened.LATE -> words.text(R.string.log_late, words.times.about(number))
    Happened.SIGNED_OUT -> words.text(R.string.log_signed_out)
    Happened.OUTDATED -> words.text(R.string.log_outdated)
    Happened.FAILED -> words.text(R.string.log_failed)
}

class LogPage(parts: Parts) : Page(parts) {
    private fun Journal.Line.fact() = FactUi(words(parts.words), parts.words.times.full(at))

    @Composable
    override fun Show() {
        val lines by parts.app.journal.lines.collectAsStateWithLifecycle()
        val activity = LocalContext.current as Activity
        LogScreen(remember(lines) { lines.reversed().map { it.fact() } }, { nav.back() }) {
            val text = lines.joinToString("\n") { "${parts.words.times.full(it.at)}  ${it.words(parts.words)}" }
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, parts.words.text(R.string.log_subject)).putExtra(Intent.EXTRA_TEXT, text)
            activity.startActivity(Intent.createChooser(send, null))
        }
    }
}

class PrivacyPage(parts: Parts) : Page(parts) {
    private val blocked = parts.live(Table.PERSON, Table.GRP) { personQueries.blocked().executeAsList().size + grpQueries.blocked().executeAsList().size }.held()

    override suspend fun ready() {
        blocked.filterNotNull().first()
    }

    @Composable
    override fun Show() {
        val now by parts.choices.collectAsStateWithLifecycle()
        val count by blocked.collectAsStateWithLifecycle()
        PrivacyScreen(
            PrivacyUi(now.readReceipts, now.typing, now.blockUnknown, count ?: 0), { nav.back() },
            onReadReceipts = { parts.chooseForAccount(Choice.READ_RECEIPTS, it) }, onTyping = { parts.chooseForAccount(Choice.TYPING, it) },
            onBlockUnknown = { parts.choose(Choice.BLOCK_UNKNOWN, it) }, onBlocked = { nav.open(BlockedPage(parts)) },
        )
    }
}

class ChatSettingsPage(parts: Parts) : Page(parts) {
    @Composable
    override fun Show() {
        val now by parts.choices.collectAsStateWithLifecycle()
        ChatSettingsScreen(
            ChatSettingsUi(now.large, now.enterSends, now.keys, now.unreadButton, now.unreadBefore), { nav.back() },
            onLarge = { parts.choose(Choices.LARGE, it) }, onEnterSends = { parts.choose(Choices.ENTER_SENDS, it) },
            onKeys = { nav.open(VolumeKeysPage(parts)) }, onUnread = { nav.open(UnreadSettingsPage(parts)) },
        )
    }
}

class VolumeKeysPage(parts: Parts) : Page(parts) {
    @Composable
    override fun Show() {
        val now by parts.choices.collectAsStateWithLifecycle()
        VolumeKeysScreen(now.keys, LocalContext.current.keyCatchers(), { nav.back() }, { parts.choose(Choices.KEYS, it) }) { nav.open(KeysTroublePage(parts)) }
    }
}

/** For when the volume keys do nothing here, because another app keeps them. */
class KeysTroublePage(parts: Parts) : Page(parts) {
    @Composable
    override fun Show() {
        val activity = LocalContext.current as Activity
        KeysTroubleScreen(activity.keyCatchers(), { nav.back() }) { activity.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
    }
}

class UnreadSettingsPage(parts: Parts) : Page(parts) {
    @Composable
    override fun Show() {
        val now by parts.choices.collectAsStateWithLifecycle()
        UnreadSettingsScreen(now.unreadButton, now.unreadBefore, { nav.back() }, { parts.choose(Choices.UNREAD_BUTTON, it) }) { parts.choose(Choices.UNREAD_BEFORE, it) }
    }
}

class AboutPage(parts: Parts) : Page(parts) {
    @Composable
    override fun Show() {
        val activity = LocalContext.current as Activity
        AboutScreen(
            BuildConfig.VERSION_NAME, "libsignal ${BuildConfig.LIBSIGNAL}", { nav.back() },
            onSource = { activity.startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW, Uri.parse(SOURCE)), null)) },
            onLicences = { nav.open(LicencesPage(parts)) },
        )
    }
}
