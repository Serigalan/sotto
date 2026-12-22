// SPDX-License-Identifier: Apache-2.0
package com.serigalan.sotto.signal

import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.signal.libsignal.messagebackup.BackupKey
import org.signal.libsignal.messagebackup.MessageBackup
import org.signal.libsignal.messagebackup.MessageBackupKey
import org.signal.libsignal.protocol.ServiceId

/** Writes everything that can be on a phone and has Signal's own library look at it. */
@OptIn(ExperimentalCoroutinesApi::class)
class ArchiveTest {
    @get:Rule val folder = TemporaryFolder()

    private fun key(aci: String) = BackupKey(ByteArray(32) { 7 }).let { MessageBackupKey(it, it.deriveBackupId(ServiceId.Aci.parseFromString(aci))) }

    private suspend fun write(phone: TestPhone, goal: ArchiveFor): Pair<File, Archiver.Written> {
        val out = ByteArrayOutputStream()
        val written = Archiver(phone.store, phone.power, "Sotto test", EmptyCoroutineContext).write(out, key(phone.aci), goal, phone.clock.now())
        return folder.newFile().apply { writeBytes(out.toByteArray()) } to written
    }

    @Test fun everythingIsWrittenTheWaySignalReadsIt() = runTest {
        val phone = TestPhone.account(this, FakeSignal { TestPhone.START + currentTime })
        phone.store.write { FullPhone(this, phone.media, phone.clock.now()).fill() }
        for (goal in ArchiveFor.entries) {
            val (file, written) = write(phone, goal)
            assertEquals("$goal refused", 0, written.refused)
            val result = MessageBackup.validate(key(phone.aci), goal.check, { file.inputStream() }, file.length())
            assertEquals(emptyList<String>(), result.unknownFieldMessages.toList())
            assertTrue(written.messages > 50)
        }
    }

    @Test fun whatIsReadAgainIsTheSame() = runTest {
        val server = FakeSignal { TestPhone.START + currentTime }
        val phone = TestPhone.account(this, server)
        phone.store.write { FullPhone(this, phone.media, phone.clock.now()).fill() }
        val (file, _) = write(phone, ArchiveFor.DEVICE)
        val other = TestPhone.device(this, server, phone, 2)
        ArchiveFile(file, key(phone.aci)).open().use { frames ->
            val reader = other.store.read { FromArchive(this, phone.clock.now()) }
            other.store.write { generateSequence { frames.next() }.forEach(reader::take) }
        }
        // The files are not part of it; what has to be fetched first is known, though.
        fun String.withoutFiles() = replace(" HERE ", " OFFERED ")
        assertEquals(phone.store.read { FullPhone.picture(this) }.withoutFiles(), other.store.read { FullPhone.picture(this) })
    }

    @Test fun whoeverHasSomethingWrongAboutThemIsNotLost() = runTest {
        val phone = TestPhone.account(this, FakeSignal { TestPhone.START + currentTime })
        phone.store.write {
            FullPhone(this, phone.media, phone.clock.now()).fill()
            val ada = personQueries.familiar().executeAsList().first { personQueries.byId(it).executeAsOne().username == "ada.42" }
            personQueries.setUsername("not a username", ada)
            // A reaction without a sign is nothing Signal would take.
            val message = messageQueries.allInOrder().executeAsList().map { messageQueries.byId(it).executeAsOne() }.first { it.body == "Ja, gern" }
            messageQueries.react(message.id, ada, "", 1)
        }
        val (file, written) = write(phone, ArchiveFor.FOLDER)
        assertEquals(2, written.refused)
        assertEquals("Ja, gern", ArchiveFile(file, key(phone.aci)).open().use { frames -> generateSequence { frames.next() }.mapNotNull { it.chatItem?.standardMessage?.text?.body }.first { it.startsWith("Ja") } })
        val names = ArchiveFile(file, key(phone.aci)).open().use { frames -> generateSequence { frames.next() }.mapNotNull { it.recipient?.contact }.toList() }
        assertEquals("Ada Lovelace", names.single { it.systemGivenName == "Ada Lovelace" }.systemGivenName)
        MessageBackup.validate(key(phone.aci), MessageBackup.Purpose.REMOTE_BACKUP, { file.inputStream() }, file.length())
        assertTrue(written.messages > 50)
    }
}
