// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Attached
import com.serigalan.sotto.core.Bytes
import com.serigalan.sotto.core.Draft
import com.serigalan.sotto.core.GroupMember
import com.serigalan.sotto.core.GroupState
import com.serigalan.sotto.core.KnownContact
import com.serigalan.sotto.core.KnownGroup
import com.serigalan.sotto.core.KnownLink
import com.serigalan.sotto.core.MediaFiles
import com.serigalan.sotto.core.LONG_TEXT
import com.serigalan.sotto.core.Named
import com.serigalan.sotto.core.Past
import com.serigalan.sotto.core.adopt
import com.serigalan.sotto.core.chatWith
import com.serigalan.sotto.core.person
import com.serigalan.sotto.core.restore
import com.serigalan.sotto.core.self
import com.serigalan.sotto.model.AttachmentKind
import com.serigalan.sotto.model.ContactCard
import com.serigalan.sotto.model.LinkPreview
import com.serigalan.sotto.model.Mention
import com.serigalan.sotto.model.MessageState
import com.serigalan.sotto.model.Other
import com.serigalan.sotto.model.Owner
import com.serigalan.sotto.model.Poll as KeptPoll
import com.serigalan.sotto.model.Quote as KeptQuote
import com.serigalan.sotto.model.Role
import com.serigalan.sotto.model.TextSpan
import com.serigalan.sotto.model.TextStyle
import com.serigalan.sotto.store.SottoDb
import okio.ByteString
import org.signal.archive.proto.BodyRange
import org.signal.archive.proto.CallLink
import org.signal.archive.proto.Chat
import org.signal.archive.proto.ChatItem
import org.signal.archive.proto.Contact
import org.signal.archive.proto.ContactAttachment
import org.signal.archive.proto.FilePointer
import org.signal.archive.proto.Frame
import org.signal.archive.proto.Group
import org.signal.archive.proto.MessageAttachment
import org.signal.archive.proto.Poll
import org.signal.archive.proto.Quote
import org.signal.archive.proto.Reaction
import org.signal.archive.proto.Recipient
import org.signal.archive.proto.SendStatus
import org.signal.archive.proto.SimpleChatUpdate
import org.signal.archive.proto.Text
import org.whispersystems.signalservice.internal.push.AttachmentPointer

/**
 * Takes the entries of a history into the database, in their order. People and chats have numbers of their own in there,
 * which hold only within the file. What is here already is left as it is, so a history can be read twice.
 */
internal class FromArchive(private val db: SottoDb, private val now: Long) {
    private val self = db.self
    private val people = HashMap<Long, Long>()
    private val groups = HashMap<Long, String>()
    private val chats = HashMap<Long, Long>()

    /** Chats with someone who was never accepted: whatever they write is a request, until it is answered. */
    private val strangers = HashSet<Long>()
    private val events = ArchiveEvents(db, now, people)

    /** How many messages were added. */
    var added = 0
        private set

    fun take(frame: Frame) {
        frame.recipient?.let(::recipient)
        frame.chat?.let(::chat)
        frame.chatItem?.let(::message)
    }

    private fun recipient(recipient: Recipient) {
        val id = recipient.id
        val contact = recipient.contact
        val group = recipient.group
        when {
            recipient.self != null -> people[id] = self
            contact != null -> contact(contact)?.let { people[id] = it }
            group != null && !group.deletedTombstone -> group(group)?.let { groups[id] = it }
            recipient.callLink != null -> link(recipient.callLink!!)
        }
    }

    private fun name(vararg parts: String?) = parts.filter { !it.isNullOrBlank() }.joinToString(" ").ifEmpty { null }

    private fun contact(contact: Contact): Long? {
        val aci = aciOf(contact.aci, null)
        // Both are plain UUIDs here; the kind follows from the field.
        val pni = aciOf(contact.pni, null)
        val number = contact.e164?.takeIf { it > 0 }?.let { "+$it" }
        if (aci == null && pni == null && number == null) return null
        val known = aci?.let { db.personQueries.byAci(it).executeAsOneOrNull() }
        // Whoever wrote back then is to be told from someone else who writes under this name now.
        val key = contact.identityKey?.takeIf { it.size > 0 }?.toByteArray()
        if (aci != null && key != null && db.keysQueries.identityOf(Owner.ACI, aci).executeAsOneOrNull() == null) db.keysQueries.putIdentity(Owner.ACI, aci, key, now, approved = true)
        // The account's own storage knows its contacts better than a history that may be old.
        if (known != null && (known.contact_name != null || known.profile_name != null)) return db.person(aci, pni, number)
        return db.adopt(
            KnownContact(
                aci = aci, pni = pni, number = number, name = name(contact.systemGivenName, contact.systemFamilyName),
                nickname = name(contact.nickname?.given, contact.nickname?.family), profileName = name(contact.profileGivenName, contact.profileFamilyName),
                username = contact.username?.ifEmpty { null }, profileKey = contact.profileKey?.takeIf { it.size == 32 }?.kept(),
                accepted = contact.profileSharing, hidden = contact.visibility != Contact.Visibility.VISIBLE, blocked = contact.blocked,
                verified = contact.identityState == Contact.IdentityState.VERIFIED, archived = false, markedUnread = false, mutedUntil = 0,
                gone = contact.notRegistered != null,
            ),
        )
    }

    private fun group(group: Group): String? {
        val snapshot = group.snapshot
        val ref = groupRef(group.masterKey, snapshot?.version ?: 0) ?: return null
        val known = db.grpQueries.byId(ref.id).executeAsOneOrNull()
        if (known == null) {
            val chat = db.adopt(KnownGroup(ref, group.blocked, archived = false, markedUnread = false, mutedUntil = 0), now)
            if (!group.whitelisted) db.chatQueries.setRequest(true, chat)
        }
        // Without members nobody had read the group yet; the server is asked then.
        if (snapshot != null && snapshot.members.isNotEmpty()) db.adopt(ref.id, stateOf(snapshot), null, now)
        return ref.id
    }

    private fun link(link: CallLink) {
        if (link.rootKey.size == 0) return
        val key = link.rootKey.kept()
        val known = db.callLinkQueries.linkByKey(key.base64()).executeAsOneOrNull()
        db.adopt(KnownLink(key, link.adminKey?.takeIf { it.size > 0 }?.kept(), deletedAt = 0), now)
        if (known == null) db.callLinkQueries.setLinkState(link.name, link.restrictions != CallLink.Restrictions.NONE, link.expirationMs, key.base64())
    }

    /** How a group was when the history was written; it is read from the server anew once something newer is heard of. */
    private fun stateOf(group: Group.GroupSnapshot): GroupState {
        val access = group.accessControl
        val link = access?.addFromInviteLink
        val members = group.members.mapNotNull { member ->
            aciOf(member.userId, null)?.let { GroupMember(it, null, if (member.role == Group.Member.Role.ADMINISTRATOR) Role.ADMIN else Role.MEMBER) }
        }
        val invited = group.membersPendingProfileKey.mapNotNull { pending ->
            val id = serviceId(pending.member?.userId, null) ?: return@mapNotNull null
            val aci = aciOf(pending.member?.userId, null)
            GroupMember(aci, if (aci == null) id.toServiceIdString().removePrefix("PNI:") else null, Role.INVITED, null, aciOf(pending.addedByUserId, null), pending.timestamp)
        }
        val banned = group.membersBanned.mapNotNull { someone -> aciOf(someone.userId, null)?.let { GroupMember(it, null, Role.BANNED, at = someone.timestamp) } }
        val asking = group.membersPendingAdminApproval.mapNotNull { pending -> aciOf(pending.userId, null)?.let { GroupMember(it, null, Role.ASKING, at = pending.timestamp) } }
        return GroupState(
            revision = group.version.toLong(), title = group.title?.title.orEmpty(), about = group.description?.descriptionText.orEmpty(),
            timer = (group.disappearingMessagesTimer?.disappearingMessagesDuration ?: 0).toLong(), onlyAdminsWrite = group.announcementsOnly,
            adminsEdit = access?.attributes == Group.AccessControl.AccessRequired.ADMINISTRATOR, adminsAdd = access?.members == Group.AccessControl.AccessRequired.ADMINISTRATOR,
            linkPassword = group.inviteLinkPassword.takeIf { it.size > 0 }?.kept(),
            linkOpen = link == Group.AccessControl.AccessRequired.ANY || link == Group.AccessControl.AccessRequired.ADMINISTRATOR,
            linkAsks = link == Group.AccessControl.AccessRequired.ADMINISTRATOR, members = members + invited + asking + banned,
        )
    }

    private fun chat(chat: Chat) {
        val group = groups[chat.recipientId]
        val row = if (group != null) db.chatQueries.byGroup(group).executeAsOneOrNull()?.id else people[chat.recipientId]?.let(db::chatWith)
        chats[chat.id] = row ?: return
        // A chat that is in use here already has its own order and its own choices.
        if (db.chatQueries.byId(row).executeAsOne().active_at > 0) return
        if (group == null && people[chat.recipientId].let { it != self && !db.personQueries.byId(it!!).executeAsOne().known }) strangers += row
        db.chatQueries.setArchived(chat.archived, row)
        chat.pinnedOrder?.let { db.chatQueries.setPinned(it.toLong() + 1, row) }
        chat.muteUntilMs?.takeIf { it > now || it < 0 }?.let { db.chatQueries.setMuted(if (it < 0) Long.MAX_VALUE else it, row) }
        if (chat.markedUnread) db.chatQueries.setMarkedUnread(true, row)
        if (group == null) db.chatQueries.setTimer((chat.expirationTimerMs ?: 0) / 1000, chat.expireTimerVersion.toLong().coerceAtLeast(1), row)
    }

    private fun message(item: ChatItem) {
        val chat = chats[item.chatId] ?: return
        val author = people[item.authorId] ?: return
        if (item.sms) return
        val update = item.updateMessage
        if (update != null && update.simpleUpdate?.type != SimpleChatUpdate.Type.UNSUPPORTED_PROTOCOL_MESSAGE) {
            if (events.take(chat, author, item, update)) added++
            return
        }
        val said = say(item) ?: return
        // An edited message is named by the time of its first version, and by those of all others.
        val versions = item.revisions.map { it.dateSent } + item.dateSent
        val started = item.expireStartDate?.takeIf { it > 0 }
        val timer = (item.expiresInMs ?: 0) / 1000
        val past = Past(
            chat = chat, author = author, sentAt = versions.first(),
            receivedAt = (item.incoming?.dateReceived ?: item.outgoing?.dateReceived)?.takeIf { it > 0 } ?: item.dateSent,
            draft = said.draft.copy(timer = timer), quote = said.quote, unread = item.incoming?.read == false,
            expiresAt = if (started != null && timer > 0) started + timer * 1000 else null, viewed = said.viewed, edits = versions.drop(1),
            reactions = said.reactions.mapNotNull { r -> people[r.authorId]?.let { Past.Reaction(it, r.emoji, r.sentTimestamp) } },
            votes = said.votes, reached = item.outgoing?.sendStatus.orEmpty().mapNotNull(::reached),
        )
        if (!db.restore(past, now)) return
        added++
        if (chat !in strangers) return
        db.chatQueries.setRequest(author != self, chat)
        if (author == self) {
            // Writing to someone answers their request.
            strangers -= chat
            db.personQueries.byId(db.chatQueries.byId(chat).executeAsOne().person!!).executeAsOne().let { db.personQueries.setKnown(true, it.id) }
        }
    }

    private class Say(val draft: Draft, val quote: KeptQuote? = null, val reactions: List<Reaction> = emptyList(), val viewed: Boolean = false, val votes: List<Past.Vote> = emptyList())

    /** What a message says; null for what leaves nothing to show, such as a deleted one. */
    private fun say(item: ChatItem): Say? {
        item.standardMessage?.let { m ->
            val preview = m.linkPreview.firstOrNull { it.url.isNotEmpty() }
            val draft = draft(m.text).copy(files = m.attachments.mapNotNull(::file), link = preview?.let { LinkPreview(it.url, it.title?.ifEmpty { null }, it.description?.ifEmpty { null }) })
            // The text itself is only the beginning of a long one.
            val long = m.longText?.let { file(MessageAttachment(pointer = it.copy(contentType = LONG_TEXT))) }
            if (long != null) return Say(draft.copy(files = draft.files + long), m.quote?.let(::quote), m.reactions)
            return if (draft.text.isEmpty() && draft.files.isEmpty()) null else Say(draft, m.quote?.let(::quote), m.reactions)
        }
        item.viewOnceMessage?.let { return Say(Draft(files = listOfNotNull(it.attachment?.let(::file)), viewOnce = true), reactions = it.reactions, viewed = it.attachment == null) }
        item.contactMessage?.let { m -> return Say(Draft(cards = listOfNotNull(m.contact?.let(::card))), reactions = m.reactions) }
        item.stickerMessage?.let { return Say(Draft(other = Other.STICKER), reactions = it.reactions) }
        item.directStoryReplyMessage?.let { return Say(draft(it.textReply?.text).let { d -> d.copy(text = d.text.ifEmpty { item.directStoryReplyMessage!!.emoji.orEmpty() }, other = Other.STORY_REPLY) }, reactions = it.reactions) }
        item.paymentNotification?.let { return Say(Draft(other = Other.PAYMENT)) }
        item.giftBadge?.let { return Say(Draft(other = Other.GIFT)) }
        item.poll?.let { return poll(it) }
        if (item.updateMessage != null) return Say(Draft(other = Other.NEWER))
        return null
    }

    private fun draft(text: Text?): Draft = Draft(text = text?.body.orEmpty(), styles = styles(text?.bodyRanges.orEmpty()), mentions = mentions(text?.bodyRanges.orEmpty()))

    private fun styles(ranges: List<BodyRange>) = ranges.mapNotNull { range ->
        val style = when (range.style) {
            BodyRange.Style.BOLD -> TextStyle.BOLD
            BodyRange.Style.ITALIC -> TextStyle.ITALIC
            BodyRange.Style.SPOILER -> TextStyle.SPOILER
            BodyRange.Style.STRIKETHROUGH -> TextStyle.STRIKETHROUGH
            BodyRange.Style.MONOSPACE -> TextStyle.MONOSPACE
            else -> return@mapNotNull null
        }
        TextSpan(range.start, range.length, style)
    }

    private fun mentions(ranges: List<BodyRange>) = ranges.mapNotNull { range -> aciOf(range.mentionAci, null)?.let { Named(range.start, range.length, it) } }

    private fun quote(quote: Quote): KeptQuote? = KeptQuote(
        author = people[quote.authorId] ?: return null, sentAt = quote.targetSentTimestamp ?: 0, text = quote.text?.body.orEmpty(),
        mentions = mentions(quote.text?.bodyRanges.orEmpty()).map { Mention(it.start, it.length, db.person(it.aci)) },
        file = quote.attachments.firstOrNull()?.let { FromWire.kind(it.contentType.orEmpty(), voice = it.contentType == "audio/aac") } ?: AttachmentKind.PHOTO.takeIf { quote.type == Quote.Type.VIEW_ONCE },
        poll = quote.type == Quote.Type.POLL,
    )

    private fun poll(poll: Poll): Say {
        val chosen = LinkedHashMap<Long, Pair<ArrayList<Int>, Int>>()
        poll.options.forEachIndexed { i, option ->
            for (vote in option.votes) {
                val person = people[vote.voterId] ?: continue
                val (choices, count) = chosen[person] ?: (ArrayList<Int>() to 0)
                chosen[person] = choices.apply { add(i) } to maxOf(count, vote.voteCount)
            }
        }
        val draft = Draft(text = poll.question, poll = KeptPoll(poll.options.map { it.option }, poll.allowMultiple, poll.hasEnded))
        return Say(draft, reactions = poll.reactions, votes = chosen.map { (person, vote) -> Past.Vote(person, vote.first, vote.second.toLong()) })
    }

    private fun card(contact: ContactAttachment): ContactCard {
        val name = contact.name
        val whole = name(name?.prefix, name?.givenName, name?.middleName, name?.familyName, name?.suffix) ?: contact.organization
        return ContactCard(whole, contact.number.mapNotNull { it.value_.ifBlank { null } })
    }

    private fun file(attachment: MessageAttachment): Attached? {
        val file = attachment.pointer ?: return null
        val type = file.contentType?.ifEmpty { null } ?: "application/octet-stream"
        val voice = attachment.flag == MessageAttachment.Flag.VOICE_MESSAGE
        return Attached(
            kind = FromWire.kind(type, voice), contentType = type, name = file.fileName?.ifEmpty { null },
            size = (file.locatorInfo?.size ?: 0).toLong() and 0xFFFF_FFFFL, width = file.width?.toLong()?.takeIf { it > 0 }, height = file.height?.toLong()?.takeIf { it > 0 },
            duration = file.audioDurationSeconds?.let { (it * 1000).toLong() }?.takeIf { it > 0 },
            remote = pointer(file, attachment, type).encode().let { Bytes(it) },
            hash = file.locatorInfo?.plaintextHash?.takeIf { it.size == 32 }?.kept(), localKey = file.locatorInfo?.localKey?.takeIf { it.size == MediaFiles.KEY }?.kept(),
            gone = file.locatorInfo?.run { transitCdnKey.isNullOrEmpty() && localKey == null } != false,
        )
    }

    /** Written as a message would name the file, so that there is one way to load it. */
    private fun pointer(file: FilePointer, attachment: MessageAttachment, type: String): AttachmentPointer {
        val place = file.locatorInfo
        fun ByteString?.some() = this?.takeIf { it.size > 0 }
        return AttachmentPointer(
            cdnKey = place?.transitCdnKey, cdnNumber = place?.transitCdnNumber, uploadTimestamp = place?.transitTierUploadTimestamp,
            key = place?.key.some(), digest = place?.encryptedDigest.some(), size = place?.size, contentType = type, fileName = file.fileName,
            incrementalMac = file.incrementalMac.some(), chunkSize = file.incrementalMacChunkSize, width = file.width, height = file.height, blurHash = file.blurHash,
            caption = file.caption, clientUuid = attachment.clientUuid, flags = when (attachment.flag) {
                MessageAttachment.Flag.VOICE_MESSAGE -> AttachmentPointer.Flags.VOICE_MESSAGE.value
                MessageAttachment.Flag.BORDERLESS -> AttachmentPointer.Flags.BORDERLESS.value
                MessageAttachment.Flag.GIF -> AttachmentPointer.Flags.GIF.value
                else -> null
            },
        )
    }

    private fun reached(status: SendStatus): Past.Reached? {
        val person = people[status.recipientId]?.takeIf { it != self } ?: return null
        val sealed = status.sent?.sealedSender ?: status.delivered?.sealedSender ?: status.read?.sealedSender ?: status.viewed?.sealedSender ?: false
        val state = when {
            status.read != null || status.viewed != null -> MessageState.READ
            status.delivered != null -> MessageState.DELIVERED
            status.skipped != null -> return null
            status.failed != null -> MessageState.FAILED
            else -> MessageState.SENT
        }
        return Past.Reached(person, state, status.timestamp, sealed)
    }
}
