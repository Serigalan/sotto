// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

import com.serigalan.kompakt.kit.VolumeKeys
import org.junit.Test
import org.robolectric.annotation.Config

/** The pictures in the README, in English. They are left in `ui/build/shots` and copied to `docs/pictures` by hand. */
@Config(qualifiers = "en-w320dp-h533dp-hdpi")
class ReadmeTest : ScreenTest() {
    private fun message(id: Long, text: String, mine: Boolean = false, author: String? = null, time: String = "09:12") =
        MessageUi(id, mine, author, text = TextUi(text), time = time, sent = if (mine) SentUi.READ else null)

    @Test fun pictures() {
        val chats = listOf(
            ChatLine(1, "Ada Lovelace", "Shall we walk tomorrow morning?", "09:12", unread = true, pinned = true),
            ChatLine(2, "Reading circle", "Grace: I'll bring coffee", "08:40", pinned = true),
            ChatLine(3, "Note to self", "Milk, eggs, stamps", "Yesterday"),
            ChatLine(4, "Clara Schumann", "Request · Hello, this is Clara", "Yesterday", unread = true),
            ChatLine(5, "Family", "Dad: See you on Sunday!", "Dec 19"),
            ChatLine(6, "Felix Klein", "Photo", "Dec 18"),
            ChatLine(7, "Emmy Noether", "Thank you", "Dec 17"),
        )
        shot("readme-chats") { ChatListScreen(ChatListUi(chats, archived = 3), ChatListActions()) }
        val circle = ChatUi(
            "Reading circle", "Signal · 1w",
            listOf(
                Entry.Message(message(8, "I'll bring coffee", author = "Grace Hopper", time = "09:20")),
                Entry.Unread,
                Entry.Message(message(7, "Yes. At ten, by the gate?", mine = true, time = "09:14").copy(reactions = listOf("👍 2", "❤️"))),
                Entry.Message(message(6, "Shall we walk tomorrow morning?", author = "Ada Lovelace")),
            ),
            canCall = true, canAttach = true,
        )
        shot("readme-chat") { ChatScreen(circle, ChatPlace(), ComposerState(), ChatActions()) }
        shot("readme-message") { MessageMenuScreen(MessageMenuUi("Yes. At ten, by the gate?", "Today, 09:14 · Read", mine = "👍", canEdit = true, reactions = "👍 2"), MessageMenuActions()) }
        shot("readme-call") { CallScreen(CallUi("Ada Lovelace", "2:41", CallUi.Phase.ON), CallActions()) }
        shot("readme-settings") { ChatSettingsScreen(ChatSettingsUi(large = false, enterSends = false, VolumeKeys.DOWN_FORWARD, unreadButton = true, unreadBefore = true), {}, {}, {}, {}, {}) }
        shot("readme-backup") { BackupScreen("Local backups", BackupUi(true, "Weekly, from Dec 27, 02:00", "Dec 20, 03:00 · 48 MB", folder = "Documents", kept = 2), BackupActions()) }
    }
}
