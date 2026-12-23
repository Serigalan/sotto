// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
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
        "Lesekreis", "Löscht nach 1 Wo.",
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

    /** A made-up photo: a lake with hills. */
    private val picture = Bitmap.createBitmap(480, 360, Bitmap.Config.ARGB_8888).also { bitmap ->
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        for (y in 0 until 360) canvas.drawLine(0f, y.toFloat(), 480f, y.toFloat(), paint.apply { val g = 235 - y / 3; color = android.graphics.Color.rgb(g, g, g) })
        paint.color = android.graphics.Color.DKGRAY
        canvas.drawCircle(120f, 260f, 110f, paint)
        paint.color = android.graphics.Color.GRAY
        canvas.drawCircle(330f, 290f, 140f, paint)
        paint.color = android.graphics.Color.LTGRAY
        canvas.drawRect(0f, 270f, 480f, 360f, paint)
    }.asImageBitmap()
    private val pictures = object : Pictures {
        @Composable override fun of(file: Long, width: Int): State<ImageBitmap?> = remember { mutableStateOf(picture) }
    }

    private fun chat(name: String, vararg messages: MessageUi, playing: PlayingUi? = null) = shot(name) {
        CompositionLocalProvider(LocalPictures provides pictures) {
            ChatScreen(ChatUi("Lesekreis", null, messages.reversed().map { Entry.Message(it) }, canAttach = true, playing = playing), ChatPlace(), ComposerState(), ChatActions())
        }
    }

    private fun with(id: Long, mine: Boolean = false) = MessageUi(id, mine, time = "09:12", sent = if (mine) SentUi.READ else null)
    private val photo = PhotoUi(1, 480, 360, Presence.HERE, "1,2 MB")

    @Test fun media() {
        chat("70-photo", with(1).copy(photos = listOf(photo), text = TextUi("Am See")), with(2, mine = true).copy(photos = listOf(photo, photo.copy(id = 2), photo.copy(id = 3, presence = Presence.OFFERED), photo.copy(id = 4, presence = Presence.GONE))))
        val voice = VoiceUi(5, "2:05", Presence.HERE)
        chat("71-voice", with(1).copy(voice = voice), with(2).copy(voice = VoiceUi(6, "0:14", Presence.LOADING)), with(3, mine = true).copy(voice = VoiceUi(7, "0:07", Presence.HERE)), playing = PlayingUi(5, "0:50", "2:05", 0.4f, "1,5×"))
        chat(
            "72-files", with(1).copy(files = listOf(FileUi(8, "Fahrplan 2027.pdf", "PDF · 1,2 MB", Presence.HERE))),
            with(2).copy(files = listOf(FileUi(9, "Konzertmitschnitt vom 12. Dezember.mp3", "MP3 · 48 MB", Presence.OFFERED))), with(3).copy(once = OnceUi.PHOTO), with(4).copy(once = OnceUi.VIEWED),
        )
        val poll = PollUi("Was lesen wir?", listOf(PollUi.Option("Emma", 4, true), PollUi.Option("Middlemarch", 1, false), PollUi.Option("Etwas ganz anderes, das niemand kennt", 0, false)), several = false, ended = false, votes = 5)
        chat("73-poll", with(1).copy(poll = poll))
        chat("74-poll-ended", with(1, mine = true).copy(poll = poll.copy(several = true, ended = true)))
        chat("75-card", with(1).copy(cards = listOf(CardUi("Clara Schumann", listOf("+49 151 5550102"), known = true))))
        chat("76-link", with(1).copy(text = TextUi("Lies mal https://example.org/kompakt"), link = PreviewUi("https://example.org/kompakt", "Ein Telefon, das Ruhe gibt", "Drei Monate mit dem Mudita Kompakt: was fehlt, was bleibt und was besser geworden ist.", "example.org")), with(2).copy(text = TextUi("Hier: https://www.openstreetmap.org/?mlat=52.5&mlon=13.4"), place = Place(52.5, 13.4)))
        chat("76-call", with(1).copy(text = TextUi("Komm dazu: https://signal.link/call/#key=crbn-mxzp-zprt-rxkr-mpqq-rtrr-cddc-bftt"), call = "https://signal.link/call/#key=crbn"))
        shot("77-recording") { ChatScreen(group.copy(foot = Foot.Recording("0:07")), ChatPlace(), ComposerState(), ChatActions()) }
        shot("78-photo") { CompositionLocalProvider(LocalPictures provides pictures) { PhotoScreen(photo, "Ada Lovelace", "21. Dez., 09:14", {}, {}, {}) } }
        shot("79-file") { FileMenuScreen("Fahrplan 2027.pdf", "PDF · 1,2 MB", true, {}, {}, {}) }
    }

    @Test fun attaching() {
        shot("80-attach") { AttachScreen(true, {}, {}, {}, {}, {}) }
        shot("81-send-photo") { SendPhotosScreen(picture, 1, {}, {}, { _, _ -> }) }
        shot("81-send-photos") { SendPhotosScreen(picture, 3, {}, {}, { _, _ -> }) }
        shot("82-new-poll") { NewPollScreen({}, { _, _, _ -> }) }
        val votes = VotesUi("Was lesen wir?", false, listOf(VotesUi.Option("Emma", listOf("Ada Lovelace", "Du"), true), VotesUi.Option("Middlemarch", emptyList(), false)), canEnd = true)
        shot("83-votes") { VotesScreen(votes, {}, {}, {}) }
        shot("84-voters") { VotersScreen(votes.options[0], {}) }
        val messages = (1..9L).map { PickUi(it, if (it % 2 == 0L) "Ja $it" else "Bleibt es beim Spaziergang morgen früh um zehn?", "Ada · 09:1$it") }
        shot("85-forward") { ForwardScreen(messages, setOf(7), 6, {}, { _, _ -> }, {}) }
        shot("86-forward-to") { SendToScreen("Weiterleiten an", "2 Nachrichten", listOf("Ada Lovelace", "Lesekreis", "Notiz an mich", "Clara Schumann", "Familie", "Felix Klein", "Emmy Noether").mapIndexed { i, n -> PickUi(i.toLong(), n, null) }, setOf(1), "", {}, {}, { _, _ -> }, {}) }
        shot("87-place") { PlaceScreen(PlaceUi.Found(Place(52.5, 13.4), 12, true), {}, {}, {}, {}) }
        shot("88-place-searching") { PlaceScreen(PlaceUi.Searching(15), {}, {}, {}, {}) }
        shot("89-place-off") { PlaceScreen(PlaceUi.Off, {}, {}, {}, {}) }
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
        shot("50-contacts") { ContactsScreen(listOf(ContactUi(9, "Notiz an mich", null)) + people, null, "", {}, {}, {}, {}) }
        shot("50-contacts-other") { ContactsScreen(emptyList(), "+49 151 5550109", "0151 5550109", {}, {}, {}, {}) }
        shot("51-search") { SearchScreen("Ada", FoundUi(people.take(2), 12), {}, {}, {}, {}) }
        shot("52-found") { FoundMessagesScreen("Ada", listOf(HitUi(1, 1, "Lesekreis", "Ada kommt auch", "09:12"), HitUi(2, 1, "Familie", "Hast du Ada gesehen?", "18. Dez.")), {}, {}) }
        shot("53-person") { ChatDetailsScreen(ChatDetailsUi("Ada Lovelace", "+49 151 5550100", false, true, false, "4 Wo.", true, blocked = false, hasSafetyNumber = true), ChatDetailsActions()) }
        shot("54-group") { ChatDetailsScreen(ChatDetailsUi("Lesekreis", null, false, true, false, "1 Wo.", false, blocked = false, members = 11, belongs = true), ChatDetailsActions()) }
        shot("55-duration") { DurationScreen(listOf(30L to "30 Sek.", 300L to "5 Min.", 3600L to "1 Std.", 28800L to "8 Std.", 86400L to "1 Tg.", 604800L to "1 Wo.", 2419200L to "4 Wo."), 604800, {}, {}) }
        shot("56-members") { MembersScreen(people, true, {}, {}, {}) }
        shot("57-member") { MemberScreen("Ada Lovelace", true, {}, {}, {}, {}) }
        shot("58-safety") { SafetyNumberScreen(SafetyUi("Ada Lovelace", "1234567890".repeat(6), false), {}, {}, {}) }
        shot("58-safety-code") { CodeScreen("Code zum Vergleichen", "Ada Lovelace", "x".repeat(70), {}, button = "Scannen") }
        shot("58-safety-none") { SafetyNumberScreen(SafetyUi("Ada Lovelace", null, false), {}, {}, {}) }
        shot("59-create") { CreateScreen({}, {}, {}, {}, {}, {}, {}) }
        shot("59-find-username") { FindUsernameScreen("ada.42", SaveUi(trouble = "ada.42 nutzt Signal nicht."), {}, {}, {}) }
        shot("59-find-number") { FindNumberScreen("0151 5550100", COUNTRIES.first { it.region == "DE" }, SaveUi(), {}, {}, {}, {}) }
        shot("59-country") { CountryScreen(COUNTRIES.first { it.region == "DE" }, "", {}, {}, {}) }
        shot("59-country-found") { CountryScreen(COUNTRIES.first { it.region == "DE" }, "land", {}, {}, {}) }
    }

    @Test fun groups() {
        val people = listOf("Ada Lovelace", "Bernhard Riemann", "Clara Schumann", "David Hilbert", "Emmy Noether", "Felix Klein", "Grace Hopper").mapIndexed { i, name -> ContactUi(i.toLong(), name, null) }
        shot("60-choose") { ChoosePeopleScreen("Neue Gruppe", "Weiter", people, setOf(0, 2), false, false, "", {}, {}, { _, _ -> }, {}) }
        shot("60-name") { EditTextScreen("Gruppenname", null, "", 32, SaveUi(), {}, {}, label = "Erstellen") }
        shot("61-settings") { GroupSettingsScreen(GroupSettingsUi("Lesekreis", "Wir lesen ein Buch im Monat und treffen uns am letzten Freitag.", true, true, false, true, 2, 1), GroupSettingsActions()) }
        shot("61-settings-member") { GroupSettingsScreen(GroupSettingsUi("Lesekreis", "Wir lesen ein Buch im Monat.", false, false, true, true), GroupSettingsActions()) }
        shot("62-about") { EditTextScreen("Gruppenbeschreibung", "Lesekreis", "Wir lesen ein Buch im Monat.", 480, SaveUi(trouble = "Keine Verbindung zu Signal."), {}, {}, long = true) }
        shot("63-link") { GroupLinkScreen("Lesekreis", GroupLinkUi(true, true), GroupLinkActions()) }
        shot("63-link-off") { GroupLinkScreen("Lesekreis", GroupLinkUi(false, false), GroupLinkActions()) }
        shot("64-requests") { RequestsScreen("Lesekreis", people.take(2), {}, {}) }
        shot("64-request") { RequestScreen("Ada Lovelace", "Lesekreis", {}, {}, {}) }
        shot("64-invites") { InvitesScreen("Lesekreis", listOf(ContactUi(1, "Ada Lovelace", "Eingeladen von Grace Hopper")), {}, {}) }
        shot("65-heir") { HeirScreen("Lesekreis", people, {}, {}) }
        shot("66-join") { JoinScreen(JoinUi.Group("Lesekreis", 11, "Wir lesen ein Buch im Monat.", asks = true, waiting = false), {}, {}) }
        shot("66-join-not") { JoinScreen(JoinUi.Not("Dieser Gruppen-Link ist nicht aktiv."), {}, {}) }
        shot("67-invited") {
            ChatScreen(group.copy(entries = group.entries.takeLast(4), foot = Foot.Question("Ada Lovelace hat dich in diese Gruppe eingeladen", "Ihre Mitglieder sehen deinen Namen, wenn du beitrittst.", listOf(AnswerUi("no", "Ablehnen"), AnswerUi("yes", "Beitreten")))), remember { ChatPlace() }, remember { ComposerState() }, ChatActions())
        }
    }

    @Test fun calls() {
        val people = listOf(SpeakerUi(1, "Ada Lovelace", false), SpeakerUi(2, "Grace Hopper", true), SpeakerUi(3, "Clara Schumann", false))
        shot("80-call") { CallScreen(CallUi("Ada Lovelace", "2:41", CallUi.Phase.ON), CallActions()) }
        shot("80-call-loud") { CallScreen(CallUi("Bernhard Riemann-Weierstraß", "Klingelt…", CallUi.Phase.ON, muted = true, route = RouteUi.Kind.SPEAKER), CallActions()) }
        shot("81-call-in") { CallScreen(CallUi("Ada Lovelace", "Eingehender Anruf…", CallUi.Phase.INCOMING), CallActions()) }
        shot("81-call-locked") { CallScreen(CallUi("Ada Lovelace", "Eingehender Anruf…", CallUi.Phase.INCOMING, locked = true), CallActions()) }
        shot("82-call-over") { CallScreen(CallUi("Ada Lovelace", "Keine Antwort", CallUi.Phase.OVER), CallActions()) }
        shot("83-group") { CallScreen(CallUi("Lesekreis", "1:08 · 4 im Anruf", CallUi.Phase.ON, speakers = people), CallActions()) }
        shot("83-group-alone") { CallScreen(CallUi("Lesekreis", "0:03 · 1 im Anruf", CallUi.Phase.ON, speakers = emptyList(), route = RouteUi.Kind.BLUETOOTH, manyRoutes = true), CallActions()) }
        shot("84-host") { CallScreen(CallUi("Sonntagsrunde", "1:08 · 4 im Anruf", CallUi.Phase.ON, speakers = people.map { it.copy(canRemove = true) }, asking = AskingUi(9, "Emmy Noether", 2)), CallActions()) }
        shot("84-waiting") { CallScreen(CallUi("Sonntagsrunde", "Wartet auf Einlass", CallUi.Phase.ON, speakers = emptyList(), notice = "Du trittst bei, sobald dich jemand hereinlässt."), CallActions()) }
        shot("87-links") { CallLinksScreen(listOf(CallLinkLine("Sonntagsrunde", "Genehmigung erforderlich"), CallLinkLine("Signal-Anruf", "Jeder mit Link · Gast")), {}, {}, {}, {}) }
        shot("87-link-new") { NewCallLinkScreen(SaveUi(), {}, { _, _ -> }) }
        shot("87-link-enter") { EnterCallLinkScreen("", SaveUi(trouble = "Das ist kein Anruflink."), {}, {}, {}, {}) }
        shot("88-link") { CallLinkScreen(CallLinkUi("Sonntagsrunde", "Genehmigung erforderlich · 2 im Anruf", asks = true, ours = true, kept = true), CallLinkActions()) }
        turn()
        shot("88-link-2")
        shot("88-link-guest") { CallLinkScreen(CallLinkUi("Sonntagsrunde", "Genehmigung erforderlich", asks = true, ours = false, kept = false), CallLinkActions()) }
        shot("85-routes") { RoutesScreen(listOf(RouteUi(1, RouteUi.Kind.PHONE, "Telefon"), RouteUi(2, RouteUi.Kind.SPEAKER, "Lautsprecher"), RouteUi(3, RouteUi.Kind.BLUETOOTH, "Kopfhörer Pro")), 3, {}, {}) }
        shot("86-running") { ChatScreen(group.copy(running = "Grace, Clara, David, Emmy"), remember { ChatPlace() }, remember { ComposerState() }, ChatActions()) }
    }

    @Test fun profile() {
        shot("70-profile") { ProfileScreen(ProfileUi("Emma Meier", "Unterwegs", "emma.42", true), {}, {}, {}, {}, {}) }
        shot("71-name") { NameScreen("Emma", "Meier", SaveUi(), {}, { _, _ -> }) }
        shot("72-username") { UsernameScreen("emma.42", SaveUi(trouble = "Dieser Nutzername ist vergeben."), {}, { _, _ -> }, {}) }
        shot("73-blocked") { BlockedScreen(listOf(ContactUi(1, "Ada Lovelace", null), ContactUi(2, "Lesekreis", "Gruppe")), {}, {}) }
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
        shot("30-welcome") { WelcomeScreen({}, {}) }
        shot("31-link") { LinkScreen(LinkUi.Code("sgnl://linkdevice?uuid=ZmFrZS11dWlkLWZvci1hLXBpY3R1cmU%3D&pub_key=BWFzZGZhc2RmYXNkZmFzZGZhc2RmYXNkZmFzZGZhc2Rm&capabilities=backup5"), false, {}, {}) }
        shot("32-link-adding") { LinkScreen(LinkUi.Adding, false, {}, {}) }
        shot("33-link-failed") { LinkScreen(LinkUi.Failed("Der Code war zu alt. Versuche es mit einem neuen."), true, {}, {}) }
    }

    @Test fun settings() {
        shot("40-settings") { SettingsScreen({}, {}, {}, {}, {}, {}, {}, {}, {}) }
        shot("41-account") { AccountScreen(AccountUi("+49 151 5550100", false, "Verbunden"), {}, {}, {}, {}, {}, {}) }
        shot("41-account-main") { AccountScreen(AccountUi("+49 151 5550100", true, "Verbunden"), {}, {}, {}, {}, {}, {}) }
        shot("42-connection") { ConnectionScreen(ConnectionUi("Verbunden", "09:41", "2", false), {}, {}, {}) }
        shot("43-log") { LogScreen(listOf(FactUi("09:41", "Verbunden"), FactUi("09:40", "Netz gewechselt")), {}, {}) }
        shot("44-privacy") { PrivacyScreen(PrivacyUi(true, true, false, 2), {}, {}, {}, {}, {}) }
        shot("45-chat-settings") { ChatSettingsScreen(ChatSettingsUi(false, false, VolumeKeys.DOWN_FORWARD, true, true), {}, {}, {}, {}, {}) }
        shot("46-volume-keys") { VolumeKeysScreen(VolumeKeys.DOWN_FORWARD, listOf("Tastenhelfer"), {}, {}, {}) }
        shot("46-volume-keys-trouble") { KeysTroubleScreen(listOf("Tastenhelfer"), {}, {}) }
        shot("47-unread-settings") { UnreadSettingsScreen(true, false, {}, {}, {}) }
        shot("48-about") { AboutScreen("0.1.0", "libsignal 0.110.0", {}, {}, {}) }
        shot("49-licences") { LicencesScreen(listOf(FactUi("libsignal", "AGPL-3.0"), FactUi("Kompakt Kit", "Apache-2.0")), {}, {}) }
    }

    @Test fun backups() {
        shot("90-backups") { BackupsScreen("Wöchentlich, ab 27. Dez., 02:00", "Aus", true, {}, {}, {}, {}, {}) }
        shot("90-backups-linked") { BackupsScreen("Aus", "", false, {}, {}, {}, {}, {}) }
        shot("91-local") { BackupScreen("Lokale Backups", BackupUi(true, "Wöchentlich, ab 27. Dez., 02:00", "20. Dez., 03:00 · 48 MB", folder = "Documents/SignalBackups", kept = 2), BackupActions()) }
        shot("91-local-off") { BackupScreen("Lokale Backups", BackupUi(false), BackupActions()) }
        shot("91-local-writing") { BackupScreen("Lokale Backups", BackupUi(true, "Täglich, in Kürze", "Ordner nicht verfügbar", writing = true, folder = "SignalBackups", kept = 1), BackupActions()) }
        shot("92-cloud") { BackupScreen("Cloud-Backups", BackupUi(true, "Täglich, ab 23. Dez., 02:00", "22. Dez., 03:00 · 3,2 MB"), BackupActions()) }
        shot("93-frequency") { ChoiceScreen("Häufigkeit", "Lokale Backups", listOf("Täglich", "Wöchentlich", "Nur von Hand"), 1, {}, {}) }
        shot("94-key") { RecoveryKeyScreen("uwtx6m3kf90zq2h8r5bn7c1jvd4lae0pys3guwtx6m3kf90zq2h8r5bn7c1jvd4l", {}) }
        tap("Schlüssel anzeigen")
        shot("94-key-shown")
        shot("94-key-none") { RecoveryKeyScreen(null, {}) }
        shot("95-restore") { RestoreScreen({}, {}, {}) }
        shot("95-found") { FoundBackupsScreen(listOf("20. Dez., 03:00", "13. Dez., 02:00"), {}, {}) }
        shot("96-enter-key") { EnterKeyScreen("20. Dez., 03:00", SaveUi(trouble = "Dieser Schlüssel öffnet das Backup nicht."), {}, {}) }
        shot("97-restoring") { StepScreen("Backup wiederherstellen", "Nachrichten werden gelesen… 1.234") }
        shot("97-restored") { StepScreen("Backup wiederherstellen", "Wiederhergestellt: 1.234 Nachrichten, 56 Dateien", "Fertig") }
    }

    @Test fun devices() {
        shot("98-main") { BecomeMainScreen(SaveUi(), false, {}, {}) }
        shot("98-main-code") { BecomeMainScreen(SaveUi(trouble = "Dieser Code stimmt nicht."), true, {}, {}) }
        shot("99-devices") { DevicesScreen(listOf(FactUi("Signal Desktop", "Zuletzt aktiv 20. Dez."), FactUi("Unbenanntes Gerät", "Zuletzt aktiv 1. Dez.")), null, {}, {}, {}) }
        shot("99-devices-offline") { DevicesScreen(null, "Keine Verbindung zu Signal.", {}, {}, {}) }
        shot("99-link") { LinkDeviceScreen(null, {}, {}) }
        shot("99-linking") { LinkingDeviceScreen("Verlauf wird übertragen…", "Fotos und Dateien: 12 von 340", {}) }
        shot("99-scan") { ScanScreen("Neues Gerät koppeln", picture, null, {}, {}, {}) }
        shot("99-scan-off") { ScanScreen("Neues Gerät koppeln", null, "Sotto darf die Kamera nicht benutzen. Du kannst auch ein Bild des Codes wählen.", {}, {}) }
    }
}
