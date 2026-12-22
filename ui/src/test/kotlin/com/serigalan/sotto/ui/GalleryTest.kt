// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

import com.serigalan.kompakt.kit.VolumeKeys
import org.junit.Test

/** Pictures of all screens. */
class GalleryTest : ScreenTest() {
    private val chats = listOf(
        ChatLine(1, "Ada Lovelace", "Bleibt es beim Spaziergang morgen früh?", "09:12", unread = true, pinned = true),
        ChatLine(2, "Lesekreis", "Grace: Ich bringe Kaffee mit", "08:40", pinned = true),
        ChatLine(3, "Notiz an mich", "Milch, Eier, Briefmarken", "Gestern"),
        ChatLine(4, "Clara Schumann", "Anfrage · Hallo, hier ist Clara vom Chor", "Gestern", unread = true),
        ChatLine(5, "Familie", "Papa: Bis Sonntag!", "19. Dez."),
        ChatLine(6, "Felix Klein", "Foto", "18. Dez."),
        ChatLine(7, "Emmy Noether", "Danke dir", "17. Dez."),
        ChatLine(8, "David Hilbert", "Wir müssen wissen, wir werden wissen", "12. Dez."),
    )

    private fun message(id: Long, text: String, mine: Boolean = false, author: String? = null, time: String = "09:12") =
        MessageUi(id, mine, author, text = TextUi(text), time = time, sent = if (mine) SentUi.READ else null)

    private val group = ChatUi(
        "Lesekreis", "Signal · 1 Wo.",
        listOf(
            Entry.Message(message(9, "Perfekt", mine = true, time = "09:31").copy(edited = true, sent = SentUi.SENT)),
            Entry.Message(message(8, "Ich bringe Kaffee mit", author = "Grace Hopper", time = "09:20").copy(quote = QuoteUi("Du", "Ja. Um zehn am Tor?"))),
            Entry.Unread,
            Entry.Message(message(7, "Ja. Um zehn am Tor?", mine = true, time = "09:14").copy(reactions = listOf("👍 2", "❤️"))),
            Entry.Message(message(6, "Bleibt es beim Spaziergang morgen?", author = "Ada Lovelace")),
            Entry.Day("Heute"),
            Entry.News(5, "Verschwindende Nachrichten auf 1 Wo. eingestellt", "20:15"),
            Entry.Message(message(4, "Bis morgen dann, ich freue mich schon sehr.", mine = true, time = "20:10").copy(sent = SentUi.DELIVERED)),
            Entry.Day("Gestern"),
        ),
        canCall = true,
        canAttach = true,
        members = listOf(PersonUi(1, "Ada Lovelace"), PersonUi(2, "Bernhard Riemann"), PersonUi(3, "Clara Schumann"), PersonUi(4, "David Hilbert"), PersonUi(5, "Emmy Noether")),
    )

    @Test fun chatList() {
        shot("01-chats") { ChatListScreen(ChatListUi(chats, archived = 3), ChatListActions()) }
        turn()
        shot("01-chats-2")
        shot("02-chats-connecting") { ChatListScreen(ChatListUi(chats.take(3), state = "Verbinde…", unreadButton = true), ChatListActions()) }
        shot("02-chats-trouble") { ChatListScreen(ChatListUi(chats, trouble = "Von Signal abgemeldet. Erneut koppeln."), ChatListActions()) }
        shot("03-chats-none") { ChatListScreen(ChatListUi(), ChatListActions()) }
        shot("04-unread") { UnreadScreen(chats.filter { it.unread }, ChatListActions()) {} }
        shot("05-chat-menu") { ChatMenuScreen(ChatMenuUi("Familie", unread = false, pinned = false, archived = false), ChatMenuActions()) }
    }

    @Test fun conversation() {
        shot("10-chat") { ChatScreen(group, ChatPlace(), ComposerState(), ChatActions()) }
        shot("10-chat-unread") { ChatScreen(group, ChatPlace().apply { show("unread") }, ComposerState(), ChatActions()) }
        shot("11-chat-large") { ChatScreen(group.copy(large = true), ChatPlace(), ComposerState("Hallo zusammen, wer hat denn noch die Liste vom letzten Mal, die wir auf den Tisch gelegt hatten?"), ChatActions()) }
        val answering = ComposerState().apply { about = ComposerState.About.Answer(8, QuoteUi("Grace Hopper", "Ich bringe Kaffee mit und Kuchen")) }
        shot("12-chat-answer") { ChatScreen(group, ChatPlace(), answering, ChatActions()) }
        val editing = ComposerState("Perfekt").apply { about = ComposerState.About.Edit(9) }
        shot("13-chat-edit") { ChatScreen(group, ChatPlace(), editing, ChatActions()) }
        shot("14-chat-mention") { ChatScreen(group, ChatPlace(), ComposerState("Hallo @"), ChatActions()) }
        val failed = group.copy(entries = listOf(Entry.Message(message(1, "Bis gleich!", mine = true).copy(sent = SentUi.FAILED)), Entry.Day("Heute")))
        shot("15-chat-failed") { ChatScreen(failed, ChatPlace(), ComposerState(), ChatActions()) }
        val styled = TextUi("Fett, kursiv und fest. Der Mörder ist der Gärtner. Mehr auf https://example.org/buch.", listOf(Span(0, 4, Mark.BOLD), Span(6, 12, Mark.ITALIC), Span(17, 21, Mark.MONOSPACE), Span(23, 49, Mark.SPOILER)))
        shot("16-chat-styles") { ChatScreen(group.copy(entries = listOf(Entry.Message(message(1, "").copy(text = styled)))), ChatPlace(), ComposerState(), ChatActions()) }
        tap("Ausklappen")
        shot("16-chat-styles-open")
        val request = Foot.Question("Clara Schumann möchte dir schreiben", "Bis du annimmst, sieht die Person weder dein Profil noch, dass du ihre Nachrichten gelesen hast.", listOf(AnswerUi("block", "Blockieren"), AnswerUi("delete", "Löschen"), AnswerUi("accept", "Annehmen")))
        shot("17-chat-request") { ChatScreen(ChatUi("Clara Schumann", entries = listOf(Entry.Message(message(1, "Hallo, hier ist Clara vom Chor")), Entry.Day("Heute")), foot = request), ChatPlace(), ComposerState(), ChatActions()) }
        shot("18-chat-closed") { ChatScreen(group.copy(foot = Foot.Closed("Du kannst keine Nachrichten an diese Gruppe senden, da du kein Gruppenmitglied mehr bist.")), ChatPlace(), ComposerState(), ChatActions()) }
    }

    @Test fun messages() {
        val ui = MessageMenuUi("Ja. Um zehn am Tor?", "21. Dez., 09:14 · Gelesen", mine = "👍", canEdit = true, reactions = "👍 2")
        shot("20-message") { MessageMenuScreen(ui, MessageMenuActions()) }
        turn()
        shot("20-message-2")
        shot("21-delete") { DeleteMessageScreen(true, {}, {}, {}) }
        shot("22-info") { MessageInfoScreen(MessageInfoUi(listOf(FactUi("Gesendet", "21. Dez., 09:14"), FactUi("Bearbeitet", "21. Dez., 09:31")), "3 von 11"), {}, {}) }
        shot("23-recipients") { RecipientsScreen(listOf(FactUi("Ada Lovelace", "Gelesen 09:15"), FactUi("Grace Hopper", "Noch nicht zugestellt")), {}) }
        shot("24-reactions") { ReactionsScreen(listOf(FactUi("Ada Lovelace", "👍"), FactUi("Grace Hopper", "❤️")), {}) }
    }

    @Test fun people() {
        val people = listOf("Ada Lovelace", "Bernhard Riemann", "Clara Schumann", "David Hilbert", "Emmy Noether", "Felix Klein", "Grace Hopper").mapIndexed { i, name -> ContactUi(i.toLong(), name, "+49 151 555010$i") }
        shot("50-contacts") { ContactsScreen(people, "", {}, {}, {}) }
        shot("51-search") { SearchScreen("Ada", FoundUi(people.take(2), 12), {}, {}, {}, {}) }
        shot("52-found") { FoundMessagesScreen("Ada", listOf(HitUi(1, 1, "Lesekreis", "Ada kommt auch", "09:12"), HitUi(2, 1, "Familie", "Hast du Ada gesehen?", "18. Dez.")), {}, {}) }
        shot("53-person") { ChatDetailsScreen(ChatDetailsUi("Ada Lovelace", "+49 151 5550100", false, true, false, "4 Wo.", true), ChatDetailsActions()) }
        shot("54-group") { ChatDetailsScreen(ChatDetailsUi("Lesekreis", null, false, true, false, "1 Wo.", false, 11), ChatDetailsActions()) }
        shot("55-duration") { DurationScreen(listOf(30L to "30 Sek.", 300L to "5 Min.", 3600L to "1 Std.", 28800L to "8 Std.", 86400L to "1 Tg.", 604800L to "1 Wo.", 2419200L to "4 Wo."), 604800, {}, {}) }
        shot("56-members") { MembersScreen(people, {}, {}) }
    }

    @Test fun notifications() {
        val calls = NotifyUi(sound = SoundUi("Klingelton 3", "content://3"), strength = Strength.STRONG, pattern = Pattern.TRIPLE, shown = Shown.NAME)
        val all = mapOf(NotifyKind.MESSAGES to NotifyUi(strength = Strength.LIGHT), NotifyKind.GROUP_MESSAGES to NotifyUi(on = false), NotifyKind.CALLS to calls, NotifyKind.GROUP_CALLS to NotifyUi(shown = Shown.NOTHING))
        shot("60-notifications") { NotificationsScreen(all, {}, {}) }
        shot("61-notify") { NotifyScreen(NotifyKind.MESSAGES, all.getValue(NotifyKind.MESSAGES), {}, {}, {}, {}, {}) }
        shot("61-notify-off") { NotifyScreen(NotifyKind.GROUP_MESSAGES, all.getValue(NotifyKind.GROUP_MESSAGES), {}, {}, {}, {}, {}) }
        shot("62-sound") { SoundScreen(NotifyKind.CALLS, calls.sound, (1..12).map { SoundUi("Klingelton $it", "content://$it") }, {}, {}) }
        shot("63-vibration") { VibrationScreen(NotifyKind.CALLS, calls, {}, {}, {}) }
        shot("64-strength") { StrengthScreen(Strength.STRONG, {}, {}) }
        shot("65-shown") { ShownScreen(NotifyKind.MESSAGES, Shown.NAME, {}, {}) }
    }

    @Test fun linking() {
        shot("30-welcome") { WelcomeScreen(false) {} }
        shot("30-welcome-signed-out") { WelcomeScreen(true) {} }
        shot("31-link") { LinkScreen(LinkUi.Code("sgnl://linkdevice?uuid=ZmFrZS11dWlkLWZvci1hLXBpY3R1cmU%3D&pub_key=BWFzZGZhc2RmYXNkZmFzZGZhc2RmYXNkZmFzZGZhc2Rm&capabilities=backup5"), {}, {}) }
        shot("32-link-adding") { LinkScreen(LinkUi.Adding, {}, {}) }
        shot("33-link-failed") { LinkScreen(LinkUi.Failed("Der Code war zu alt. Versuche es mit einem neuen."), {}, {}) }
    }

    @Test fun settings() {
        shot("40-settings") { SettingsScreen({}, {}, {}, {}, {}, {}) }
        shot("41-account") { AccountScreen(AccountUi("+49 151 5550100", null, false, "Verbunden"), {}, {}, {}) }
        shot("42-connection") { ConnectionScreen(ConnectionUi("Verbunden", "09:41", "2", false), {}, {}, {}) }
        shot("43-log") { LogScreen(listOf(FactUi("09:41", "Verbunden"), FactUi("09:40", "Netz gewechselt")), {}, {}) }
        shot("44-privacy") { PrivacyScreen(PrivacyUi(true, true, false), {}, {}, {}, {}) }
        shot("45-chat-settings") { ChatSettingsScreen(ChatSettingsUi(false, false, VolumeKeys.DOWN_FORWARD, true, true), {}, {}, {}, {}, {}) }
        shot("46-volume-keys") { VolumeKeysScreen(VolumeKeys.DOWN_FORWARD, {}, {}) }
        shot("47-unread-settings") { UnreadSettingsScreen(true, false, {}, {}, {}) }
        shot("48-about") { AboutScreen("0.1.0", "libsignal 0.110.0", {}, {}, {}) }
        shot("49-licences") { LicencesScreen(listOf(FactUi("libsignal", "AGPL-3.0"), FactUi("Kompakt Kit", "Apache-2.0")), {}, {}) }
    }
}
