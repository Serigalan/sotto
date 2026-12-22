// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.AccountKeys
import com.serigalan.sotto.core.Ask
import com.serigalan.sotto.core.Attached
import com.serigalan.sotto.core.BlockedList
import com.serigalan.sotto.core.Bytes
import com.serigalan.sotto.core.CallSignal
import com.serigalan.sotto.core.CallSignals
import com.serigalan.sotto.core.Choices
import com.serigalan.sotto.core.ContactGone
import com.serigalan.sotto.core.Content
import com.serigalan.sotto.core.Deleted
import com.serigalan.sotto.core.DeletedForMe
import com.serigalan.sotto.core.Draft
import com.serigalan.sotto.core.Edited
import com.serigalan.sotto.core.GroupCallNews
import com.serigalan.sotto.core.GroupChanged
import com.serigalan.sotto.core.GroupRef
import com.serigalan.sotto.core.KeyShown
import com.serigalan.sotto.core.Mark
import com.serigalan.sotto.core.MembersErased
import com.serigalan.sotto.core.Named
import com.serigalan.sotto.core.Nothing
import com.serigalan.sotto.core.OnceOpened
import com.serigalan.sotto.core.PollClosed
import com.serigalan.sotto.core.Quoted
import com.serigalan.sotto.core.Reacted
import com.serigalan.sotto.core.ReadAgain
import com.serigalan.sotto.core.ReadCopy
import com.serigalan.sotto.core.Receipt
import com.serigalan.sotto.core.RequestAnswered
import com.serigalan.sotto.core.SentCopy
import com.serigalan.sotto.core.TimerSet
import com.serigalan.sotto.core.Typing
import com.serigalan.sotto.core.VerifiedCopy
import com.serigalan.sotto.core.Voted
import com.serigalan.sotto.core.Written
import com.serigalan.sotto.model.AttachmentKind
import com.serigalan.sotto.model.ContactCard
import com.serigalan.sotto.model.LinkPreview
import com.serigalan.sotto.model.Poll
import com.serigalan.sotto.model.TextSpan
import com.serigalan.sotto.model.TextStyle
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.signal.libsignal.protocol.IdentityKeyPair
import org.whispersystems.signalservice.internal.push.AttachmentPointer
import org.whispersystems.signalservice.internal.push.Content as WireContent

/** Everything Sotto can say comes out as it went in. */
class WireTest {
    private val ada = "11111111-2222-4333-8444-555555555555"
    private val ben = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"
    private val key = Bytes(ByteArray(32) { 5 })
    private val group = GroupRef(groupId(key.array)!!, key, 7)
    private val file = AttachmentPointer(
        cdnKey = "abc", cdnNumber = 3, contentType = "image/jpeg", size = 1234, width = 40, height = 30, fileName = "a.jpg", key = ByteArray(64).toByteString(),
    )
    private val draft = Draft(
        text = "Hallo ￼, *fett*", styles = listOf(TextSpan(9, 6, TextStyle.BOLD)), mentions = listOf(Named(6, 1, ben)),
        quote = Quoted(ada, 5, "davor", file = AttachmentKind.PHOTO),
        files = listOf(Attached(AttachmentKind.PHOTO, "image/jpeg", "a.jpg", 1234, 40, 30, null, Bytes(file.encode()))),
        link = LinkPreview("https://example.org", "Titel", "Mehr"), cards = listOf(ContactCard("Cem", listOf("+49151"))), timer = 3600, timerVersion = 4,
    )

    private fun same(content: Content) {
        val bytes = ToWire(key.wire()).write(content, 99).encode()
        assertEquals(content, FromWire.read(WireContent.ADAPTER.decode(bytes)))
    }

    @Test fun whatIsSaidInChats() {
        same(Written(null, draft))
        same(Written(group, Draft("Hallo")))
        same(Written(group, Draft("Wohin?", poll = Poll(listOf("Berg", "See"), several = true))))
        same(Written(null, Draft(files = draft.files, viewOnce = true)))
        same(Edited(null, 12, Draft("besser")))
        same(Reacted(group, ben, 3, "👍", gone = false))
        same(Reacted(null, ben, 3, "👍", gone = true))
        same(Deleted(null, 8))
        same(Deleted(group, 8, ben))
        same(MembersErased(group, listOf(ben)))
        same(Voted(group, ada, 8, listOf(0, 2), 3))
        same(PollClosed(group, 8))
        same(TimerSet(null, 604_800, 2))
        same(KeyShown(null))
        same(GroupChanged(group.copy(change = Bytes(byteArrayOf(1)))))
        same(GroupCallNews(group, "era"))
    }

    @Test fun signsAndCalls() {
        same(Typing(null, started = true))
        same(Typing(group.id, started = false))
        for (kind in Receipt.Kind.entries) same(Receipt(kind, listOf(1, 2)))
        same(Nothing)
        same(CallSignals(listOf(CallSignal(CallSignal.Kind.OFFER, 5, key)), 1))
        same(CallSignals(listOf(CallSignal(CallSignal.Kind.ICE, 5, key), CallSignal(CallSignal.Kind.ICE, 5, key)), null))
        same(CallSignals(listOf(CallSignal(CallSignal.Kind.HANGUP, 5, hangup = CallSignal.Hangup.DECLINED, device = 3)), null))
    }

    @Test fun whatOurOwnDevicesTellEachOther() {
        same(SentCopy(ben, 4, Written(null, draft), mapOf(ben to true), timerSince = 9))
        same(SentCopy(null, 4, Edited(group, 3, Draft("neu")), mapOf(ben to true, ada to false)))
        same(ReadCopy(listOf(Mark(ben, 1), Mark(ada, 2))))
        same(OnceOpened(Mark(ben, 1)))
        same(RequestAnswered(ben, null, RequestAnswered.Answer.BLOCK))
        same(RequestAnswered(null, group.id, RequestAnswered.Answer.ACCEPT))
        same(BlockedList(listOf(ben), listOf("+49151"), listOf(group.id)))
        same(ReadAgain(ReadAgain.What.STORAGE))
        same(AccountKeys("pool", key))
        same(Choices(readReceipts = true, typing = false, linkPreviews = null))
        same(DeletedForMe(listOf(DeletedForMe.Gone(ben, null, listOf(Mark(ada, 1))), DeletedForMe.Gone(null, group.id, null))))
        same(VerifiedCopy(ben, key, verified = true))
        same(ContactGone(ben))
        for (what in Ask.What.entries) same(Ask(what))
    }

    @Test fun aPollGoesOutWithoutAText() {
        val wire = ToWire(null).write(Written(group, Draft("Wohin?", poll = Poll(listOf("Berg", "See"), false))), 1)
        assertNull(wire.dataMessage!!.body)
        assertEquals("Wohin?", wire.dataMessage!!.pollCreate!!.question)
    }

    @Test fun paddingHidesTheLength() {
        for (size in listOf(0, 1, 78, 79, 80, 200)) {
            val content = ByteArray(size) { 7 }
            val padded = Padding.add(content)
            assertEquals(79, padded.size % 80)
            assertArrayEquals(content, Padding.strip(padded))
        }
    }

    @Test fun onlyOurDevicesReadTheirNames() {
        val keys = IdentityKeyPair.generate()
        val name = DeviceNames.encrypt("Sotto auf dem Kompakt", keys.publicKey)
        assertEquals("Sotto auf dem Kompakt", DeviceNames.decrypt(name, keys))
        assertNull(DeviceNames.decrypt(name, IdentityKeyPair.generate()))
        assertTrue(name.size <= 225)
    }

    @Test fun signalsPublicKeysAreInOrder() {
        assertEquals(2, Servers.senderRoots.size)
        Servers.groups
        Servers.generic
    }
}
