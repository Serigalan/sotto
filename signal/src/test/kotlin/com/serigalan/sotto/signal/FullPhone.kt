// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.Attached
import com.serigalan.sotto.core.Bytes
import com.serigalan.sotto.core.Draft
import com.serigalan.sotto.core.GroupRef
import com.serigalan.sotto.core.LONG_TEXT
import com.serigalan.sotto.core.MediaFiles
import com.serigalan.sotto.core.Named
import com.serigalan.sotto.core.Past
import com.serigalan.sotto.core.addEvent
import com.serigalan.sotto.core.chatOf
import com.serigalan.sotto.core.chatWith
import com.serigalan.sotto.core.get
import com.serigalan.sotto.core.person
import com.serigalan.sotto.core.restore
import com.serigalan.sotto.core.self
import com.serigalan.sotto.core.set
import com.serigalan.sotto.model.AttachmentKind
import com.serigalan.sotto.model.AttachmentState
import com.serigalan.sotto.model.CallResult
import com.serigalan.sotto.model.ContactCard
import com.serigalan.sotto.model.Event
import com.serigalan.sotto.model.GroupNews
import com.serigalan.sotto.model.LinkPreview
import com.serigalan.sotto.model.Mention
import com.serigalan.sotto.model.MessageState
import com.serigalan.sotto.model.Other
import com.serigalan.sotto.model.Owner
import com.serigalan.sotto.model.Poll
import com.serigalan.sotto.model.Quote
import com.serigalan.sotto.model.Role
import com.serigalan.sotto.model.Standing
import com.serigalan.sotto.model.TextSpan
import com.serigalan.sotto.model.TextStyle
import com.serigalan.sotto.store.SottoDb
import okio.ByteString.Companion.toByteString
import org.signal.libsignal.protocol.IdentityKeyPair
import org.whispersystems.signalservice.internal.push.AttachmentPointer

/** One of everything a phone can hold, for whoever has to write all of it down or show it. */
internal class FullPhone(private val db: SottoDb, private val media: MediaFiles, private val start: Long) {
    val ada = FakeSignal.aci()
    val grace = FakeSignal.aci()
    val stranger = FakeSignal.aci()
    val formerly = FakeSignal.aci()
    val bothering = FakeSignal.aci()
    val pniOnly = FakeSignal.aci()
    val adaKey = IdentityKeyPair.generate().publicKey.serialize()
    val group = ByteArray(32) { 5 }
    private val self = db.self
    private var at = start

    private fun next(): Long { at += 1_000; return at }

    fun fill() = with(db) {
        val withAda = person(ada, FakeSignal.aci(), "+491510000001").let { ada ->
            personQueries.setContact("Ada Lovelace", "Adi", true, ada)
            personQueries.setProfile("Ada", "rechnet", 5, ada)
            personQueries.setProfileKey(ByteArray(32) { 1 }, ada)
            personQueries.setUsername("ada.42", ada)
            keysQueries.putIdentity(Owner.ACI, this@FullPhone.ada, adaKey, start, true)
            personQueries.setVerified(true, ada)
            chatWith(ada)
        }
        person(grace).let { personQueries.setProfile("Grace", null, 5, it); personQueries.setKnown(true, it) }
        person(null, pniOnly, "+491510000009").let { personQueries.setContact("Nur Nummer", null, true, it) }
        person(formerly).let { personQueries.setContact("Früher", null, true, it); personQueries.setGone(true, start, it) }
        person(bothering).let { personQueries.setProfile("Werbung", null, 5, it); personQueries.setBlocked(true, it) }
        chatQueries.setPinned(1, withAda)
        chatQueries.setTimer(604_800, 4, withAda)
        letters(withAda, person(ada))
        notes(chatWith(self))
        strange(chatWith(person(stranger)), person(stranger))
        val lost = chatWith(person(formerly))
        chatQueries.setArchived(true, lost)
        chatQueries.setMuted(Long.MAX_VALUE, lost)
        written(lost, person(formerly), "Tschüss")
        circle()
        callLinkQueries.addLink(Bytes(ByteArray(16) { (it + 1).toByte() }).base64(), ByteArray(32) { 6 }, start)
        callLinkQueries.setLinkState("Stammtisch", true, start + 90L * 24 * 3_600_000, Bytes(ByteArray(16) { (it + 1).toByte() }).base64())
        this[Account.GIVEN_NAME] = "Emma"
        this[Account.USERNAME] = "emma.07"
        this[Account.USERNAME_LINK] = Bytes(ByteArray(48) { 9 })
    }

    private fun SottoDb.written(chat: Long, author: Long, text: String, change: (Past) -> Past = { it }): Long {
        val sent = next()
        val past = Past(
            chat, author, sent, sent + 20, Draft(text), unread = false,
            reached = if (author == self) listOfNotNull(chatQueries.byId(chat).executeAsOne().person?.takeIf { it != self }?.let { Past.Reached(it, MessageState.READ, sent + 500, true) }) else emptyList(),
        )
        check(restore(change(past), start)) { "not added: $text" }
        return messageQueries.named(author, sent).executeAsOne().id
    }

    private fun Past.with(draft: Draft = this.draft, quote: Quote? = null, unread: Boolean = false, edits: List<Long> = emptyList(), viewed: Boolean = false, expiresAt: Long? = null, votes: List<Past.Vote> = emptyList(), reactions: List<Past.Reaction> = emptyList(), reached: List<Past.Reached> = this.reached) =
        Past(chat, author, sentAt, receivedAt, draft, quote, unread, expiresAt, viewed, edits, reactions, votes, reached)

    private fun pointer(name: String, size: Int, type: String) = AttachmentPointer(
        cdnKey = name, cdnNumber = 3, uploadTimestamp = start, key = ByteArray(64) { 3 }.toByteString(), digest = ByteArray(32) { 4 }.toByteString(), size = size, contentType = type,
    ).encode().let(::Bytes)

    /** A file as it is before it was loaded. */
    private fun offered(kind: AttachmentKind, type: String, name: String?, size: Int) = Attached(kind, type, name, size.toLong(), width = 800.takeIf { kind == AttachmentKind.PHOTO }?.toLong(), height = 600.takeIf { kind == AttachmentKind.PHOTO }?.toLong(), remote = pointer("cdn-$size", size, type))

    /** Puts what a file holds on the phone. */
    private fun SottoDb.load(message: Long, place: Int, bytes: ByteArray) {
        val row = attachmentQueries.of(message).executeAsList()[place]
        val kept = media.keep(bytes.inputStream())
        attachmentQueries.setFile(kept.name, kept.key.array, kept.hash.array, kept.size, row.id)
        attachmentQueries.setRemote(AttachmentPointer.ADAPTER.decode(row.remote!!).copy(key = kept.key.wire()).encode(), row.id)
    }

    private fun SottoDb.letters(chat: Long, ada: Long) {
        val question = next().let { at = it; written(chat, self, "Kommst du mit ins Kino?") { it.with(Draft("Kommst du mit ins Kino?", styles = listOf(TextSpan(16, 6, TextStyle.BOLD))), reactions = listOf(Past.Reaction(ada, "👍", it.sentAt + 70), Past.Reaction(self, "🎬", it.sentAt + 90))) } }
        val asked = messageQueries.byId(question).executeAsOne().sent_at
        written(chat, ada, "Ja, gern") { it.with(quote = Quote(self, asked, "Kommst du mit ins Kino?"), edits = listOf(it.sentAt + 100, it.sentAt + 200)) }
        val photo = written(chat, ada, "Schau") { it.with(Draft("Schau", files = listOf(offered(AttachmentKind.PHOTO, "image/jpeg", null, 700), offered(AttachmentKind.PHOTO, "image/jpeg", null, 900)))) }
        load(photo, 0, ByteArray(700) { it.toByte() })
        val voice = written(chat, self, "") { it.with(Draft(files = listOf(offered(AttachmentKind.VOICE, "audio/aac", null, 4000)))) }
        load(voice, 0, ByteArray(4000) { 7 })
        attachmentQueries.setDuration(2_500, attachmentQueries.of(voice).executeAsList()[0].id)
        val gone = written(chat, ada, "") { it.with(Draft(files = listOf(offered(AttachmentKind.FILE, "application/pdf", "Rechnung.pdf", 5000)))) }
        attachmentQueries.setState(AttachmentState.GONE, attachmentQueries.of(gone).executeAsList()[0].id)
        written(chat, ada, "zum Foto") { it.with(quote = Quote(self, asked + 1, file = AttachmentKind.VOICE)) }
        written(chat, ada, "zu etwas, das man nicht zitieren kann") { it.with(quote = Quote(ada, asked + 2)) }
        written(chat, ada, "https://example.org/a") { it.with(Draft("https://example.org/a", link = LinkPreview("https://example.org/a", "Ein Titel", "Worum es geht"))) }
        written(chat, ada, "") { it.with(Draft(cards = listOf(ContactCard("Emmy Noether", listOf("+4930123456", "0151 23456"))))) }
        written(chat, ada, "") { it.with(Draft(files = listOf(offered(AttachmentKind.PHOTO, "image/jpeg", null, 800)), viewOnce = true)) }
        written(chat, ada, "") { it.with(Draft(viewOnce = true), viewed = true) }
        written(chat, ada, "") { it.with(Draft(other = Other.STICKER)) }
        written(chat, ada, "") { it.with(Draft(other = Other.NEWER)) }
        written(chat, ada, "Schöne Geschichte") { it.with(Draft("Schöne Geschichte", other = Other.STORY_REPLY)) }
        written(chat, ada, "Lang ".repeat(3_000))
        written(chat, ada, "Der Anfang") { it.with(Draft("Der Anfang", files = listOf(offered(AttachmentKind.FILE, LONG_TEXT, null, 9_000)))) }
        written(chat, ada, "Bleibt eine Woche") { it.with(Draft("Bleibt eine Woche", timer = 604_800), expiresAt = start + 604_800_000) }
        written(chat, ada, "Gleich weg") { it.with(Draft("Gleich weg", timer = 3_600), expiresAt = start + 3_600_000) }
        written(chat, ada, "Noch nicht gelesen") { it.with(Draft("Noch nicht gelesen", timer = 604_800), unread = true) }
        for ((i, state) in listOf(MessageState.SENT, MessageState.DELIVERED, MessageState.FAILED).withIndex()) written(chat, self, "Stand $i") { it.with(reached = listOf(Past.Reached(ada, state, it.sentAt + 300, false))) }
        for ((result, video) in listOf(CallResult.MISSED to false, CallResult.DECLINED to false, CallResult.ANSWERED to true, CallResult.PLACED to true)) {
            val sent = next()
            addEvent(chat, if (result == CallResult.PLACED) self else ada, Event.Call(video, group = false, result, id = sent), sent, sent, unread = result == CallResult.MISSED)
        }
        for (event in listOf(Event.Timer(604_800), Event.NewKey)) next().let { addEvent(chat, ada, event, it, it) }
    }

    private fun SottoDb.notes(chat: Long) {
        written(chat, self, "Milch kaufen")
    }

    private fun SottoDb.strange(chat: Long, who: Long) {
        written(chat, who, "Hallo, kennen wir uns?") { it.with(unread = true) }
        chatQueries.setRequest(true, chat)
    }

    private fun SottoDb.circle() {
        val ada = person(ada)
        val grace = person(grace)
        val ref = GroupRef(groupId(group)!!, Bytes(group), 7)
        val chat = chatOf(ref)
        grpQueries.setState(7, "Lesekreis", "Jeden Dienstag", false, true, false, ByteArray(16) { 2 }, true, true, Standing.ADMIN, null, ref.id)
        chatQueries.setTimer(86_400 * 28, 1, chat)
        grpQueries.putMember(ref.id, self, Role.ADMIN, null, 0)
        grpQueries.putMember(ref.id, ada, Role.MEMBER, null, 0)
        grpQueries.putMember(ref.id, grace, Role.MEMBER, null, 0)
        grpQueries.putMember(ref.id, person(null, pniOnly), Role.INVITED, ada, start)
        grpQueries.putMember(ref.id, person(stranger), Role.ASKING, null, start)
        grpQueries.putMember(ref.id, person(bothering), Role.BANNED, null, start)
        val news = listOf(
            Event.Group(GroupNews.CREATED, ada), Event.Group(GroupNews.NAMED, ada, text = "Lesekreis"), Event.Group(GroupNews.DESCRIBED, ada), Event.Group(GroupNews.ADDED, ada, listOf(self, grace)),
            Event.Group(GroupNews.JOINED, grace, listOf(grace)), Event.Group(GroupNews.LEFT, grace, listOf(grace)), Event.Group(GroupNews.REMOVED, ada, listOf(grace)), Event.Group(GroupNews.INVITED, ada, listOf(self)),
            Event.Group(GroupNews.ASKED, person(stranger), listOf(person(stranger))), Event.Group(GroupNews.MADE_ADMIN, ada, listOf(self)), Event.Group(GroupNews.NO_ADMIN, self, listOf(ada)),
            Event.Group(GroupNews.LINK_CHANGED, self), Event.Group(GroupNews.UPDATED, ada), Event.Timer(86_400 * 28),
            Event.Call(group = true, result = CallResult.NOTED, id = 71), Event.Call(group = true, result = CallResult.MISSED, id = 72), Event.Call(group = true, result = CallResult.DECLINED, id = 73),
            Event.Call(group = true, result = CallResult.ANSWERED, id = 74), Event.Call(group = true, result = CallResult.PLACED, id = 75),
        )
        for (event in news) next().let { addEvent(chat, (event as? Event.Group)?.by ?: ada, event, it, it) }
        written(chat, ada, "Hallo ￼, liest du mit?") { it.with(Draft("Hallo ￼, liest du mit?", mentions = listOf(Named(6, 1, this@FullPhone.grace)))) }
        written(chat, self, "An alle") { it.with(reached = listOf(Past.Reached(ada, MessageState.READ, it.sentAt + 9, true), Past.Reached(grace, MessageState.DELIVERED, it.sentAt + 8, true))) }
        // From another device of ours that did not say whom it reached.
        written(chat, self, "Wer weiß an wen") { it.with(reached = emptyList()) }
        val poll = written(chat, grace, "Was lesen wir?") {
            it.with(Draft("Was lesen wir?", poll = Poll(listOf("Emma", "Middlemarch", "Stolz und Vorurteil"), several = true, ended = true)), votes = listOf(Past.Vote(self, listOf(0), 1), Past.Vote(ada, listOf(0, 2), 3)))
        }
        val asked = messageQueries.byId(poll).executeAsOne().sent_at
        written(chat, ada, "Gute Frage") { it.with(quote = Quote(grace, asked, "Was lesen wir, ￼?", listOf(Mention(15, 1, self)), poll = true)) }
        next().let { addEvent(chat, grace, Event.PollEnded("Was lesen wir?"), it, it) }
        // A group nobody has read yet, one that wants to be answered, and one we left.
        chatOf(GroupRef(groupId(ByteArray(32) { 8 })!!, Bytes(ByteArray(32) { 8 }), 0)).let { new -> next().let { addEvent(new, ada, Event.Group(GroupNews.ADDED, ada, listOf(self)), it, it) }; chatQueries.setRequest(true, new) }
        val left = GroupRef(groupId(ByteArray(32) { 9 })!!, Bytes(ByteArray(32) { 9 }), 3)
        val old = chatOf(left)
        grpQueries.setState(3, "Alte Gruppe", "", true, false, false, null, false, false, Standing.GONE, null, left.id)
        grpQueries.putMember(left.id, ada, Role.ADMIN, null, 0)
        next().let { addEvent(old, self, Event.Group(GroupNews.LEFT, self, listOf(self)), it, it) }
    }

    companion object {
        /** All that can be seen of a phone, in words that do not depend on how its database numbers things. Stickers are left out: a history of ours cannot hold them. */
        fun picture(db: SottoDb): String = with(db) {
            fun name(person: Long?) = person?.let { p -> personQueries.byId(p).executeAsOne().let { it.aci ?: it.pni ?: it.number } }
            buildString {
                for (id in personQueries.familiar().executeAsList().sortedBy { name(it) }) {
                    val p = personQueries.byId(id).executeAsOne()
                    val key = p.aci?.let { keysQueries.identityOf(Owner.ACI, it).executeAsOneOrNull()?.key?.contentHashCode() }
                    if (id != self) appendLine("person ${name(id)} ${p.pni} ${p.number} | ${p.nickname} | ${p.contact_name} | ${p.profile_name} | ${p.username} | ${p.profile_key?.contentHashCode()} known=${p.known} blocked=${p.blocked} verified=${p.verified} gone=${p.gone} key=$key")
                }
                for (chat in chatQueries.overview().executeAsList()) {
                    val row = chatQueries.byId(chat.id).executeAsOne()
                    val group = row.grp?.let { grpQueries.byId(it).executeAsOne() }
                    appendLine("chat ${name(row.person) ?: row.grp} pinned=${row.pinned} archived=${row.archived} muted=${row.muted_until} request=${row.request} timer=${row.timer} v${if (group == null) row.timer_version else 0} unread=${chat.unread}")
                    if (group != null) {
                        appendLine("  ${group.title} | ${group.about} | ${group.revision.coerceAtLeast(0)} ${group.standing} ${group.only_admins_write} ${group.admins_edit} ${group.admins_add} ${group.link_open} ${group.link_asks} ${group.link_password?.contentHashCode()}")
                        for (m in grpQueries.members(group.id).executeAsList().sortedBy { name(it.person) }) appendLine("  member ${name(m.person)} ${m.role} ${name(m.added_by)}")
                    }
                    for (m in messageQueries.newest(row.id, 1000).executeAsList().reversed()) {
                        val d = m.details
                        if (d.other == Other.STICKER) continue
                        appendLine("  ${name(m.author)} ${m.outgoing} ${m.sent_at} ${m.kind} ${m.state} '${m.body.take(60)}'${m.body.length} unread=${m.unread} timer=${m.timer} until=${m.expires_at} edited=${m.edited_at} viewed=${m.viewed}")
                        val event = when (val e = d.event) {
                            is Event.Group -> "${e.what} ${if (e.what in setOf(GroupNews.JOINED, GroupNews.LEFT, GroupNews.ASKED)) "" else name(e.by)} ${e.people.map(::name)} ${e.text}"
                            else -> e?.toString()
                        }
                        val quote = d.quote?.takeIf { it.text.isNotEmpty() || it.file != null }?.let { "${name(it.author)} ${it.sentAt} ${it.text} ${it.mentions.map { m -> name(m.person) }} ${it.file} ${it.poll}" }
                        appendLine("    ${d.styles} ${d.mentions.map { "${it.start} ${it.length} ${name(it.person)}" }} quote=$quote ${d.link} ${d.cards} ${d.poll} ${d.other} event=$event")
                        for (f in attachmentQueries.of(m.id).executeAsList()) appendLine("    file ${f.kind} ${f.content_type} ${f.name} ${f.size.takeIf { f.state != AttachmentState.GONE }} ${f.width}x${f.height} ${f.duration} ${f.state} ${f.file_hash?.contentHashCode()}")
                        for (r in messageQueries.reactions(m.id).executeAsList()) appendLine("    ${r.emoji} ${name(r.person)} ${r.sent_at}")
                        for (r in messageQueries.deliveries(m.id).executeAsList()) appendLine("    to ${name(r.person)} ${r.state} ${r.was_sealed} ${r.delivered_at} ${r.read_at}")
                        for (v in messageQueries.votes(m.id).executeAsList().sortedBy { it.count }) appendLine("    vote ${name(v.person)} ${v.count} ${v.choices}")
                    }
                }
                for (link in callLinkQueries.links().executeAsList()) appendLine("link ${link.key} ${link.name} ${link.asks} ${link.expires_at} ${link.admin_key?.contentHashCode()}")
            }
        }
    }
}
