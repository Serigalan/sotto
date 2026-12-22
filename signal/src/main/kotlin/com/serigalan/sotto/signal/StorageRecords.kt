// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.Bytes
import com.serigalan.sotto.core.Choice
import com.serigalan.sotto.core.KnownAccount
import com.serigalan.sotto.core.KnownContact
import com.serigalan.sotto.core.KnownGroup
import com.serigalan.sotto.core.chatWith
import com.serigalan.sotto.core.get
import com.serigalan.sotto.core.self
import com.serigalan.sotto.model.Owner
import com.serigalan.sotto.store.Call_link
import com.serigalan.sotto.store.Person
import com.serigalan.sotto.store.SottoDb
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.whispersystems.signalservice.internal.storage.protos.AccountRecord
import org.whispersystems.signalservice.internal.storage.protos.CallLinkRecord
import org.whispersystems.signalservice.internal.storage.protos.ContactRecord
import org.whispersystems.signalservice.internal.storage.protos.GroupV2Record

/**
 * What stands in the records of the account's storage, and how a record looks after something was changed here. Fields
 * this version does not know stay in the record as they are.
 */
internal object StorageRecords {
    /** What names a link to a username: 32 bytes that open it, and 16 under which the server keeps it. */
    private const val LINK = 48

    private fun name(vararg parts: String?) = parts.filter { !it.isNullOrBlank() }.joinToString(" ").ifEmpty { null }

    fun contact(record: ContactRecord) = KnownContact(
        aci = aciOf(record.aciBinary, record.aci), pni = record.pniBinary.takeIf { it.size == 16 }?.let { aciOf(it, null) } ?: record.pni.removePrefix("PNI:").ifEmpty { null },
        number = record.e164.ifEmpty { null }, name = name(record.systemGivenName, record.systemFamilyName),
        nickname = name(record.nickname?.given, record.nickname?.family), profileName = name(record.givenName, record.familyName),
        username = record.username.ifEmpty { null }, profileKey = record.profileKey.takeIf { it.size == 32 }?.kept(),
        accepted = record.whitelisted, hidden = record.hidden, blocked = record.blocked, verified = record.identityState == ContactRecord.IdentityState.VERIFIED,
        archived = record.archived, markedUnread = record.markedUnread, mutedUntil = record.mutedUntilTimestamp, gone = record.unregisteredAtTimestamp > 0,
    )

    /** Whom a record is about, if they are known here. */
    fun SottoDb.rowOf(record: ContactRecord): Person? = contact(record).let { known ->
        known.aci?.let { personQueries.byAci(it).executeAsOneOrNull() } ?: known.pni?.let { personQueries.byPni(it).executeAsOneOrNull() }
            ?: known.number?.let { personQueries.byNumber(it).executeAsOneOrNull() }
    }

    /** The record of someone as it is after what was changed here; for someone without one so far, a new one. */
    fun SottoDb.changed(record: ContactRecord, person: Long): ContactRecord {
        val row = personQueries.byId(person).executeAsOne()
        val chat = chatQueries.byPerson(person).executeAsOneOrNull()
        val aci = row.aci
        val pni = row.pni
        val verified = record.identityState == ContactRecord.IdentityState.VERIFIED
        val key = if (aci != null && row.verified) keysQueries.identityOf(Owner.ACI, aci).executeAsOneOrNull()?.key else null
        return record.copy(
            aci = aci ?: record.aci, aciBinary = aci?.let(::aciBytes) ?: record.aciBinary,
            pni = pni ?: record.pni, pniBinary = pni?.let(::aciBytes) ?: record.pniBinary, e164 = row.number ?: record.e164,
            profileKey = row.profile_key?.toByteString() ?: record.profileKey, identityKey = key?.toByteString() ?: record.identityKey,
            blocked = row.blocked, whitelisted = row.known, hidden = record.hidden && !row.known,
            identityState = if (row.verified) ContactRecord.IdentityState.VERIFIED else if (verified) ContactRecord.IdentityState.DEFAULT else record.identityState,
            archived = chat?.archived ?: record.archived, markedUnread = chat?.marked_unread ?: record.markedUnread, mutedUntilTimestamp = chat?.muted_until ?: record.mutedUntilTimestamp,
        )
    }

    fun group(record: GroupV2Record): KnownGroup? = groupRef(record.masterKey, 0)?.let {
        KnownGroup(it, record.blocked, record.archived, record.markedUnread, record.mutedUntilTimestamp)
    }

    fun SottoDb.changed(record: GroupV2Record, group: String): GroupV2Record {
        val row = grpQueries.byId(group).executeAsOne()
        val chat = chatQueries.byGroup(group).executeAsOne()
        return record.copy(blocked = row.blocked, whitelisted = !chat.request, archived = chat.archived, markedUnread = chat.marked_unread, mutedUntilTimestamp = chat.muted_until)
    }

    fun SottoDb.changed(link: Call_link): CallLinkRecord = if (link.deleted_at > 0) CallLinkRecord(rootKey = Bytes.ofBase64(link.key).wire(), deletedAtTimestampMs = link.deleted_at)
    else CallLinkRecord(rootKey = Bytes.ofBase64(link.key).wire(), adminPasskey = link.admin_key?.toByteString() ?: ByteString.EMPTY)

    fun account(record: AccountRecord) = KnownAccount(
        givenName = record.givenName, familyName = record.familyName, username = record.username,
        usernameLink = record.usernameLink?.let { Bytes(it.entropy.toByteArray() + it.serverId.toByteArray()) }?.takeIf { it.size == LINK }, profileKey = record.profileKey.takeIf { it.size == 32 }?.kept(),
        readReceipts = record.readReceipts, typing = record.typingIndicators, notesArchived = record.noteToSelfArchived, notesMarkedUnread = record.noteToSelfMarkedUnread,
        pins = record.pinnedConversations.mapNotNull(::pin),
    )

    private fun pin(pin: AccountRecord.PinnedConversation): KnownAccount.Pin? {
        val group = pin.groupMasterKey
        return if (group != null) groupId(group.toByteArray())?.let(KnownAccount.Pin::Group)
        else pin.contact?.let { aciOf(it.serviceIdBinary, it.serviceId) }?.let(KnownAccount.Pin::Person)
    }

    fun SottoDb.changed(record: AccountRecord): AccountRecord {
        val notes = chatQueries.byId(chatWith(self)).executeAsOne()
        val pins = chatQueries.pins().executeAsList().mapNotNull { id ->
            val chat = chatQueries.byId(id).executeAsOne()
            val group = chat.grp
            if (group != null) AccountRecord.PinnedConversation(groupMasterKey = grpQueries.byId(group).executeAsOne().master_key.toByteString())
            else {
                val person = personQueries.byId(chat.person!!).executeAsOne()
                val aci = person.aci ?: return@mapNotNull null
                AccountRecord.PinnedConversation(contact = AccountRecord.PinnedConversation.Contact(serviceId = aci, e164 = person.number.orEmpty(), serviceIdBinary = aciBytes(aci)))
            }
        }
        val username = this[Account.USERNAME] ?: record.username
        val link = this[Account.USERNAME_LINK]?.array?.takeIf { it.size == LINK }?.let {
            AccountRecord.UsernameLink(it.copyOf(32).toByteString(), it.copyOfRange(32, LINK).toByteString(), record.usernameLink?.color ?: AccountRecord.UsernameLink.Color.UNKNOWN)
        }
        return record.copy(
            // Pins of a kind that is not shown here must not get lost.
            pinnedConversations = pins + record.pinnedConversations.filter { pin(it) == null },
            readReceipts = this[Choice.READ_RECEIPTS] ?: record.readReceipts, typingIndicators = this[Choice.TYPING] ?: record.typingIndicators,
            givenName = this[Account.GIVEN_NAME] ?: record.givenName, familyName = this[Account.FAMILY_NAME] ?: record.familyName,
            username = username, usernameLink = link ?: record.usernameLink?.takeIf { username.isNotEmpty() }, noteToSelfArchived = notes.archived, noteToSelfMarkedUnread = notes.marked_unread,
        )
    }
}
