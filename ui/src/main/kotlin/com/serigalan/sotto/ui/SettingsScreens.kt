// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.serigalan.kompakt.kit.EmptyState
import com.serigalan.kompakt.kit.EntryRow
import com.serigalan.kompakt.kit.KitType
import com.serigalan.kompakt.kit.MenuRow
import com.serigalan.kompakt.kit.PageText
import com.serigalan.kompakt.kit.PagedList
import com.serigalan.kompakt.kit.SecondaryButton
import com.serigalan.kompakt.kit.VolumeKeys
import com.serigalan.kompakt.kit.rememberPagedState

/** The settings; each row leads to a page of its own. */
@Composable
fun SettingsScreen(onBack: () -> Unit, onProfile: () -> Unit, onAccount: () -> Unit, onPrivacy: () -> Unit, onNotifications: () -> Unit, onChats: () -> Unit, onLinks: () -> Unit, onBackups: () -> Unit, onAbout: () -> Unit) {
    Screen(stringResource(R.string.settings), onBack) {
        Menu {
            page(R.string.profile, onClick = onProfile)
            page(R.string.account, onClick = onAccount)
            page(R.string.privacy, onClick = onPrivacy)
            page(R.string.notifications, onClick = onNotifications)
            page(R.string.chats, onClick = onChats)
            page(R.string.call_links, onClick = onLinks)
            page(R.string.backups, onClick = onBackups)
            page(R.string.about, onClick = onAbout)
        }
    }
}

@Immutable
data class AccountUi(val number: String?, val mainDevice: Boolean, val connection: String)

@Composable
fun AccountScreen(ui: AccountUi, onBack: () -> Unit, onConnection: () -> Unit, onDevices: () -> Unit, onHistory: () -> Unit, onMain: () -> Unit, onUnlink: () -> Unit) {
    Screen(stringResource(R.string.account), onBack) {
        val device = stringResource(if (ui.mainDevice) R.string.main_device else R.string.linked_device)
        Menu {
            if (ui.number != null) fact(R.string.number, ui.number)
            fact(R.string.this_device, device)
            page(R.string.connection, ui.connection, onConnection)
            if (ui.mainDevice) page(R.string.linked_devices, onClick = onDevices)
            else {
                page(R.string.transfer_history, onClick = onHistory)
                page(R.string.become_main, onClick = onMain)
                action(R.string.unlink, onClick = onUnlink)
            }
        }
    }
}

@Immutable
data class ConnectionUi(
    val state: String,
    /** When something last came from Signal. */
    val heard: String,
    /** How often the connection was lost in the last 24 hours. */
    val losses: String,
    /** Whether the phone lets Sotto work while it sleeps. */
    val free: Boolean,
)

/** How the connection is doing, for when messages come late. */
@Composable
fun ConnectionScreen(ui: ConnectionUi, onBack: () -> Unit, onFree: () -> Unit, onLog: () -> Unit) {
    Screen(stringResource(R.string.connection), onBack) {
        val sleeping = stringResource(if (ui.free) R.string.allowed else R.string.restricted)
        Menu {
            fact(R.string.state, ui.state)
            fact(R.string.last_heard, ui.heard)
            fact(R.string.losses_today, ui.losses)
            if (ui.free) fact(R.string.in_background, sleeping) else page(R.string.in_background, sleeping, onFree)
            page(R.string.log, onClick = onLog)
        }
    }
}

/** What happened to the connection, the latest first. Nothing in it tells of people or messages. */
@Composable
fun LogScreen(lines: List<FactUi>, onBack: () -> Unit, onShare: () -> Unit) {
    Screen(stringResource(R.string.log), onBack) {
        Rows(lines.size + 1) { i ->
            if (i == 0) MenuRow(stringResource(R.string.share_log), onShare) else EntryRow(lines[i - 1].label, lines[i - 1].value, bold = false)
        }
    }
}

@Immutable
data class PrivacyUi(val readReceipts: Boolean, val typing: Boolean, val blockUnknown: Boolean, /** How many people and groups are blocked. */ val blocked: Int = 0)

@Composable
fun PrivacyScreen(ui: PrivacyUi, onBack: () -> Unit, onReadReceipts: (Boolean) -> Unit, onTyping: (Boolean) -> Unit, onBlockUnknown: (Boolean) -> Unit, onBlocked: () -> Unit) {
    Screen(stringResource(R.string.privacy), onBack) {
        Menu {
            switch(R.string.read_receipts, ui.readReceipts, onChange = onReadReceipts)
            switch(R.string.typing_indicators, ui.typing, onChange = onTyping)
            switch(R.string.block_unknown, ui.blockUnknown, onChange = onBlockUnknown)
            page(R.string.blocked_people, "${ui.blocked}", onBlocked)
        }
    }
}

@Immutable
data class ChatSettingsUi(val large: Boolean, val enterSends: Boolean, val keys: VolumeKeys, val unreadButton: Boolean, val unreadBefore: Boolean)

@Composable
fun ChatSettingsScreen(ui: ChatSettingsUi, onBack: () -> Unit, onLarge: (Boolean) -> Unit, onEnterSends: (Boolean) -> Unit, onKeys: () -> Unit, onUnread: () -> Unit) {
    Screen(stringResource(R.string.chats), onBack) {
        val keys = stringResource(labelOf(ui.keys))
        val unread = stringResource(
            when {
                ui.unreadButton && ui.unreadBefore -> R.string.unread_both
                ui.unreadButton -> R.string.unread_only_button
                ui.unreadBefore -> R.string.unread_only_before
                else -> R.string.off
            },
        )
        Menu {
            switch(R.string.large_text, ui.large, onChange = onLarge)
            switch(R.string.enter_sends, ui.enterSends, onChange = onEnterSends)
            page(R.string.volume_keys, keys, onKeys)
            page(R.string.unread_messages, unread, onUnread)
        }
    }
}

private fun labelOf(keys: VolumeKeys): Int = when (keys) {
    VolumeKeys.OFF -> R.string.off
    VolumeKeys.DOWN_FORWARD -> R.string.down_is_down
    VolumeKeys.UP_FORWARD -> R.string.down_is_up
}

/** What the volume keys do. [catchers] are apps that may keep them for themselves. */
@Composable
fun VolumeKeysScreen(chosen: VolumeKeys, catchers: List<String>, onBack: () -> Unit, onChoose: (VolumeKeys) -> Unit, onTrouble: () -> Unit) {
    Screen(stringResource(R.string.volume_keys), onBack) {
        val labels = listOf(VolumeKeys.OFF, VolumeKeys.DOWN_FORWARD, VolumeKeys.UP_FORWARD).map { it to stringResource(labelOf(it)) }
        val because = if (catchers.isEmpty()) null else stringResource(R.string.keys_because_of, catchers.joinToString())
        Menu {
            for ((keys, label) in labels) choice(label, keys == chosen) { onChoose(keys) }
            page(R.string.keys_trouble, because, onTrouble)
        }
    }
}

/** Why the volume keys may do nothing here, and the way to where that can be changed. */
@Composable
fun KeysTroubleScreen(catchers: List<String>, onBack: () -> Unit, onSettings: () -> Unit) {
    Screen(stringResource(R.string.volume_keys), onBack, foot = {
        SecondaryButton(stringResource(R.string.accessibility), onSettings, Modifier.fillMaxWidth().padding(16.dp))
    }) {
        PagedList(rememberPagedState()) {
            PageText(AnnotatedString(stringResource(R.string.keys_trouble_text)), KitType.BodySmall)
            if (catchers.isEmpty()) {
                PageText(AnnotatedString(stringResource(R.string.keys_no_catchers)), KitType.BodySmall)
                PageText(AnnotatedString(stringResource(R.string.keys_in_use)), KitType.BodySmall)
            } else {
                PageText(AnnotatedString(stringResource(R.string.keys_catchers, catchers.joinToString())), KitType.BodySmall)
                PageText(AnnotatedString(stringResource(R.string.keys_catchers_fix)), KitType.BodySmall)
            }
        }
    }
}

/** How the unread chats are reached from the list of chats. */
@Composable
fun UnreadSettingsScreen(button: Boolean, before: Boolean, onBack: () -> Unit, onButton: (Boolean) -> Unit, onBefore: (Boolean) -> Unit) {
    Screen(stringResource(R.string.unread_messages), onBack) {
        Menu {
            switch(R.string.unread_button, button, onChange = onButton)
            switch(R.string.unread_before, before, onChange = onBefore)
        }
    }
}

@Composable
fun AboutScreen(version: String, libraries: String, onBack: () -> Unit, onSource: () -> Unit, onLicences: () -> Unit) {
    Screen(stringResource(R.string.about), onBack) {
        Menu {
            fact(R.string.sotto, version)
            fact(R.string.signal_libraries, libraries)
            page(R.string.source_code, SOURCE.removePrefix("https://"), onSource)
            page(R.string.licences, onClick = onLicences)
        }
    }
}

/** Where the source is; whoever has the app may have it. */
const val SOURCE = "https://github.com/Serigalan/sotto"

/** What Sotto is made of, and under which licence each part is. */
@Composable
fun LicencesScreen(parts: List<FactUi>, onBack: () -> Unit, onOpen: (Int) -> Unit) {
    Screen(stringResource(R.string.licences), onBack) {
        Rows(parts.size) { i -> MenuRow(parts[i].label, { onOpen(i) }, parts[i].value) }
    }
}

/** A page that has only one thing to say. */
@Composable
fun NoticeScreen(title: String, text: String, onBack: () -> Unit) = Screen(title, onBack) { EmptyState(text) }

/** A longer text, a page at a time. */
@Composable
fun TextScreen(title: String, paragraphs: List<String>, onBack: () -> Unit, subtitle: String? = null) {
    Screen(title, onBack, subtitle) {
        PagedList(rememberPagedState()) {
            for (paragraph in paragraphs) PageText(AnnotatedString(paragraph), KitType.BodySmall)
        }
    }
}
