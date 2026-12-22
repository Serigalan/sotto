// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import com.serigalan.sotto.core.Account
import com.serigalan.sotto.core.HistoryStep
import com.serigalan.sotto.core.Outcome
import com.serigalan.sotto.core.Work
import com.serigalan.sotto.core.get
import com.serigalan.sotto.core.set
import com.serigalan.sotto.model.AttachmentKind
import com.serigalan.sotto.model.AttachmentState
import com.serigalan.sotto.model.CallResult
import com.serigalan.sotto.model.Event
import com.serigalan.sotto.model.GroupNews
import com.serigalan.sotto.model.MessageKind
import com.serigalan.sotto.model.MessageState
import com.serigalan.sotto.model.TextStyle
import com.serigalan.sotto.store.Message_row
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okio.Buffer
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.signal.archive.proto.AccountData
import org.signal.archive.proto.BackupInfo
import org.signal.archive.proto.BodyRange
import org.signal.archive.proto.Chat
import org.signal.archive.proto.ChatItem
import org.signal.archive.proto.ChatStyle
import org.signal.archive.proto.ChatUpdateMessage
import org.signal.archive.proto.Contact
import org.signal.archive.proto.FilePointer
import org.signal.archive.proto.Frame
import org.signal.archive.proto.Group
import org.signal.archive.proto.GroupChangeChatUpdate
import org.signal.archive.proto.GroupNameUpdate
import org.signal.archive.proto.IndividualCall
import org.signal.archive.proto.MessageAttachment
import org.signal.archive.proto.Poll
import org.signal.archive.proto.Quote
import org.signal.archive.proto.Reaction
import org.signal.archive.proto.Recipient
import org.signal.archive.proto.Self
import org.signal.archive.proto.SendStatus
import org.signal.archive.proto.StandardMessage
import org.signal.archive.proto.Text
import org.signal.libsignal.messagebackup.BackupKey
import org.signal.libsignal.messagebackup.MessageBackup
import org.signal.libsignal.messagebackup.MessageBackupKey
import org.signal.libsignal.protocol.ServiceId

/** Takes over a history that Signal's own library agrees to be a proper one. */
@OptIn(ExperimentalCoroutinesApi::class)
class HistoryTest {
    @get:Rule val folder = TemporaryFolder()
    private val ada = FakeSignal.aci()
    private val grace = FakeSignal.aci()
    private val secret = ByteArray(32) { 7 }
    private val start = TestPhone.START - 10_000_000

    private fun key(aci: String): MessageBackupKey = BackupKey(secret).let { MessageBackupKey(it, it.deriveBackupId(ServiceId.Aci.parseFromString(aci))) }

    private fun incoming(at: Long, read: Boolean = true) = ChatItem.IncomingMessageDetails(dateReceived = at + 5, dateServerSent = at + 3, read = read, sealedSender = true)

    private fun frames(self: String): List<Frame> = listOf(
        Frame(
            account = AccountData(
                profileKey = ByteArray(32) { 1 }.toByteString(), givenName = "Emma",
                accountSettings = AccountData.AccountSettings(
                    readReceipts = true, phoneNumberSharingMode = AccountData.PhoneNumberSharingMode.NOBODY,
                    defaultSentMediaQuality = AccountData.SentMediaQuality.STANDARD,
                    autoDownloadSettings = AccountData.AutoDownloadSettings(
                        AccountData.AutoDownloadSettings.AutoDownloadOption.WIFI, AccountData.AutoDownloadSettings.AutoDownloadOption.WIFI,
                        AccountData.AutoDownloadSettings.AutoDownloadOption.WIFI, AccountData.AutoDownloadSettings.AutoDownloadOption.WIFI,
                    ),
                    appTheme = AccountData.AppTheme.SYSTEM, callsUseLessDataSetting = AccountData.CallsUseLessDataSetting.NEVER,
                    defaultChatStyle = ChatStyle(autoBubbleColor = ChatStyle.AutomaticBubbleColor(), dimWallpaperInDarkMode = false),
                ),
            ),
        ),
        Frame(recipient = Recipient(id = 1, self = Self())),
        Frame(recipient = Recipient(id = 2, contact = Contact(aci = aciBytes(ada), e164 = 491510000001, registered = Contact.Registered(), profileSharing = true, systemGivenName = "Ada", systemFamilyName = "Lovelace"))),
        Frame(recipient = Recipient(id = 3, contact = Contact(aci = aciBytes(grace), registered = Contact.Registered(), profileSharing = true, profileGivenName = "Grace"))),
        Frame(
            recipient = Recipient(
                id = 4, group = Group(
                    masterKey = ByteArray(32) { 5 }.toByteString(), whitelisted = true,
                    snapshot = Group.GroupSnapshot(
                        title = Group.GroupAttributeBlob(title = "Lesekreis"), version = 3,
                        accessControl = Group.AccessControl(Group.AccessControl.AccessRequired.MEMBER, Group.AccessControl.AccessRequired.MEMBER, Group.AccessControl.AccessRequired.UNSATISFIABLE, Group.AccessControl.AccessRequired.MEMBER),
                        members = listOf(self to Group.Member.Role.DEFAULT, ada to Group.Member.Role.ADMINISTRATOR, grace to Group.Member.Role.DEFAULT).map { (aci, role) -> Group.Member(userId = aciBytes(aci), role = role) },
                    ),
                ),
            ),
        ),
        Frame(chat = Chat(id = 11, recipientId = 2, pinnedOrder = 1, expireTimerVersion = 4, expirationTimerMs = 604_800_000)),
        Frame(chat = Chat(id = 12, recipientId = 4, archived = false)),
        Frame(
            chatItem = ChatItem(
                chatId = 11, authorId = 1, dateSent = start,
                outgoing = ChatItem.OutgoingMessageDetails(sendStatus = listOf(SendStatus(recipientId = 2, timestamp = start + 60, read = SendStatus.Read(sealedSender = true)))),
                standardMessage = StandardMessage(
                    text = Text("Kommst du mit ins Kino?", listOf(BodyRange(16, 6, style = BodyRange.Style.BOLD))),
                    reactions = listOf(Reaction(emoji = "👍", authorId = 2, sentTimestamp = start + 70, sortOrder = 1)),
                ),
            ),
        ),
        Frame(
            chatItem = ChatItem(
                chatId = 11, authorId = 2, dateSent = start + 2_000, incoming = incoming(start + 2_000),
                revisions = listOf(ChatItem(chatId = 11, authorId = 2, dateSent = start + 1_000, incoming = incoming(start + 1_000), standardMessage = StandardMessage(text = Text("Jaa")))),
                standardMessage = StandardMessage(text = Text("Ja, gern"), quote = Quote(targetSentTimestamp = start, authorId = 1, text = Text("Kommst du mit ins Kino?"), type = Quote.Type.NORMAL)),
            ),
        ),
        Frame(
            chatItem = ChatItem(
                chatId = 11, authorId = 2, dateSent = start + 3_000, incoming = incoming(start + 3_000, read = false),
                standardMessage = StandardMessage(
                    attachments = listOf(
                        MessageAttachment(
                            pointer = FilePointer(
                                contentType = "image/jpeg", width = 800, height = 600,
                                locatorInfo = FilePointer.LocatorInfo(key = ByteArray(64) { 3 }.toByteString(), encryptedDigest = ByteArray(32) { 4 }.toByteString(), size = 12345, transitCdnKey = "photo", transitCdnNumber = 3),
                            ),
                            wasDownloaded = true,
                        ),
                    ),
                ),
            ),
        ),
        Frame(
            chatItem = ChatItem(
                chatId = 11, authorId = 2, dateSent = start + 4_000, directionless = ChatItem.DirectionlessMessageDetails(),
                updateMessage = ChatUpdateMessage(individualCall = IndividualCall(callId = 9, type = IndividualCall.Type.AUDIO_CALL, direction = IndividualCall.Direction.INCOMING, state = IndividualCall.State.MISSED, startedCallTimestamp = start + 4_000, read = true)),
            ),
        ),
        Frame(
            chatItem = ChatItem(
                chatId = 12, authorId = 2, dateSent = start + 5_000, directionless = ChatItem.DirectionlessMessageDetails(),
                updateMessage = ChatUpdateMessage(groupChange = GroupChangeChatUpdate(listOf(GroupChangeChatUpdate.Update(groupNameUpdate = GroupNameUpdate(aciBytes(ada), "Lesekreis"))))),
            ),
        ),
        Frame(
            chatItem = ChatItem(
                chatId = 12, authorId = 3, dateSent = start + 6_000, incoming = incoming(start + 6_000),
                poll = Poll("Was lesen wir?", allowMultiple = true, options = listOf(Poll.PollOption("Emma", listOf(Poll.PollOption.PollVote(1, 1), Poll.PollOption.PollVote(2, 2))), Poll.PollOption("Middlemarch", listOf(Poll.PollOption.PollVote(2, 2))))),
            ),
        ),
    )

    private fun write(self: String): File = folder.newFile().also { file ->
        ArchiveWriter(file.outputStream(), key(self), BackupInfo(version = 1, backupTimeMs = start, mediaRootBackupKey = ByteArray(32) { 2 }.toByteString(), currentAppVersion = "Test", firstAppVersion = "Test")).use { writer ->
            frames(self).forEach(writer::write)
        }
    }

    private fun service(phone: TestPhone, answers: Iterator<Reply<Raw>>) = object : Service by phone.service {
        override suspend fun ask(method: String, path: String, json: String?, asOurselves: Boolean, headers: Map<String, String>, timeout: Int) = answers.next()
    }

    private fun raw(status: Int, text: String = "") = Reply.Ok(Raw(status, text.encodeToByteArray(), emptyMap()))

    @Test fun whatWeWriteIsAProperHistory() {
        val self = FakeSignal.aci()
        val file = write(self)
        // Signal's own library checks the encryption, the order and every field.
        val result = MessageBackup.validate(key(self), MessageBackup.Purpose.DEVICE_TRANSFER, { file.inputStream() }, file.length())
        assertEquals(emptyList<String>(), result.unknownFieldMessages.toList())
        val archive = ArchiveFile(file, key(self))
        assertTrue(archive.isGenuine())
        archive.open().use { frames ->
            assertEquals(start, frames.info.backupTimeMs)
            assertEquals(frames(self), generateSequence { frames.next() }.toList())
        }
    }

    @Test fun aChangedFileIsNotUsed() {
        val self = FakeSignal.aci()
        val file = write(self)
        val bytes = file.readBytes()
        file.writeBytes(bytes.also { it[100] = (it[100] + 1).toByte() })
        assertFalse(ArchiveFile(file, key(self)).isGenuine())
        file.writeBytes(ByteArray(10))
        assertFalse(ArchiveFile(file, key(self)).isGenuine())
    }

    @Test fun theMessagesOfTheMainDeviceAreTakenOver() = runTest {
        val phone = TestPhone.account(this, FakeSignal { TestPhone.START + currentTime })
        val file = write(phone.aci)
        val asked = ArrayList<String?>()
        val web = MockWebServer()
        web.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked += request.headers["Range"]
                val bytes = file.readBytes()
                val half = bytes.size / 2
                // The first try breaks off in the middle; the next one goes on from there.
                return if (request.headers["Range"] == null) MockResponse.Builder().body(Buffer().write(bytes, 0, half)).build()
                else MockResponse.Builder().code(206).body(Buffer().write(bytes, half, bytes.size - half)).build()
            }
        }
        web.start()
        phone.store.write { this[Account.HISTORY_KEY] = secret.toByteString().kept() }
        val answers = listOf(raw(204), raw(200, """{"cdn":3,"key":"history"}""")).iterator()
        val work = folder.newFolder()
        val history = History(service(phone, answers), Files(Http("test", OkHttpClient())) { web.url("/").toString().removeSuffix("/") }, Restorer(phone.store, phone.clock, phone.power), phone.store, phone.clock, work)
        assertTrue("the main device is not done yet", history.run() is Outcome.Rest)
        assertEquals(HistoryStep.Waiting, history.step.value)
        // Half a file fails the check and is loaded again; here from where it ended.
        File(work, "history").writeBytes(file.readBytes().copyOf(file.length().toInt() / 2))
        assertEquals(Outcome.Done, history.run())
        assertEquals("bytes=${file.length() / 2}-", asked.single())
        web.close()
        assertNull(history.step.value)
        assertTrue(work.listFiles()!!.isEmpty())
        check(phone)
        // Signal will not have the photo for much longer, so it is not left until somebody looks at it.
        assertTrue(phone.store.read { wireQueries.heads().executeAsList().any { Work.of(it.work) is Work.LoadFile } })

        // Read once more, as after a break, nothing is doubled.
        phone.store.write { FromArchive(this, phone.clock.now()).let { reader -> frames(phone.aci).forEach(reader::take); assertEquals(0, reader.added) } }
        check(phone)
    }

    private suspend fun check(phone: TestPhone) = phone.store.read {
        assertNull(this[Account.HISTORY_KEY])
        val list = chatQueries.overview().executeAsList()
        assertEquals(listOf("Ada Lovelace", "Lesekreis"), list.map { it.title })
        val (withAda, group) = list
        assertEquals(604_800L, chatQueries.byId(withAda.id).executeAsOne().timer)
        assertEquals(1L, withAda.unread)

        fun of(chat: Long): List<Message_row> = messageQueries.newest(chat, 20).executeAsList().reversed()
        val (question, answer, photo, call) = of(withAda.id)
        assertEquals(MessageState.READ, question.state)
        assertEquals(TextStyle.BOLD, question.details.styles.single().style)
        assertEquals(listOf("👍"), messageQueries.reactions(question.id).executeAsList().map { it.emoji })
        assertEquals("Ja, gern", answer.body)
        // The edited message is known by both of its times.
        assertEquals(start + 1_000, answer.sent_at)
        assertEquals(start + 2_000, answer.edited_at)
        assertEquals(answer.id, messageQueries.named(answer.author, start + 2_000).executeAsOne().id)
        assertEquals(question.sent_at, answer.details.quote?.sentAt)
        val file = attachmentQueries.of(photo.id).executeAsOne()
        assertEquals(AttachmentKind.PHOTO to AttachmentState.OFFERED, file.kind to file.state)
        assertEquals(12345L, file.size)
        assertEquals(CallResult.MISSED, (call.details.event as Event.Call).result)

        val (named, poll) = of(group.id)
        assertEquals(GroupNews.NAMED, (named.details.event as Event.Group).what)
        assertEquals(MessageKind.POLL, poll.kind)
        assertEquals(listOf("Emma", "Middlemarch"), poll.details.poll?.options)
        assertEquals(setOf("0", "0,1"), messageQueries.votes(poll.id).executeAsList().map { it.choices }.toSet())
        assertEquals(3, grpQueries.members(group.grp!!).executeAsList().size)
    }

    @Test fun withoutAnAnswerItGoesOnWithoutAHistory() = runTest {
        val phone = TestPhone.account(this, FakeSignal { TestPhone.START + currentTime })
        phone.store.write { this[Account.HISTORY_KEY] = secret.toByteString().kept() }
        val history = History(service(phone, listOf(raw(200, """{"error":"CONTINUE_WITHOUT_UPLOAD"}""")).iterator()), Files(Http("test", OkHttpClient())), Restorer(phone.store, phone.clock, phone.power), phone.store, phone.clock, folder.newFolder())
        assertEquals(Outcome.Done, history.run())
        assertNull(phone.store.read { this[Account.HISTORY_KEY] })
    }
}
