// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.Bytes
import com.serigalan.sotto.core.Choice
import com.serigalan.sotto.core.get
import com.serigalan.sotto.core.self
import com.serigalan.sotto.model.Owner
import com.serigalan.sotto.model.Role
import com.serigalan.sotto.store.Call_link
import com.serigalan.sotto.store.Chat as KeptChat
import com.serigalan.sotto.store.Members
import com.serigalan.sotto.store.Person
import com.serigalan.sotto.store.SottoDb
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.signal.archive.proto.AccountData
import org.signal.archive.proto.CallLink
import org.signal.archive.proto.Chat
import org.signal.archive.proto.ChatStyle
import org.signal.archive.proto.Contact
import org.signal.archive.proto.DistributionList
import org.signal.archive.proto.DistributionListItem
import org.signal.archive.proto.Frame
import org.signal.archive.proto.Group
import org.signal.archive.proto.Recipient
import org.signal.archive.proto.ReleaseNotes
import org.signal.archive.proto.Self
import org.signal.archive.proto.StandardMessage
import org.signal.libsignal.messagebackup.MessageBackup
import org.whispersystems.signalservice.internal.storage.protos.AccountRecord
import org.whispersystems.signalservice.internal.storage.protos.OptionalBool

/** What a history is written for. It decides how much of it is of use there. */
internal enum class ArchiveFor(val check: MessageBackup.Purpose) {
    /** A folder on the phone, in which the files of messages lie beside it. */
    FOLDER(MessageBackup.Purpose.REMOTE_BACKUP),

    /** Signal's servers, without files. */
    CLOUD(MessageBackup.Purpose.REMOTE_BACKUP),

    /** Another device of the account, which takes it over right away. */
    DEVICE(MessageBackup.Purpose.DEVICE_TRANSFER),
}

/**
 * Turns what is in the database into the entries of a history in Signal's own format; [FromArchive] is the way back.
 * People, groups and chats get numbers that hold only within the file, and are written down when they are first named.
 */
internal class ToArchive(private val db: SottoDb, private val now: Long, private val goal: ArchiveFor) {
    private val out = ArrayList<Frame>()
    private val people = HashMap<Long, Long>()
    private val groups = HashMap<String, Long>()
    private val chats = HashMap<Long, KeptChat>()
    private var last = 0L
    private val self = db.self
    private val messages = ArchiveMessages(db, now, goal, this)

    /** The files that belong to it, by the name they get beside it: each with its name in the media folder. */
    val files: Map<String, String> get() = messages.files

    /** The entries made since this was last asked. */
    fun taken(): List<Frame> = out.toList().also { out.clear() }

    private fun recipient(make: (Long) -> Recipient): Long {
        val number = ++last
        out += Frame(recipient = make(number))
        return number
    }

    /** The account, and those who are part of every history. */
    fun begin() {
        out += Frame(account = account())
        people[self] = recipient { Recipient(id = it, self = Self()) }
        recipient { Recipient(id = it, releaseNotes = ReleaseNotes()) }
        // Stories do not exist here, but Signal's own apps count on the first list of who may see them.
        recipient { Recipient(id = it, distributionList = DistributionListItem(ByteArray(16).toByteString(), distributionList = DistributionList(allowReplies = true, privacyMode = DistributionList.PrivacyMode.ONLY_WITH))) }
    }

    private fun account(): AccountData {
        val record = db[AccountStorage.RECORD]?.let { AccountRecord.ADAPTER.decode(it.array) } ?: AccountRecord()
        val link = db[Account.USERNAME_LINK]?.array?.takeIf { it.size == StorageRecords.LINK }
        val color = AccountData.UsernameLink.Color.fromValue(record.usernameLink?.color?.value ?: 0)?.takeIf { it.value != 0 } ?: AccountData.UsernameLink.Color.BLUE
        val username = db[Account.USERNAME]?.ifEmpty { null }
        return AccountData(
            profileKey = db[Account.PROFILE_KEY]?.wire() ?: ByteString.EMPTY, username = username,
            usernameLink = if (link != null && username != null) AccountData.UsernameLink(link.copyOf(32).toByteString(), link.copyOfRange(32, link.size).toByteString(), color) else null,
            givenName = db[Account.GIVEN_NAME].orEmpty(), familyName = db[Account.FAMILY_NAME].orEmpty(),
            avatarUrlPath = record.avatarUrlPath, avatarUrl = record.avatarUrl, bioText = db.personQueries.byId(self).executeAsOne().about.orEmpty(),
            donationSubscriberData = record.subscriberId.takeIf { it.size > 0 }?.let { AccountData.SubscriberData(it, record.subscriberCurrencyCode, record.subscriptionManuallyCancelled) },
            accountSettings = settings(record),
        )
    }

    private fun OptionalBool.orNull(): Boolean? = when (this) {
        OptionalBool.ENABLED -> true
        OptionalBool.DISABLED -> false
        else -> null
    }

    private fun settings(record: AccountRecord): AccountData.AccountSettings {
        val load = AccountData.AutoDownloadSettings.AutoDownloadOption.WIFI
        return AccountData.AccountSettings(
            readReceipts = db[Choice.READ_RECEIPTS] ?: record.readReceipts, typingIndicators = db[Choice.TYPING] ?: record.typingIndicators,
            sealedSenderIndicators = record.sealedSenderIndicators, linkPreviews = record.linkPreviews, notDiscoverableByPhoneNumber = record.unlistedPhoneNumber,
            preferContactAvatars = record.preferContactAvatars, universalExpireTimerSeconds = record.universalExpireTimer, preferredReactionEmoji = record.preferredReactionEmoji,
            displayBadgesOnProfile = record.displayBadgesOnProfile, keepMutedChatsArchived = record.keepMutedChatsArchived,
            hasSetMyStoriesPrivacy = record.hasSetMyStoriesPrivacy, hasViewedOnboardingStory = record.hasViewedOnboardingStory, storiesDisabled = record.storiesDisabled,
            storyViewReceiptsEnabled = record.storyViewReceiptsEnabled.orNull(), hasSeenGroupStoryEducationSheet = record.hasSeenGroupStoryEducationSheet,
            hasCompletedUsernameOnboarding = record.hasCompletedUsernameOnboarding, backupTier = record.backupTier,
            phoneNumberSharingMode = if (record.phoneNumberSharingMode == AccountRecord.PhoneNumberSharingMode.EVERYBODY) AccountData.PhoneNumberSharingMode.EVERYBODY else AccountData.PhoneNumberSharingMode.NOBODY,
            allowAutomaticKeyVerification = !record.automaticKeyVerificationDisabled, hasSeenAdminDeleteEducationDialog = record.hasSeenAdminDeleteEducationDialog,
            reactionNotifications = record.reactionNotifications.orNull(), notifyForCallsIfMuted = record.notifyForCallsIfMuted.orNull(),
            notifyForMentionsIfMuted = record.notifyForMentionsIfMuted.orNull(), notifyForRepliesIfMuted = record.notifyForRepliesIfMuted.orNull(),
            showUnreadReminders = record.showUnreadReminders.orNull(), notifyWhenContactJoins = record.notifyWhenContactJoins.orNull(),
            // What only another app has a choice for stands as it does there in the beginning.
            defaultSentMediaQuality = AccountData.SentMediaQuality.STANDARD, autoDownloadSettings = AccountData.AutoDownloadSettings(load, load, load, load),
            appTheme = AccountData.AppTheme.SYSTEM, callsUseLessDataSetting = AccountData.CallsUseLessDataSetting.NEVER,
            defaultChatStyle = ChatStyle(autoBubbleColor = ChatStyle.AutomaticBubbleColor()),
        )
    }

    /** The number of a person in the file. */
    fun person(row: Long): Long = people[row] ?: recipient { number ->
        people[row] = number
        Recipient(id = number, contact = contact(db.personQueries.byId(row).executeAsOne()))
    }

    private fun name(whole: String?) = whole?.ifBlank { null }?.let { Contact.Name(given = it) }

    private fun contact(row: Person): Contact {
        val key = row.aci?.let { db.keysQueries.identityOf(Owner.ACI, it).executeAsOneOrNull()?.key }
        return Contact(
            aci = row.aci?.let(::aciBytes), pni = row.pni?.let(::aciBytes), e164 = row.number?.removePrefix("+")?.toLongOrNull(), username = row.username?.ifEmpty { null },
            blocked = row.blocked, profileKey = row.profile_key?.toByteString(), profileSharing = row.known,
            registered = if (row.gone) null else Contact.Registered(), notRegistered = if (row.gone) Contact.NotRegistered(row.profile_at) else null,
            // Names are kept in one piece here.
            profileGivenName = row.profile_name?.ifEmpty { null }, systemGivenName = row.contact_name.orEmpty(), nickname = name(row.nickname),
            identityKey = key?.toByteString(), identityState = if (row.verified && key != null) Contact.IdentityState.VERIFIED else Contact.IdentityState.DEFAULT,
        )
    }

    /** The number of a group in the file, after everyone who is in it. */
    fun group(id: String): Long {
        groups[id]?.let { return it }
        val row = db.grpQueries.byId(id).executeAsOne()
        val chat = db.chatQueries.byGroup(id).executeAsOneOrNull()
        val members = db.grpQueries.members(id).executeAsList()
        for (member in members) {
            person(member.person)
            member.added_by?.let(::person)
        }
        fun access(admins: Boolean) = if (admins) Group.AccessControl.AccessRequired.ADMINISTRATOR else Group.AccessControl.AccessRequired.MEMBER
        val snapshot = Group.GroupSnapshot(
            title = Group.GroupAttributeBlob(title = row.title), description = row.about.ifEmpty { null }?.let { Group.GroupAttributeBlob(descriptionText = it) },
            disappearingMessagesTimer = chat?.timer?.takeIf { it > 0 }?.let { Group.GroupAttributeBlob(disappearingMessagesDuration = it.toInt()) },
            accessControl = Group.AccessControl(
                attributes = access(row.admins_edit), members = access(row.admins_add), memberLabel = Group.AccessControl.AccessRequired.MEMBER,
                addFromInviteLink = when {
                    !row.link_open -> Group.AccessControl.AccessRequired.UNSATISFIABLE
                    row.link_asks -> Group.AccessControl.AccessRequired.ADMINISTRATOR
                    else -> Group.AccessControl.AccessRequired.ANY
                },
            ),
            version = row.revision.coerceAtLeast(0).toInt(), inviteLinkPassword = row.link_password?.toByteString() ?: ByteString.EMPTY, announcementsOnly = row.only_admins_write,
            members = members.filter { it.role.isIn }.mapNotNull { m -> id(m)?.let { Group.Member(userId = it, role = if (m.role == Role.ADMIN) Group.Member.Role.ADMINISTRATOR else Group.Member.Role.DEFAULT) } },
            membersPendingProfileKey = members.filter { it.role == Role.INVITED }.mapNotNull { m ->
                Group.MemberPendingProfileKey(Group.Member(userId = id(m) ?: return@mapNotNull null, role = Group.Member.Role.DEFAULT), aci(m.added_by ?: self) ?: return@mapNotNull null, m.at)
            },
            membersPendingAdminApproval = members.filter { it.role == Role.ASKING }.mapNotNull { m -> id(m)?.let { Group.MemberPendingAdminApproval(it, m.at) } },
            membersBanned = members.filter { it.role == Role.BANNED }.mapNotNull { m -> id(m)?.let { Group.MemberBanned(it, m.at) } },
        )
        return recipient { number ->
            groups[id] = number
            Recipient(id = number, group = Group(masterKey = row.master_key.toByteString(), whitelisted = chat?.request == false, blocked = row.blocked, snapshot = snapshot))
        }
    }

    /** How a group names someone: by the account, or by what stands for the phone number. */
    private fun id(member: Members): ByteString? = member.aci?.let(::aciBytes) ?: member.pni?.let { addressBytes("PNI:$it") }

    private val names = HashMap<Long, ByteString?>()

    /** The account of someone, as news of groups name them. */
    fun aci(row: Long): ByteString? = names.getOrPut(row) { db.personQueries.byId(row).executeAsOneOrNull()?.aci?.let(::aciBytes) }

    fun link(link: Call_link) {
        val key = Bytes.ofBase64(link.key)
        recipient {
            Recipient(
                id = it, callLink = CallLink(
                    rootKey = key.wire(), adminKey = link.admin_key?.toByteString(), name = link.name, expirationMs = link.expires_at,
                    restrictions = if (link.asks) CallLink.Restrictions.ADMIN_APPROVAL else CallLink.Restrictions.NONE,
                ),
            )
        }
    }

    /** A chat that is in the list, or for which something was chosen. */
    fun chat(row: KeptChat) {
        val muted = row.muted_until.takeIf { it > now }
        if (row.active_at == 0L && row.pinned == null && row.timer == 0L && muted == null) return
        val with = row.grp?.let(::group) ?: person(row.person ?: return)
        chats[row.id] = row
        out += Frame(
            chat = Chat(
                id = row.id, recipientId = with, archived = row.archived, pinnedOrder = row.pinned?.let { it.toInt() - 1 }, markedUnread = row.marked_unread, muteUntilMs = muted,
                expirationTimerMs = (row.timer * 1000).takeIf { it > 0 }, expireTimerVersion = row.timer_version.toInt(), style = ChatStyle(autoBubbleColor = ChatStyle.AutomaticBubbleColor()),
            ),
        )
    }

    /** A page of messages, in this order. */
    fun messages(ids: List<Long>) {
        for ((chat, item) in messages.items(ids)) if (chat in chats) out += Frame(chatItem = item)
    }

    companion object {
        /** The same entry with no more than what it is about, or null if there is nothing left to leave out. */
        fun simpler(frame: Frame): Frame? {
            val said = frame.chatItem?.standardMessage
            if (said != null) return Frame(chatItem = frame.chatItem!!.copy(standardMessage = StandardMessage(text = said.text?.copy(bodyRanges = emptyList()), attachments = said.attachments), revisions = emptyList())).takeIf { it != frame }
            val recipient = frame.recipient ?: return null
            val contact = recipient.contact?.run { Contact(aci = aci, pni = if (aci == null) pni else null, blocked = blocked, profileSharing = profileSharing, registered = Contact.Registered(), profileGivenName = profileGivenName, systemGivenName = systemGivenName) }
            val group = recipient.group?.run { copy(snapshot = snapshot?.run { Group.GroupSnapshot(title = title, version = version, accessControl = accessControl, members = members) }) }
            return Frame(recipient = recipient.copy(contact = contact, group = group)).takeIf { (contact != null || group != null) && it != frame }
        }
    }
}
